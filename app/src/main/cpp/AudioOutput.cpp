#include "AudioOutput.h"
#include <android/log.h>
#include <cstring>
#include <dlfcn.h>
#include "config.h"

#define LOG_TAG "AudioOutput"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

// ─────────────────────────────────────────────────────────────────────────────
// Construction / destruction
// ─────────────────────────────────────────────────────────────────────────────

AudioOutput::AudioOutput()
        : isOpen_(false)
        , currentMode_(OutputMode::MODE_LIBUSB)
{}

AudioOutput::~AudioOutput() {
    close();
}

// ─────────────────────────────────────────────────────────────────────────────
// Public API
// ─────────────────────────────────────────────────────────────────────────────

bool AudioOutput::open(const AudioOutputConfig& config) {
    // FIX: removed the unconditional close() that used to run here. It only
    // no-op'd when isOpen_ was already false, which held under the old design
    // because pause/track-switch always called stopTransfers() (-> isOpen_ =
    // false) before the next open(). mute() — used for pause/track-switch now
    // — deliberately never touches isOpen_, since the device genuinely stays
    // open (that's the whole point). With this call left in place, isOpen_
    // stayed true forever, so EVERY open() call ran its own internal
    // closeLibUsb() (full stop + libusb_exit) before openLibUsb()'s reuse
    // logic ever got a chance to run — meaning the same-format "just unmute,
    // don't touch the pipe" path was completely dead code; every track
    // transition was silently doing a full re-enumeration regardless.
    // openLibUsb() now fully owns this decision (reuse via unmute / real
    // stop+reinit for a genuine format change / fresh init), so this
    // unconditional close() has no reason to exist anymore.

    config_      = config;
    currentMode_ = config.mode;

    bool result = false;
    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            result = openLibUsb();
            break;
        default:
            LOGE("Unsupported output mode");
            return false;
    }

    isOpen_ = result;
    return result;
}

void AudioOutput::close() {
    if (!isOpen_) return;

    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            closeLibUsb();
            break;
        case OutputMode::MODE_TINYALSA:
            // TODO: TinyALSA teardown
            break;
    }

    isOpen_ = false;
}

void AudioOutput::stopTransfers() {
    // Останавливаем ISO трансферы и transfer thread, но НЕ вызываем libusb_exit().
    // Это позволяет open() заново запустить трансферы с тем же fd и context
    // без пересоздания UsbDeviceConnection на Java-стороне.
    if (usbDriver_) {
        usbDriver_->stop();  // join transfer thread, трансферы отменяются
        LOGD("stopTransfers: transfer thread stopped, libusb context and handle kept alive");
    }
    isOpen_ = false;
}

ssize_t AudioOutput::write(const uint8_t* data, size_t size) {
    if (!isOpen_) return -1;

    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            return writeLibUsb(data, size);
        default:
            LOGE("Unsupported output mode in write()");
            return -1;
    }
}

bool AudioOutput::isOpen() const {
    return isOpen_;
}

libusb_device_handle* AudioOutput::getUsbHandle() const {
    return usbDriver_ ? usbDriver_->get_handle() : nullptr;
}

const std::vector<UsbAudioFormat>* AudioOutput::getAvailableFormats() const {
    return usbDriver_ ? &usbDriver_->get_available_formats() : nullptr;
}

const UsbAudioFormat* AudioOutput::getActualFormat() const {
    if (!usbDriver_) return nullptr;
    // get_current_format() is always valid after open() + set_audio_format()
    const UsbAudioFormat& fmt = usbDriver_->get_current_format();
    return (fmt.sample_rate > 0) ? &fmt : nullptr;
}

// ─────────────────────────────────────────────────────────────────────────────
// Volume control — delegates to the enhanced driver's Feature Unit path
// ─────────────────────────────────────────────────────────────────────────────

bool AudioOutput::setVolume(const std::string& /*device*/, int volumePercent) {
    LOGD("setVolume: %d%%", volumePercent);
    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            if (usbDriver_) return usbDriver_->set_volume(volumePercent);
            LOGE("setVolume: driver not open");
            return false;
        case OutputMode::MODE_TINYALSA:
            LOGE("TinyALSA volume not implemented");
            return false;
        default:
            return false;
    }
}

int AudioOutput::getVolume(const std::string& /*device*/) {
    LOGD("getVolume");
    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            return usbDriver_ ? usbDriver_->get_volume() : 50;
        case OutputMode::MODE_TINYALSA:
            return 50;
        default:
            return 50;
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// wrapSysDevice — helper used on Android to open a pre-granted USB fd
// ─────────────────────────────────────────────────────────────────────────────

libusb_device_handle* AudioOutput::wrapSysDevice(intptr_t fd) {
    libusb_device_handle* hdl = nullptr;
    int r = libusb_wrap_sys_device(usbContext_, fd, &hdl);
    if (r == 0 && hdl) {
        LOGI("wrapSysDevice: success, handle=%p", hdl);
        return hdl;
    }
    LOGW("wrapSysDevice: failed with %d (%s)", r, libusb_error_name(r));
    return nullptr;
}

// ─────────────────────────────────────────────────────────────────────────────
// openLibUsb — initialise libusb, hand off to UsbAudioEnhancedDriver
// ─────────────────────────────────────────────────────────────────────────────

bool AudioOutput::openLibUsb() {
    // FIX: проверять не только usbContext_/usbDriver_, но и handle_ внутри драйвера.
    //
    // ПОЧЕМУ: reusingContext=true означает "переиспользуем существующий контекст".
    // Но если handle_ стал NULL (device disconnect, некорректное завершение предыдущей
    // сессии), setup_transfers() запишет NULL в dev_handle каждого transfer →
    // libusb_submit_transfer() → SIGSEGV at 0x8.
    //
    // С этой проверкой: если handle_ NULL — принудительно делаем полный reinit
    // (reusingContext=false), что приведёт к ошибке "no pending fd" и корректному
    // возврату false из nativeInit → Kotlin запросит новое USB соединение.
    bool reusingContext = (usbContext_ != nullptr &&
                           usbDriver_  != nullptr &&
                           usbDriver_->get_handle() != nullptr);  // NEW: проверка handle_

    if (reusingContext) {
        LOGI("openLibUsb: reusing existing libusb context and driver (fd stays valid)");
        goto restart_transfers;
    }

    // Если handle_ NULL при живом usbDriver_ — это аномалия, нужен полный reinit.
    // Но полный reinit требует новый fd из UsbManager. Если g_pendingUsbFd <= 0,
    // nativeInit вернёт false и Kotlin должен переоткрыть UsbDeviceConnection.
    if (usbContext_ != nullptr && usbDriver_ != nullptr && usbDriver_->get_handle() == nullptr) {
        LOGE("openLibUsb: usbDriver_ alive but handle_ is NULL — forcing full reinit");
        // Сбрасываем драйвер чтобы reusingContext проверка ниже не сработала
        usbDriver_->close();
        usbDriver_.reset();
        libusb_exit(usbContext_);
        usbContext_ = nullptr;
        // Падаем в обычный путь инициализации ниже
    }

    // ── Инициализация libusb (только при первом открытии) ────────────────────
    {
        libusb_init_option opts = {};
        opts.option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY;

        int ret = libusb_init_context(&usbContext_, &opts, 1);
        if (ret < 0) {
            LOGE("libusb_init_context failed: %s", libusb_error_name(ret));
            usbContext_ = nullptr;
            return false;
        }

        libusb_set_option(usbContext_, LIBUSB_OPTION_LOG_LEVEL, LIBUSB_LOG_LEVEL_DEBUG);
        LOGI("libusb initialised with NO_DEVICE_DISCOVERY");

        const struct libusb_version* ver = libusb_get_version();
        LOGI("libusb version: %d.%d.%d", ver->major, ver->minor, ver->micro);

        // ── Создание и открытие драйвера ──────────────────────────────────────
        usbDriver_.reset(new UsbAudioEnhancedDriver());

        bool opened = usbDriver_->open(
                usbContext_,
                config_.usbParams.vid,
                config_.usbParams.pid,
                config_.usbParams.fd,
                config_.usbParams.useAndroidFd);

        if (!opened) {
            LOGE("UsbAudioEnhancedDriver::open failed");
            usbDriver_.reset();
            libusb_exit(usbContext_);
            usbContext_ = nullptr;
            return false;
        }
    }

    restart_transfers:
    // ── Выбор формata ─────────────────────────────────────────────────────────
    {
        bool want_dsd = false;
        const UsbAudioFormat* fmt = nullptr;
        bool pipe_is_running = reusingContext && usbDriver_->is_running();
        bool same_format = false;

        // NEW: keep the ISO pipe alive across track switches and pause instead
        // of tearing it down every time. Repeatedly cancelling/resubmitting USB
        // isochronous transfers turned out to produce an audible transient on
        // real hardware even with a perfectly clean digital fade beforehand —
        // confirmed via debug logs showing 0 underruns and correct fade timing
        // on every stop(), yet the crackle persisted. The fix is architectural:
        // don't stop() at all unless the format is actually changing.
        //
        // "same format" now means BOTH alt_setting AND sample_rate match — not
        // just alt_setting. The old check only compared alt_setting, which
        // meant a same-alt-setting sample-rate change (common on UAC2 devices
        // where one alt-setting covers multiple rates via the clock source)
        // silently never reached the device at all: set_audio_format() was
        // skipped entirely, so the DAC kept running at the OLD rate while the
        // app believed it had switched. Routing any real rate change through
        // the full set_audio_format() path (below) fixes that as a side effect.
        if (pipe_is_running) {
            fmt = usbDriver_->find_best_format(
                    config_.sampleRate, config_.bitsPerSample, want_dsd);
            if (fmt) {
                const UsbAudioFormat& cur = usbDriver_->get_current_format();
                same_format = (fmt->alt_setting == cur.alt_setting) &&
                              (fmt->sample_rate == cur.sample_rate);
            }
        }

        if (same_format) {
            // Case 2: pipe already running, format identical — don't touch
            // transfers, alt-setting, or the event thread at all. Just unmute;
            // the caller's decode loop will start pushing the new track's
            // audio into the same still-running ring buffer.
            LOGI("openLibUsb: pipe already running, format unchanged (alt=%d, %d Hz) "
                 "— reusing without interruption", fmt->alt_setting, fmt->sample_rate);
            usbDriver_->unmute();
            LOGI("USB Audio: track switched on live pipe, VID=0x%04X PID=0x%04X",
                 config_.usbParams.vid, config_.usbParams.pid);
            return true;
        }

        if (pipe_is_running) {
            // Case 3: pipe running but format genuinely differs — changing the
            // DAC's clock/alt-setting while transfers are live isn't safe, so a
            // real stop is unavoidable here. This is the one case that still
            // gets a hardware transient, same as it always would on any player,
            // because the clock itself is changing, not just software state.
            LOGI("openLibUsb: format changed while running — real stop required "
                 "before re-negotiating (this is the one case still expected to "
                 "produce a hardware transient)");
            // EXPERIMENTAL: try muting via the Feature Unit before the alt-switch
            // sequence. stop() already fades cleanly to digital silence with 0
            // underruns before the alt-switch even begins (confirmed via logs),
            // so the remaining click isn't a fade-timing issue — it's the DAC
            // reacting to the alt-setting/clock SET_CUR control transfers
            // themselves. If this hardware's MUTE_CONTROL gates the analog
            // output stage (rather than just digital gain, same as volume=0),
            // this should suppress that. Not fatal if unsupported — proceeds
            // with the format change either way.
            usbDriver_->set_hw_mute(true);
            usbDriver_->stop();
        }

        // Case 1 (fresh start, or falling through from case 3 after a real
        // stop): full format negotiation, same as before.
        if (!fmt) {
            fmt = usbDriver_->find_best_format(
                    config_.sampleRate, config_.bitsPerSample, want_dsd);
        }

        if (!fmt) {
            LOGW("find_best_format: no exact match for %d Hz / %d-bit; trying any PCM",
                 config_.sampleRate, config_.bitsPerSample);
            for (const auto& f : usbDriver_->get_available_formats()) {
                if (!f.is_dsd) {
                    fmt = &f;
                    LOGI("  falling back to: %s", f.name.c_str());
                    break;
                }
            }
        }

        if (!fmt) {
            LOGE("No usable audio format found on device");
            if (!reusingContext) {
                usbDriver_.reset();
                libusb_exit(usbContext_);
                usbContext_ = nullptr;
            }
            return false;
        }

        LOGI("Selected format: %s", fmt->name.c_str());

        if (!usbDriver_->set_audio_format(*fmt)) {
            LOGE("set_audio_format failed");
            if (!reusingContext) {
                usbDriver_.reset();
                libusb_exit(usbContext_);
                usbContext_ = nullptr;
            }
            return false;
        }
    }

    // ── Буфер ─────────────────────────────────────────────────────────────────
    if (config_.bufferMs > 0) {
        usbDriver_->setBufferMs(config_.bufferMs);
        LOGI("Ring buffer set to %d ms (from config)", config_.bufferMs);
    }

    // ── Настройка и запуск ISO трансферов ────────────────────────────────────
    if (!usbDriver_->setup_transfers()) {
        LOGE("setup_transfers failed");
        if (!reusingContext) {
            usbDriver_.reset();
            libusb_exit(usbContext_);
            usbContext_ = nullptr;
        }
        return false;
    }

    if (!usbDriver_->setup_feedback()) {
        LOGW("setup_feedback failed — continuing without adaptive rate");
    }

    // FIX: previously pushed 100ms of literal silence into ring_buf_ here before start().
    // That caused an audible click on every track switch — see the comment in
    // UsbAudioEnhancedDriver::start() for the full explanation. start() now arms its own
    // prebuffer gate, which covers the "don't underrun on the very first callback" goal
    // this was trying to solve, without consuming the fade-in envelope on silence.
    usbDriver_->start();

    // EXPERIMENTAL: release the Feature Unit mute set before the alt-switch (see
    // the set_hw_mute(true) call above). By now the ISO pipeline is submitting a
    // clean, silent stream on the new format (prebuffer gate holding), so the
    // hardware's own unmute event lands on silence rather than colliding with
    // an amplitude jump — the fade-in ramps up over real audio moments later.
    // No-op if this device didn't have hw mute engaged (fresh/first-time open).
    usbDriver_->set_hw_mute(false);

    if (reusingContext) {
        LOGI("USB Audio restarted (reused context): VID=0x%04X PID=0x%04X",
             config_.usbParams.vid, config_.usbParams.pid);
    } else {
        LOGI("USB Audio output open: VID=0x%04X PID=0x%04X → %s",
             config_.usbParams.vid, config_.usbParams.pid,
             config_.deviceName.c_str());
    }
    return true;
}

// ─────────────────────────────────────────────────────────────────────────────
// closeLibUsb
// ─────────────────────────────────────────────────────────────────────────────

void AudioOutput::closeLibUsb() {
    if (usbDriver_) {
        usbDriver_->stop();
        usbDriver_->close();
        usbDriver_.reset();
    }

    if (usbContext_) {
        libusb_exit(usbContext_);
        usbContext_ = nullptr;
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// writeLibUsb — pushes decoded PCM into the ring buffer
//
// This replaces the old libusb_bulk_transfer() call.  The enhanced driver's
// ISO transfer callbacks will drain the ring buffer autonomously at exactly
// the device's clock rate.  We just need to keep the buffer fed.
// ─────────────────────────────────────────────────────────────────────────────

ssize_t AudioOutput::writeLibUsb(const uint8_t* data, size_t size) {

    if (!usbDriver_ || !usbDriver_->is_running()) {
        LOGE("writeLibUsb: driver not running");
        return -1;
    }

    // push_audio_blocking() sleeps natively (nanosleep) until the ring buffer
    // has room for the entire frame, then writes it atomically.
    //
    // Advantages over the old non-blocking + Kotlin delay(20) approach:
    //   • No JVM scheduler jitter — the decoder thread blocks in C, not in JVM.
    //   • Decoder throughput is exactly clock-locked to the DAC drain rate.
    //   • Works at any sample rate without per-rate tuning.
    //
    // Returns size on success, -1 if the driver was stopped while waiting.
    ssize_t pushed = usbDriver_->push_audio_blocking(data, size);

    if (pushed < 0) {
        LOGD("writeLibUsb: driver stopped while waiting for buffer space");
    }

    return pushed;
}