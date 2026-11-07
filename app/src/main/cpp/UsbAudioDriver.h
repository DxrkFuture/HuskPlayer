#pragma once
// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioDriver.h  —  Enhanced USB Audio Class driver for Android
// ─────────────────────────────────────────────────────────────────────────────

#include <cstdint>
#include <cstring>
#include <vector>
#include <string>
#include <atomic>
#include <thread>
#include <memory>
#include <map>
#include <algorithm>

#include <mutex>
#include <condition_variable>
#include <cstdint>
#include <functional>

#include "libusb.h"

#define USB_CLASS_AUDIO              0x01
#define USB_SUBCLASS_AUDIOCONTROL    0x01
#define USB_SUBCLASS_AUDIOSTREAMING  0x02

#define UAC1_AC_HEADER          0x01
#define UAC1_AC_INPUT_TERMINAL  0x02
#define UAC1_AC_OUTPUT_TERMINAL 0x03
#define UAC1_AC_FEATURE_UNIT    0x06
#define UAC1_AS_GENERAL         0x01
#define UAC1_AS_FORMAT_TYPE     0x02
#define UAC1_SET_CUR            0x01
#define UAC1_GET_CUR            0x81

#define UAC2_AC_HEADER          0x01
#define UAC2_AC_INPUT_TERMINAL  0x02
#define UAC2_AC_OUTPUT_TERMINAL 0x03
#define UAC2_AC_FEATURE_UNIT    0x06
#define UAC2_AC_CLOCK_SOURCE    0x0A
#define UAC2_AS_GENERAL         0x01
#define UAC2_AS_FORMAT_TYPE     0x02
#define UAC2_CS_CUR             0x01
#define UAC2_CS_RANGE           0x02

#define NUM_USB_TRANSFERS  256
#define MAX_ISO_PACKET_SZ  2048
#define DEFAULT_RING_BUFFER_MS  1000

enum class UsbAudioFormatType {
    PCM_S16_LE, PCM_S24_3LE, PCM_S24_LE, PCM_S32_LE, DSD_DoP24, UNKNOWN
};

struct UsbEndpointInfo {
    uint8_t  address         = 0;
    uint16_t max_packet_size = 0;
    uint8_t  interval        = 0;
    uint8_t  sync_type       = 0;
};

struct UsbAudioFormat {
    int                sample_rate      = 0;
    int                alt_setting      = 0;
    UsbAudioFormatType format_type      = UsbAudioFormatType::UNKNOWN;
    int                bytes_per_sample = 3;
    int                bit_depth        = 24;
    bool               is_dsd           = false;
    std::string        name;
    UsbEndpointInfo    endpoint;
    UsbEndpointInfo    feedback_endpoint;
    bool               has_feedback     = false;
    int     uac_version      = 1;
    uint8_t clock_source_id  = 0;
    uint8_t feature_unit_id  = 0;
    bool    has_clock_source = false;
};

struct UsbClockSource { uint8_t id=0, attributes=0, controls=0; };
struct UsbFeatureUnit { uint8_t id=0, source_id=0; };

// ─────────────────────────────────────────────────────────────────────────────
// AudioRingBuffer — lock-free SPSC
// ─────────────────────────────────────────────────────────────────────────────
class AudioRingBuffer {
public:
    explicit AudioRingBuffer(size_t capacity_bytes)
            : cap_(capacity_bytes + 1), buf_(cap_, 0), rd_(0), wr_(0) {}

    AudioRingBuffer(const AudioRingBuffer&) = delete;
    AudioRingBuffer& operator=(const AudioRingBuffer&) = delete;

    size_t size() const {
        size_t w = wr_.load(std::memory_order_acquire);
        size_t r = rd_.load(std::memory_order_acquire);
        return (w >= r) ? (w - r) : (cap_ - r + w);
    }
    size_t free_space() const { return cap_ - 1 - size(); }
    bool   empty()      const { return size() == 0; }
    size_t capacity()   const { return cap_ - 1; }

    size_t write(const uint8_t* src, size_t len) {
        size_t avail = free_space();
        if (avail == 0) return 0;
        if (len > avail) len = avail;
        size_t w = wr_.load(std::memory_order_relaxed);
        size_t first = std::min(len, cap_ - w);
        std::memcpy(buf_.data() + w, src, first);
        if (len > first) std::memcpy(buf_.data(), src + first, len - first);
        wr_.store((w + len) % cap_, std::memory_order_release);
        return len;
    }

    size_t read(uint8_t* dst, size_t len) {
        size_t avail = size();
        if (avail == 0) { std::memset(dst, 0, len); return 0; }
        size_t to_read = std::min(len, avail);
        size_t r = rd_.load(std::memory_order_relaxed);
        size_t first = std::min(to_read, cap_ - r);
        std::memcpy(dst, buf_.data() + r, first);
        if (to_read > first) std::memcpy(dst + first, buf_.data(), to_read - first);
        if (to_read < len) std::memset(dst + to_read, 0, len - to_read);
        rd_.store((r + to_read) % cap_, std::memory_order_release);
        return to_read;
    }

    // ТОЛЬКО из event_thread через flush_pending_ флаг
    void reset() {
        rd_.store(0, std::memory_order_relaxed);
        wr_.store(0, std::memory_order_relaxed);
    }

private:
    const size_t         cap_;
    std::vector<uint8_t> buf_;
    alignas(64) std::atomic<size_t> rd_;
    alignas(64) std::atomic<size_t> wr_;
};

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioDescriptorParser
// ─────────────────────────────────────────────────────────────────────────────
class UsbAudioDescriptorParser {
public:
    UsbAudioDescriptorParser(libusb_device* dev, libusb_device_handle* h)
            : device_(dev), handle_(h) {}

    bool parse();
    int  get_uac_version() const { return uac_version_; }

    const std::vector<UsbAudioFormat>& get_formats(uint8_t iface) const {
        static const std::vector<UsbAudioFormat> empty;
        auto it = formats_by_interface_.find(iface);
        return (it != formats_by_interface_.end()) ? it->second : empty;
    }
    const std::vector<UsbClockSource>& get_clock_sources() const { return clock_sources_; }
    const std::vector<UsbFeatureUnit>& get_feature_units()  const { return feature_units_; }
    // Номер AudioControl-интерфейса: запросы к Feature Unit адресуются ИМЕННО на него
    // (а не на streaming-интерфейс).
    int get_ac_interface() const { return ac_interface_num_; }

private:
    libusb_device*        device_;
    libusb_device_handle* handle_;
    int                   uac_version_ = 0;
    int                   ac_interface_num_ = 0;
    std::vector<UsbClockSource>                    clock_sources_;
    std::vector<UsbFeatureUnit>                    feature_units_;
    std::map<uint8_t, std::vector<UsbAudioFormat>> formats_by_interface_;

    void             parse_audio_control(const libusb_interface_descriptor* desc);
    void             parse_audio_streaming(const libusb_interface_descriptor* desc);
    void             parse_clock_source(const uint8_t* data, int len);
    void             parse_feature_unit(const uint8_t* data, int len);
    std::vector<int> query_uac2_sample_rates(uint8_t clock_id);
};

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioEnhancedDriver
// ─────────────────────────────────────────────────────────────────────────────
class UsbAudioEnhancedDriver {
public:
    UsbAudioEnhancedDriver();
    ~UsbAudioEnhancedDriver();

    bool open(libusb_context* ctx, uint16_t vid, uint16_t pid, int fd, bool use_android_fd);
    void close();

    void setBufferMs(int ms) { buffer_ms_ = std::max(50, std::min(2000, ms)); }
    int  getBufferMs() const { return buffer_ms_; }

    const std::vector<UsbAudioFormat>& get_available_formats() const { return available_formats_; }
    const UsbAudioFormat* find_best_format(int sample_rate, int bit_depth, bool want_dsd) const;
    bool set_audio_format(const UsbAudioFormat& fmt);

    bool setup_transfers();
    bool setup_feedback();
    void start();
    void stop();
    bool is_running() const { return running_.load(); }

    // ─────────────────────────────────────────────────────────────────────────
    // mute() / unmute()
    //
    // NEW: keep the isochronous pipe physically alive across pause and track
    // switches instead of cancelling/resubmitting USB transfers every time.
    // Repeatedly stopping and restarting the ISO stream turned out to produce
    // an audible transient on real hardware even with a perfectly clean digital
    // fade beforehand (confirmed: debug logs show 0 underruns and correct fade
    // timing on every stop(), yet the crackle persisted) — the DAC's clock
    // recovery loses/regains lock on the stream interruption itself, not on
    // anything in the sample data. mute()/unmute() never touch running_,
    // stop_requested_, or the transfer queue: they only change what
    // fill_transfer_buffer() feeds the still-running pipe.
    //
    // mute(): fades currently-buffered real audio to silence (same envelope as
    // stop()'s fade-out), then holds steady silence indefinitely.
    // unmute(): clears stale ring buffer contents, re-arms the prebuffer gate
    // and fade-in, exactly like a fresh start() — so new real audio ramps in
    // cleanly once the caller's decode loop starts pushing it.
    //
    // real stop() (cancel transfers, join thread) is now reserved for actual
    // device teardown: USB disconnect, app exit, or a genuine format/sample-rate
    // change that requires a different alt-setting.
    // ─────────────────────────────────────────────────────────────────────────
    void mute();
    void unmute();
    bool is_muted() const { return muted_.load(std::memory_order_relaxed); }

    // Ждёт, пока ring_buf_ полностью доиграет в конце трека (EOF),
    // и только затем плавно уводит в тишину (mute).
    void drain_and_mute();

    // Сколько миллисекунд аудио сейчас находится в кольцевом буфере
    int get_buffered_ms() const {
        if (!ring_buf_ || current_format_.sample_rate <= 0) return 0;
        size_t frame_bytes = (size_t)std::max(1, current_format_.bytes_per_sample) * 2;
        size_t frames = ring_buf_->size() / frame_bytes;
        return (int)((frames * 1000) / (size_t)current_format_.sample_rate);
    }

    size_t  push_audio(const uint8_t* data, size_t size);
    ssize_t push_audio_blocking(const uint8_t* data, size_t size);

    // ─────────────────────────────────────────────────────────────────────────
    // flush_ring_buffer()
    //
    // ПРОБЛЕМА (до fix):
    //   Decode-поток заблокирован в push_audio_blocking() ожидая места в ring_buf.
    //   Без seek_interrupt_ он продолжал ждать пока DAC дренирует буфер —
    //   при ring_buf=1000ms это могло занять несколько сотен ms.
    //   Seek flag в g_seek_requested проверялся только ПОСЛЕ возврата из push_audio_blocking.
    //
    // ИСПРАВЛЕНИЕ:
    //   seek_interrupt_  = true → push_audio_blocking немедленно возвращает управление.
    //   flush_pending_   = true → event_thread сбрасывает ring_buf и выдаёт тишину.
    //   Оба флага снимаются в fill_transfer_buffer() из event_thread.
    //   Результат: от момента seekTo() до момента обработки g_seek_requested
    //   проходит ≤1ms вместо потенциальных ~500ms.
    // ─────────────────────────────────────────────────────────────────────────
    void flush_ring_buffer() {
        // Порядок важен: сначала seek_interrupt_ (разблокирует push),
        // потом flush_pending_ (event_thread сбросит буфер).
        seek_interrupt_.store(true, std::memory_order_release);
        flush_pending_.store(true,  std::memory_order_release);
        arm_prebuffer(20);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // arm_settle(ms) — "DAC relock hold" после смены формата/частоты.
    //
    // После alt-switch / SET_CUR clock ЦАП на ~секунду глохнет (PLL relock +
    // собственный soft-mute), и всё, что мы в это время шлём по ISO, пропадает:
    // трек стартовал "с секунды", а размьют ЦАП щёлкал уже поверх музыки.
    // Пока gate активен, fill_transfer_buffer() отдаёт чистую тишину и НЕ
    // трогает ring_buf_ / fade-in / prebuffer — ISO-поток живой (ЦАП захватывает
    // клок), decode-поток спокойно копит начало трека в ring buffer. Когда
    // время вышло, трек начинается с первого сэмпла с обычным fade-in.
    // Не блокирует вызывающего. Сбрасывается в stop().
    // ─────────────────────────────────────────────────────────────────────────
    void arm_settle(int ms);

    bool set_volume(int volume_percent);
    int  get_volume();

    // EXPERIMENTAL: mute via the Feature Unit's MUTE_CONTROL (separate from
    // VOLUME_CONTROL). Used around the one remaining click case -- a genuine
    // format/bit-depth change that requires a real alt-setting switch and
    // clock SET_CUR, which stop()'s fade-out can no longer help with since it
    // completes cleanly before the alt-switch even starts. Not guaranteed to
    // help: some hardware's MUTE_CONTROL only gates digital gain (same effect
    // as volume=0), in which case it won't touch a transient that originates
    // in the analog output stage's own PLL-relock reaction. Cheap to try.
    bool set_hw_mute(bool mute);

    libusb_device_handle*  get_handle()         const { return handle_; }
    const UsbAudioFormat&  get_current_format() const { return current_format_; }
    uint32_t               underrun_count()     const { return underrun_count_.load(); }

    // True when current_format_ was actually negotiated with the device (not
    // just the default entry copied from the descriptor table). openLibUsb()
    // uses this to decide whether a format really has to be renegotiated.
    bool is_format_configured() const { return format_configured_; }
    int  active_alt_setting()   const { return active_alt_setting_; }

    std::atomic<int> fade_out_total_{0};
    std::atomic<int> fade_in_remaining_{0};
    std::atomic<int> fade_out_remaining_{0};
    std::atomic<int> fade_in_total_{0};

private:
    libusb_context*       ctx_    = nullptr;
    libusb_device_handle* handle_ = nullptr;
    libusb_device*        device_ = nullptr;

    std::atomic<bool>   running_{false};
    std::atomic<bool>   stop_requested_{false};
    std::atomic<double> actual_samples_per_uframe_{6.0};

    std::vector<libusb_transfer*>     transfers_;
    std::vector<std::vector<uint8_t>> buffers_;
    std::thread                       event_thread_;

    libusb_transfer*     feedback_transfer_ = nullptr;
    std::vector<uint8_t> feedback_buffer_;

    UsbAudioFormat current_format_;
    double         sample_accumulator_ = 0.0;
    int            audio_interface_    = 1;
    int            uac_version_        = 1;
    uint8_t        feature_unit_id_    = 0;
    int            ac_interface_       = 0;      // AudioControl interface (адресат FU-запросов)
    std::atomic<bool> hw_muted_{false};          // hardware mute сейчас включён нами

    // Streaming alt setting currently active on the device (-1 / 0 = none), and
    // whether current_format_ reflects a successfully negotiated format. A pure
    // sample-rate change on UAC2 keeps the same alt setting active through the
    // clock source, so there is no need to tear the alt setting down and back
    // up — doing so makes the DAC drop and re-lock its clock (audible pop) and
    // adds ~250 ms of sleeps in set_audio_format().
    int  active_alt_setting_ = -1;
    bool format_configured_  = false;

    std::unique_ptr<UsbAudioDescriptorParser> parser_;
    std::vector<UsbAudioFormat>               available_formats_;

    int                              buffer_ms_ = DEFAULT_RING_BUFFER_MS;
    std::unique_ptr<AudioRingBuffer> ring_buf_;

    std::atomic<uint32_t> underrun_count_{0};

    bool set_sample_rate_uac1(int sample_rate);
    bool set_sample_rate_uac2(int sample_rate, uint8_t clock_id);

    void fill_transfer_buffer(uint8_t* buf, size_t len);
    void free_transfers();
    void free_feedback();

    std::atomic<size_t> prebuffer_threshold_bytes_{0};
    void arm_prebuffer(int prebuffer_ms = 20) {
        if (prebuffer_ms <= 0 || current_format_.sample_rate <= 0) {
            prebuffer_threshold_bytes_.store(0, std::memory_order_relaxed);
            return;
        }
        size_t threshold = (size_t)current_format_.sample_rate * 2
                           * (size_t)current_format_.bytes_per_sample
                           * (size_t)prebuffer_ms / 1000;
        prebuffer_threshold_bytes_.store(threshold, std::memory_order_relaxed);
    }

    // flush_pending_: взводится из decode-потока (flush_ring_buffer),
    // снимается из event_thread в fill_transfer_buffer после reset().
    std::atomic<bool> flush_pending_{false};

    // seek_interrupt_: немедленно прерывает push_audio_blocking() из любого потока.
    // Взводится вместе с flush_pending_ в flush_ring_buffer().
    // Снимается в fill_transfer_buffer() из event_thread после обработки flush.
    // Also set by mute() to unblock any in-flight write, and cleared by unmute().
    std::atomic<bool> seek_interrupt_{false};

    // NEW: true from the moment mute() is called until unmute() clears it.
    // fill_transfer_buffer() checks this (after any fade-out has finished) to
    // hold steady digital silence without touching ring_buf_, while running_
    // stays true and the ISO transfer queue keeps flowing uninterrupted.
    std::atomic<bool> muted_{false};

    // Монотонный дедлайн (ns) окончания settle-gate; 0 = gate не активен.
    std::atomic<int64_t> settle_until_ns_{0};

    // Только event-thread: true, пока идёт текущий эпизод underrun (лог 1 раз на эпизод).
    bool underrun_episode_ = false;

    // true — на выходе сейчас реальное (не затухающее с нуля) аудио. Нужен, чтобы
    // отличить «горячий» flush (seek во время игры → играем затухающий хвост) от
    // «холодного» (seek сразу после старта/unmute, когда в ring_buf лежит лишь
    // свежедекодированное НАЧАЛО трека, которое нельзя выпускать на полной
    // громкости — это и был громкий фрагмент → щелчок перед fade-in).
    std::atomic<bool> audible_{false};

    // Только event-thread: состояние xorshift32 для write_silence().
    uint32_t dither_state_ = 0x2545F491u;

    // «Тишина» для ISO-потока: чистые нули либо keep-alive шум ±1 LSB
    // (см. kSilenceDither в .cpp). Вызывать только из fill_transfer_buffer().
    void write_silence(uint8_t* buf, size_t len);

    static void transfer_callback(libusb_transfer* transfer);
    static void feedback_callback(libusb_transfer* transfer);
    std::atomic<bool> stopping_{false};
};