#include "UsbAudioDriver.h"
#include <cmath>
#include <algorithm>
#include <android/log.h>
#include <pthread.h>
#include <sched.h>
#include <time.h>
#include <dlfcn.h>
#include <sys/resource.h>
#include <unistd.h>

#define LOG_TAG "UsbAudioDriver"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

static void sleep_ms(long ms) {
    struct timespec ts;
    ts.tv_sec  = ms / 1000;
    ts.tv_nsec = (ms % 1000) * 1000000L;
    nanosleep(&ts, nullptr);
}

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioDescriptorParser
// ─────────────────────────────────────────────────────────────────────────────

bool UsbAudioDescriptorParser::parse() {
    libusb_config_descriptor* config = nullptr;
    int r = libusb_get_active_config_descriptor(device_, &config);
    if (r < 0) {
        LOGE("get_active_config_descriptor: %s", libusb_error_name(r));
        return false;
    }

    LOGI("Parsing descriptors: %d interface(s)", (int)config->bNumInterfaces);

    for (int i = 0; i < (int)config->bNumInterfaces; i++) {
        const libusb_interface* iface = &config->interface[i];
        for (int j = 0; j < iface->num_altsetting; j++) {
            const libusb_interface_descriptor* alt = &iface->altsetting[j];
            LOGD("  Interface %d alt %d class=0x%02X subclass=0x%02X",
                 (int)alt->bInterfaceNumber, (int)alt->bAlternateSetting,
                 (int)alt->bInterfaceClass, (int)alt->bInterfaceSubClass);
            if (alt->bInterfaceClass != USB_CLASS_AUDIO) continue;

            if (alt->bInterfaceSubClass == USB_SUBCLASS_AUDIOCONTROL) {
                LOGI("  AudioControl iface=%d alt=%d", (int)alt->bInterfaceNumber, (int)alt->bAlternateSetting);
                parse_audio_control(alt);
            } else if (alt->bInterfaceSubClass == USB_SUBCLASS_AUDIOSTREAMING) {
                if (alt->bAlternateSetting > 0) {  // skip zero-bandwidth alt 0
                    LOGI("  AudioStreaming iface=%d alt=%d",
                         (int)alt->bInterfaceNumber, (int)alt->bAlternateSetting);
                    parse_audio_streaming(alt);
                }
            }
        }
    }

    libusb_free_config_descriptor(config);

    int total_formats = 0;
    for (auto it = formats_by_interface_.begin(); it != formats_by_interface_.end(); ++it) {
        LOGI("  Interface %d has %zu formats", (int)it->first, it->second.size());
        total_formats += (int)it->second.size();
    }

    LOGI("Parsing done: %d format(s), UAC%d",
         total_formats, uac_version_ ? uac_version_ : 1);
    return true;
}

// ── Audio Control interface ───────────────────────────────────────────────────

void UsbAudioDescriptorParser::parse_audio_control(
        const libusb_interface_descriptor* desc)
{
    const uint8_t* extra     = desc->extra;
    int            extra_len = desc->extra_length;
    int            pos       = 0;

    while (pos < extra_len) {
        if (pos + 2 > extra_len) break;
        uint8_t bLen  = extra[pos];
        uint8_t bType = extra[pos + 1];
        if (bLen < 2 || pos + bLen > extra_len) break;

        if (bType == 0x24) {   // CS_INTERFACE
            uint8_t subtype = extra[pos + 2];

            if (subtype == UAC1_AC_HEADER && pos + 5 <= extra_len) {
                uint16_t bcdADC = (uint16_t)(extra[pos + 3] | (extra[pos + 4] << 8));
                uac_version_ = (bcdADC >= 0x0200) ? 2 : 1;
                LOGI("  UAC%d (bcd=0x%04X)", uac_version_, (int)bcdADC);
            } else if (subtype == UAC2_AC_CLOCK_SOURCE && uac_version_ == 2) {
                parse_clock_source(extra + pos, (int)bLen);
            } else if (subtype == UAC1_AC_FEATURE_UNIT || subtype == UAC2_AC_FEATURE_UNIT) {
                parse_feature_unit(extra + pos, (int)bLen);
            }
        }
        pos += bLen;
    }
}

void UsbAudioDescriptorParser::parse_clock_source(const uint8_t* data, int len) {
    if (len < 8) return;
    UsbClockSource cs;
    cs.id         = data[3];
    cs.attributes = data[4];
    cs.controls   = data[5];
    clock_sources_.push_back(cs);
    LOGI("    ClockSource id=%d ctrl=0x%02X", (int)cs.id, (int)cs.controls);
}

void UsbAudioDescriptorParser::parse_feature_unit(const uint8_t* data, int len) {
    if (len < 6) return;
    UsbFeatureUnit fu;
    fu.id        = data[3];
    fu.source_id = data[4];
    feature_units_.push_back(fu);
    LOGI("    FeatureUnit id=%d src=%d", (int)fu.id, (int)fu.source_id);
}

std::vector<int> UsbAudioDescriptorParser::query_uac2_sample_rates(uint8_t clock_id) {
    std::vector<int> rates;
    uint8_t buf[2 + 12 * 16] = {};  // up to 16 frequency ranges

    // Try AC interface 0..2 — some devices bind the clock entity to a non-zero IF
    int r = -1;
    for (uint8_t ac_if = 0; ac_if <= 2; ac_if++) {
        r = libusb_control_transfer(handle_,
                                    0xA1,                                // Device→Host, Class, Interface
                                    UAC2_CS_RANGE,                       // 0x02
                                    0x0100,                              // CS_SAM_FREQ_CONTROL
                                    (uint16_t)((clock_id << 8) | ac_if),
                                    buf, (uint16_t)sizeof(buf), 1000);
        if (r >= 4) {
            LOGI("    UAC2 GET_RANGE clock %d on AC if %d: %d bytes",
                 (int)clock_id, (int)ac_if, r);
            break;
        }
    }

    if (r < 4) {
        LOGW("    UAC2 GET_RANGE clock %d: %s", (int)clock_id, libusb_error_name(r));
        // Last resort: GET_CUR for current rate only (still better than inventing)
        uint8_t cur[4] = {};
        int rc = libusb_control_transfer(handle_,
                                         0xA1, UAC2_CS_CUR, 0x0100,
                                         (uint16_t)((clock_id << 8) | 0x00),
                                         cur, 4, 1000);
        if (rc == 4) {
            uint32_t freq = (uint32_t)(cur[0]|(cur[1]<<8)|(cur[2]<<16)|(cur[3]<<24));
            if (freq >= 8000 && freq <= 768000) {
                LOGI("    UAC2 GET_CUR rate=%u (range unavailable)", freq);
                rates.push_back((int)freq);
            }
        }
        return rates;
    }

    uint16_t num_ranges = (uint16_t)(buf[0] | (buf[1] << 8));
    LOGI("    UAC2 clock %d: %d range(s)", (int)clock_id, (int)num_ranges);

    int pos = 2;
    for (int i = 0; i < (int)num_ranges && pos + 12 <= r; i++, pos += 12) {
        uint32_t lo   = (uint32_t)(buf[pos]|(buf[pos+1]<<8)|(buf[pos+2]<<16)|(buf[pos+3]<<24));
        uint32_t hi   = (uint32_t)(buf[pos+4]|(buf[pos+5]<<8)|(buf[pos+6]<<16)|(buf[pos+7]<<24));
        uint32_t step = (uint32_t)(buf[pos+8]|(buf[pos+9]<<8)|(buf[pos+10]<<16)|(buf[pos+11]<<24));

        if (step == 0 || lo == hi) {
            if (lo > 0) rates.push_back((int)lo);
        } else {
            static const int kStd[] = {
                    44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 0
            };
            for (int k = 0; kStd[k]; k++)
                if ((uint32_t)kStd[k] >= lo && (uint32_t)kStd[k] <= hi)
                    rates.push_back(kStd[k]);
            if (rates.empty() && lo > 0)
                rates.push_back((int)lo);
        }
    }
    return rates;
}

// ── Audio Streaming interface ─────────────────────────────────────────────────

void UsbAudioDescriptorParser::parse_audio_streaming(
        const libusb_interface_descriptor* desc)
{
    const uint8_t* extra     = desc->extra;
    int            extra_len = desc->extra_length;
    int            pos       = 0;

    int      format_tag     = 0x01;  // default PCM
    int      bit_resolution = 0;
    uint8_t  clock_id       = 0;
    std::vector<int> sample_rates;

    UsbAudioFormat fmt;
    fmt.alt_setting = desc->bAlternateSetting;
    fmt.uac_version = uac_version_;

    // ── Walk class-specific AS descriptors ────────────────────────────────────
    while (pos < extra_len) {
        if (pos + 2 > extra_len) break;
        uint8_t bLen  = extra[pos];
        uint8_t bType = extra[pos + 1];
        if (bLen < 2 || pos + bLen > extra_len) break;

        if (bType == 0x24 && pos + 3 <= extra_len) {
            uint8_t subtype = extra[pos + 2];

            if (subtype == UAC1_AS_GENERAL) {
                if (uac_version_ == 2 && bLen >= 10) {
                    // UAC2 AS_GENERAL (USB Audio Class 2.0 Table 4-27):
                    //   [3]=bTerminalLink  [4]=bmControls  [5]=bFormatType
                    //   [6..9]=bmFormats (bitmap, bit0=PCM)
                    // Clock is NOT here — comes from Clock Source entity on AC.
                    uint8_t fmt_type = extra[pos + 5];
                    uint32_t bmFormats = (uint32_t)(
                            extra[pos + 6] | (extra[pos + 7] << 8) |
                            (extra[pos + 8] << 16) | (extra[pos + 9] << 24));
                    // Treat as PCM if TYPE_I and PCM bit set; otherwise raw/DSD-ish
                    format_tag = (fmt_type == 0x01 && (bmFormats & 0x1)) ? 0x01 : 0x00;
                    LOGD("    UAC2 AS General: fmtType=%d bmFormats=0x%08X → %s",
                         (int)fmt_type, bmFormats,
                         format_tag == 0x01 ? "PCM" : "RAW/DSD");
                } else if (bLen >= 7) {
                    // UAC1: [4..5]=wFormatTag
                    format_tag = extra[pos + 4] | (extra[pos + 5] << 8);
                    LOGD("    UAC1 AS General: wFormatTag=0x%04X", format_tag);
                }
            } else if (subtype == UAC1_AS_FORMAT_TYPE) {
                if (uac_version_ == 2 && bLen >= 6) {
                    // UAC2 Format Type I: [4]=bSubslotSize [5]=bBitResolution
                    bit_resolution = extra[pos + 5];
                    LOGD("    UAC2 FormatType: bBitRes=%d", bit_resolution);
                } else if (bLen >= 8) {
                    // UAC1 Format Type I: [6]=bBitRes, [7]=bSamFreqType
                    bit_resolution     = extra[pos + 6];
                    uint8_t freq_type  = extra[pos + 7];
                    LOGD("    UAC1 FormatType: bBitRes=%d bSamFreqType=%d",
                         bit_resolution, (int)freq_type);

                    if (freq_type == 0) {
                        // Continuous: [8..10]=lo, [11..13]=hi
                        if (bLen >= 14) {
                            uint32_t lo = (uint32_t)(extra[pos+8]|(extra[pos+9]<<8)|(extra[pos+10]<<16));
                            uint32_t hi = (uint32_t)(extra[pos+11]|(extra[pos+12]<<8)|(extra[pos+13]<<16));
                            static const int kStd[] = {
                                    44100,48000,88200,96000,176400,192000,352800,384000,0
                            };
                            for (int k = 0; kStd[k]; k++)
                                if ((uint32_t)kStd[k] >= lo && (uint32_t)kStd[k] <= hi)
                                    sample_rates.push_back(kStd[k]);
                        }
                    } else {
                        // Discrete
                        int n = (int)freq_type;
                        for (int k = 0; k < n; k++) {
                            int off = pos + 8 + k * 3;
                            if (off + 3 > extra_len) break;
                            uint32_t f = (uint32_t)(extra[off]|(extra[off+1]<<8)|(extra[off+2]<<16));
                            if (f > 0) sample_rates.push_back((int)f);
                        }
                    }
                }
            }
        }
        pos += bLen;
    }

    // ── Parse standard endpoint descriptors ───────────────────────────────────
    for (int k = 0; k < (int)desc->bNumEndpoints; k++) {
        const libusb_endpoint_descriptor* ep = &desc->endpoint[k];
        if ((ep->bmAttributes & 0x03) != LIBUSB_TRANSFER_TYPE_ISOCHRONOUS) continue;

        UsbEndpointInfo epi;
        epi.address  = ep->bEndpointAddress;
        // High-speed: bits 10..11 = additional transactions per microframe
        {
            int base = ep->wMaxPacketSize & 0x07FF;
            int mult = ((ep->wMaxPacketSize >> 11) & 0x03) + 1;
            epi.max_packet_size = (uint16_t)(base * mult);
        }
        epi.interval  = ep->bInterval;
        epi.sync_type = (uint8_t)(ep->bmAttributes & 0x0C);

        bool is_in = (ep->bEndpointAddress & 0x80) != 0;
        // Usage Type bits 4-5: 0=data, 1=feedback, 2=implicit feedback
        uint8_t usage = (uint8_t)((ep->bmAttributes >> 4) & 0x03);
        if (is_in || usage == 1) {
            fmt.feedback_endpoint = epi;
            fmt.has_feedback      = true;
            LOGI("    Feedback EP 0x%02X maxPkt=%d",
                 (int)epi.address, (int)epi.max_packet_size);
        } else {
            fmt.endpoint = epi;
            LOGI("    Audio OUT EP 0x%02X maxPkt=%d",
                 (int)epi.address, (int)epi.max_packet_size);
        }
    }

    if (fmt.endpoint.address == 0) {
        LOGD("    Alt %d: no OUT endpoint — skipping", fmt.alt_setting);
        return;
    }
    if (fmt.endpoint.max_packet_size == 0) {
        LOGW("    Alt %d: OUT EP maxPacket=0 — skipping (broken descriptor)",
             fmt.alt_setting);
        return;
    }

    // ── Resolve sample rates ──────────────────────────────────────────────────
    // UAC2: try every known Clock Source entity (AS_GENERAL has no clock id)
    if (uac_version_ == 2 && sample_rates.empty()) {
        std::vector<uint8_t> clocks;
        if (clock_id != 0) clocks.push_back(clock_id);
        for (const auto& cs : clock_sources_) {
            if (std::find(clocks.begin(), clocks.end(), cs.id) == clocks.end())
                clocks.push_back(cs.id);
        }
        for (uint8_t cid : clocks) {
            LOGI("    Querying UAC2 clock %d...", (int)cid);
            sample_rates = query_uac2_sample_rates(cid);
            if (!sample_rates.empty()) {
                clock_id = cid;
                break;
            }
        }
    }

    if (sample_rates.empty()) {
        bool dsd_tag = (format_tag != 0x01);
        if (dsd_tag) {
            // DoP rates only — never invent PCM rates on a DSD alt
            sample_rates = {88200, 176400, 352800};
        } else {
            // GET_RANGE failed / no discrete rates in descriptor.
            // Offer the full standard PCM matrix, but drop rates that cannot
            // fit the endpoint's wMaxPacketSize (nominal bytes/µframe =
            // rate * 2ch * bps / 8000). Adaptive mode may need ~2× headroom.
            // Official Dawn Pro matrix is the full set: 44.1…384 + DSD DoP.
            static const int kStd[] = {
                    44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 0
            };
            int bps_guess = (bit_resolution > 0) ? ((bit_resolution + 7) / 8) : 2;
            if (bps_guess < 2) bps_guess = 2;
            int max_pkt = (int)fmt.endpoint.max_packet_size;
            for (int i = 0; kStd[i]; i++) {
                int need = (kStd[i] * 2 * bps_guess) / 8000;
                if (need < 1) need = 1;
                if (max_pkt <= 0 || need <= max_pkt * 2)
                    sample_rates.push_back(kStd[i]);
            }
            if (sample_rates.empty()) {
                // max_pkt tiny / unknown — still expose common rates so
                // find_best_format can match the file rather than invent nothing
                for (int i = 0; kStd[i]; i++) sample_rates.push_back(kStd[i]);
            }
            LOGI("    Fallback PCM rates for alt %d: %d entries (maxPkt=%d, bps=%d)",
                 fmt.alt_setting, (int)sample_rates.size(), max_pkt, bps_guess);
        }
        LOGI("    Fallback rates for alt %d (%d entries, maxPkt=%d)",
             fmt.alt_setting, (int)sample_rates.size(),
             (int)fmt.endpoint.max_packet_size);
    }

    // ── Resolve bit depth ─────────────────────────────────────────────────────
    if (bit_resolution == 0) {
        switch (desc->bAlternateSetting) {
            case 1: bit_resolution = 16; break;
            case 2: bit_resolution = 24; break;
            default: bit_resolution = 32; break;
        }
        LOGI("    Assumed %d-bit for alt %d", bit_resolution, fmt.alt_setting);
    }

    // ── Resolve clock source ──────────────────────────────────────────────────
    fmt.clock_source_id  = clock_id;
    fmt.has_clock_source = (clock_id != 0);

    if (!clock_sources_.empty()) {
        bool found = false;
        for (size_t i = 0; i < clock_sources_.size(); i++)
            if (clock_sources_[i].id == clock_id) { found = true; break; }
        if (!found) {
            fmt.clock_source_id  = clock_sources_[0].id;
            fmt.has_clock_source = true;
        }
    }

    if (!feature_units_.empty())
        fmt.feature_unit_id = feature_units_[0].id;

    // ── Set format type ───────────────────────────────────────────────────────
    fmt.bit_depth = bit_resolution;
    switch (bit_resolution) {
        case 16: fmt.format_type = UsbAudioFormatType::PCM_S16_LE; fmt.bytes_per_sample = 2; break;
        case 24: fmt.format_type = UsbAudioFormatType::PCM_S24_3LE; fmt.bytes_per_sample = 3; break;
        case 32: fmt.format_type = UsbAudioFormatType::PCM_S32_LE; fmt.bytes_per_sample = 4; break;
        default:
            LOGW("    Unknown bit_resolution=%d, defaulting to 24-bit", bit_resolution);
            fmt.format_type = UsbAudioFormatType::PCM_S24_3LE;
            fmt.bytes_per_sample = 3;
            fmt.bit_depth = 24;
            break;
    }

    bool is_dsd_tag = (format_tag != 0x01);

    // ── Emit one entry per sample rate ────────────────────────────────────────
    for (size_t si = 0; si < sample_rates.size(); si++) {
        int rate = sample_rates[si];
        UsbAudioFormat f = fmt;
        f.sample_rate = rate;

        if (is_dsd_tag && bit_resolution == 24 &&
            (rate == 88200 || rate == 176400 || rate == 352800))
        {
            f.is_dsd      = true;
            f.format_type = UsbAudioFormatType::DSD_DoP24;
            if      (rate == 88200)  f.name = "DSD64 (DoP24)";
            else if (rate == 176400) f.name = "DSD128 (DoP24)";
            else                     f.name = "DSD256 (DoP24)";
        } else {
            f.name = "PCM " + std::to_string(rate / 1000) + "kHz "
                     + std::to_string(bit_resolution) + "-bit";
        }

        formats_by_interface_[desc->bInterfaceNumber].push_back(f);
        LOGI("    + %s (EP=0x%02X alt=%d)", f.name.c_str(),
             (int)f.endpoint.address, f.alt_setting);
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioEnhancedDriver
// ─────────────────────────────────────────────────────────────────────────────

UsbAudioEnhancedDriver::UsbAudioEnhancedDriver()
// ring_buf_ создаётся в setup_transfers() динамически,
// здесь инициализируем заглушкой чтобы указатель не был null.
        : ring_buf_(std::make_unique<AudioRingBuffer>(4096))
{}

UsbAudioEnhancedDriver::~UsbAudioEnhancedDriver() {
    close();
}

// ─── open ─────────────────────────────────────────────────────────────────────

bool UsbAudioEnhancedDriver::open(libusb_context* ctx,
                                  uint16_t vid, uint16_t pid,
                                  int fd, bool use_android_fd)
{
    ctx_ = ctx;

    // ── Open the device ───────────────────────────────────────────────────────
    if (use_android_fd && fd > 0) {
        int r = libusb_wrap_sys_device(ctx, (intptr_t)fd, &handle_);
        if (r == 0 && handle_) {
            LOGI("Opened via wrap_sys_device fd=%d", fd);
        } else {
            LOGW("wrap_sys_device failed (fd=%d r=%d), trying VID/PID", fd, r);
            handle_ = nullptr;
        }
    }

    if (!handle_) {
        // libusb_open_device_with_vid_pid() scans /dev/bus/usb directly,
        // which SELinux blocks for untrusted_app context on Android.
        // The only valid path on Android is libusb_wrap_sys_device() with
        // the file descriptor from UsbManager.openDevice().
        // If we're here it means wrap_sys_device failed or no fd was given —
        // either way we cannot proceed without a valid Android-issued fd.
        LOGE("Cannot open USB device VID=0x%04X PID=0x%04X: "
             "wrap_sys_device failed and VID/PID scan is blocked by SELinux "
             "(untrusted_app). Pass a valid fd via nativeSetPendingUsbFd().",
             vid, pid);
        return false;
    }

    device_ = libusb_get_device(handle_);

    // Enable automatic kernel driver detachment (helps on Linux, harmless on Android)
    libusb_set_auto_detach_kernel_driver(handle_, 1);

    // ── Detach kernel driver (Linux host; no-op on Android) + claim ───────────
    for (int i = 0; i <= 2; i++) {
        if (libusb_kernel_driver_active(handle_, i) == 1) {
            libusb_detach_kernel_driver(handle_, i);
            sleep_ms(50);
        }
        if (libusb_claim_interface(handle_, i) == 0) {
            LOGI("Claimed interface %d", i);
        }
    }

    // ── Parse descriptors ─────────────────────────────────────────────────────
    parser_.reset(new UsbAudioDescriptorParser(device_, handle_));
    if (!parser_->parse()) {
        LOGE("Descriptor parsing failed");
        close();
        return false;
    }

    uac_version_ = parser_->get_uac_version();

    // Find the first interface that has audio formats
    available_formats_.clear();
    for (int iface_num = 0; iface_num <= 2; iface_num++) {
        auto fmts = parser_->get_formats((uint8_t)iface_num);
        if (!fmts.empty()) {
            audio_interface_ = iface_num;
            available_formats_ = fmts;
            LOGI("Using audio interface %d with %zu formats", iface_num, fmts.size());
            break;
        }
    }

    if (available_formats_.empty()) {
        LOGE("No audio formats found on any interface");
        close();
        return false;
    }

    // ── Device-specific format tables ───────────────────────────────────────
    // Generic UAC descriptor parsing mis-labels Moondrop Dawn Pro (and similar
    // CS43131 dongles): 88.2 / 176.4 / 352.8 alts are DSD-DoP only, not PCM.
    // The first working Dawn Pro driver hard-coded the real matrix:
    //   alt1  48 kHz  S16
    //   alt2  96 kHz  S24_3LE
    //   alt3  192/384 kHz  S32
    //   alt4  88.2/176.4/352.8  DSD DoP
    // Without this override, find_best_format happily picks "PCM 88kHz" for a
    // 44.1/48/96 source and forces a nonsense resample path (seen in the UI as
    // 96→88, 48→88, 44.1→88).
    // Known-device safety net: only when automatic parse produced nothing usable
    // (empty list or every entry has max_packet_size==0). Prefer the improved
    // descriptor path for all other cases.
    bool parse_unusable = available_formats_.empty();
    if (!parse_unusable) {
        parse_unusable = true;
        for (const auto& f : available_formats_) {
            if (f.endpoint.max_packet_size > 0 && f.sample_rate > 0 && !f.is_dsd) {
                parse_unusable = false;
                break;
            }
        }
    }
    if (parse_unusable && vid == 0x2fc6 && pid == 0xf06a) {
        LOGI("Moondrop Dawn Pro: parse unusable — applying known format table");

        // Keep endpoint / feedback / clock info from the first parsed entry
        UsbAudioFormat base = available_formats_[0];
        // Dawn Pro streaming interface is 1, OUT EP 0x01, feedback 0x81
        // (matches the original main_full.cpp test driver). Prefer parser
        // values when present; fall back to the known constants.
        if (base.endpoint.address == 0) {
            base.endpoint.address = 0x01;
            base.endpoint.max_packet_size = 776;
            base.endpoint.interval = 1;
        }
        if (!base.has_feedback || base.feedback_endpoint.address == 0) {
            base.has_feedback = true;
            base.feedback_endpoint.address = 0x81;
            base.feedback_endpoint.max_packet_size = 4;
            base.feedback_endpoint.interval = 1;
        }
        audio_interface_ = 1;  // Dawn Pro AS interface

        auto make = [&](int rate, int alt, int bits, UsbAudioFormatType type,
                        int bps, bool dsd, const char* name) -> UsbAudioFormat {
            UsbAudioFormat f = base;
            f.sample_rate = rate;
            f.alt_setting = alt;
            f.bit_depth = bits;
            f.format_type = type;
            f.bytes_per_sample = bps;
            f.is_dsd = dsd;
            f.name = name;
            f.uac_version = base.uac_version ? base.uac_version : 1;
            return f;
        };

        available_formats_.clear();
        // Official Moondrop Dawn Pro matrix (LED: red ≤96, green 176.4–192, blue ≥352.8)
        // PCM on alts 1–3 — full rate set; bit depth follows alt (16 / 24 / 32)
        static const int kPcmRates[] = {
                44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000
        };
        for (int rate : kPcmRates) {
            int alt, bits, bps;
            UsbAudioFormatType type;
            if (rate <= 96000) {
                // Prefer alt matching bit depth tiers; rates ≤96 share red LED
                alt = (rate <= 48000) ? 1 : 2;
                if (alt == 1) { bits = 16; bps = 2; type = UsbAudioFormatType::PCM_S16_LE; }
                else          { bits = 24; bps = 3; type = UsbAudioFormatType::PCM_S24_3LE; }
            } else if (rate <= 192000) {
                alt = 3; bits = 32; bps = 4; type = UsbAudioFormatType::PCM_S32_LE;
            } else {
                alt = 3; bits = 32; bps = 4; type = UsbAudioFormatType::PCM_S32_LE;
            }
            char name[48];
            snprintf(name, sizeof(name), "PCM %gkHz %d-bit", rate / 1000.0, bits);
            available_formats_.push_back(make(rate, alt, bits, type, bps, false, name));
        }
        // Also expose 24-bit and 32-bit variants for mid rates so find_best can
        // match file bit depth without forcing a rate change.
        for (int rate : {44100, 48000, 88200, 96000}) {
            char n24[48];
            snprintf(n24, sizeof(n24), "PCM %gkHz 24-bit", rate / 1000.0);
            available_formats_.push_back(
                    make(rate, 2, 24, UsbAudioFormatType::PCM_S24_3LE, 3, false, n24));
        }
        for (int rate : {44100, 48000, 88200, 96000, 176400, 192000}) {
            char n32[48];
            snprintf(n32, sizeof(n32), "PCM %gkHz 32-bit", rate / 1000.0);
            available_formats_.push_back(
                    make(rate, 3, 32, UsbAudioFormatType::PCM_S32_LE, 4, false, n32));
        }
        // DSD DoP (alt 4) — only when want_dsd=true
        available_formats_.push_back(make(88200,  4, 24, UsbAudioFormatType::DSD_DoP24, 3, true, "DSD64 (DoP)"));
        available_formats_.push_back(make(176400, 4, 24, UsbAudioFormatType::DSD_DoP24, 3, true, "DSD128 (DoP)"));
        available_formats_.push_back(make(352800, 4, 24, UsbAudioFormatType::DSD_DoP24, 3, true, "DSD256 (DoP)"));

        for (const auto& f : available_formats_) {
            LOGI("  Dawn Pro format: %s (alt=%d)", f.name.c_str(), f.alt_setting);
        }
    }

    const auto& fus = parser_->get_feature_units();
    if (!fus.empty()) feature_unit_id_ = fus[0].id;

    current_format_ = available_formats_[0];

    LOGI("USB Audio ready: UAC%d, %zu format(s), feature_unit=%d",
         uac_version_, available_formats_.size(), (int)feature_unit_id_);
    return true;
}

// ─── close ───────────────────────────────────────────────────────────────────

void UsbAudioEnhancedDriver::close() {
    if (running_.load()) stop();

    free_transfers();
    free_feedback();

    if (handle_) {
        libusb_set_interface_alt_setting(handle_, audio_interface_, 0);
        sleep_ms(50);
        for (int i = 0; i <= 2; i++)
            libusb_release_interface(handle_, i);
        libusb_close(handle_);
        handle_ = nullptr;
    }
    device_ = nullptr;
    parser_.reset();
}

// ─── find_best_format ────────────────────────────────────────────────────────
//
// Стратегия выбора формата DAC для заданного source_rate / bit_depth:
//
//  1. Точное совпадение rate + bit_depth                       → идеально
//  2. Точное совпадение rate, любой bit_depth (конверсия бит)  → отлично
//  3. То же семейство (44.1k ↔ 88.2k ↔ 176.4k ↔ 352.8k  или
//                      48k   ↔ 96k  ↔ 192k  ↔ 384k),
//     любой rate/bit_depth — выбираем по score:
//       score = −|rate_ratio − 1| * 10  (меньше отклонение → выше score)
//             + (bit_depth_dac == bit_depth_src ? +2 : 0)
//             + (bit_depth_dac >  bit_depth_src ? +1 : 0)
//     Это гарантирует минимальный ресемплинг внутри одного семейства.
//  4. Любой rate/bit_depth — та же оценка, но без штрафа за смену семейства.
//     Нужно для DAC, у которых только одно семейство (например, только 44.1k),
//     а трек в 48k-семействе — выбираем ближайший по rate.
//  5. Жёсткий fallback: первый не-DSD формат (как было раньше).
//
// Так для 192 kHz/32-bit на ЦАП с только {88k,176k,352k}/32-bit
// будет выбран 176kHz/32-bit (ratio=0.917, ближе всего к 1.0),
// а не 88kHz/16-bit как раньше.

static int sample_rate_family(int rate) {
    // Возвращает «базу» семейства: 44100 или 48000.
    // Стандартные кратные: 44100*n или 48000*n (n = 1,2,4,8,16,…)
    // Простой способ: делим до тех пор пока > 50000.
    while (rate > 50000) rate /= 2;
    // Округляем к ближайшей базе
    return (abs(rate - 44100) < abs(rate - 48000)) ? 44100 : 48000;
}

const UsbAudioFormat* UsbAudioEnhancedDriver::find_best_format(
        int sample_rate, int bit_depth, bool want_dsd) const
{
    if (available_formats_.empty()) return nullptr;

    // 1. Точное совпадение rate + bit_depth
    for (const auto& f : available_formats_) {
        if (f.sample_rate == sample_rate && f.bit_depth == bit_depth && f.is_dsd == want_dsd)
            return &f;
    }

    // 2. Точное совпадение rate, любой bit_depth
    for (const auto& f : available_formats_) {
        if (f.sample_rate == sample_rate && f.is_dsd == want_dsd) {
            LOGI("find_best_format: using %s (bit depth %d→%d, rate exact)",
                 f.name.c_str(), bit_depth, f.bit_depth);
            return &f;
        }
    }

    // Вспомогательная лямбда — score для кандидата (выше = лучше)
    // rate_ratio = dac_rate / src_rate; идеал = 1.0
    // Мы предпочитаем ближайший к source_rate сверху (upsampling лучше downsampling),
    // но downsampling в ближайший тоже лучше чем в самый далёкий.
    auto score = [&](const UsbAudioFormat& f) -> float {
        float ratio = (float)f.sample_rate / (float)sample_rate;
        // Штраф за отклонение от 1.0; upsampling чуть предпочтительнее downsampling
        float penalty = (ratio >= 1.0f)
                        ? (ratio - 1.0f)            // upsampling: небольшой штраф
                        : (1.0f / ratio - 1.0f) * 1.2f; // downsampling: чуть хуже
        float s = -penalty * 10.0f;
        if (f.bit_depth == bit_depth) s += 2.0f;  // точный bit depth
        else if (f.bit_depth > bit_depth) s += 1.0f; // можно усечь без потерь
        return s;
    };

    int src_family = sample_rate_family(sample_rate);

    // 3. То же семейство частот (нет смены клока), лучший score
    const UsbAudioFormat* best = nullptr;
    float best_score = -1e9f;
    for (const auto& f : available_formats_) {
        if (f.is_dsd != want_dsd) continue;
        if (sample_rate_family(f.sample_rate) != src_family) continue;
        float s = score(f);
        if (s > best_score) { best_score = s; best = &f; }
    }
    if (best) {
        LOGI("find_best_format: same family → %s (src %d Hz %d-bit)",
             best->name.c_str(), sample_rate, bit_depth);
        return best;
    }

    // 4. Любое семейство — лучший score (DAC не поддерживает нужное семейство)
    best = nullptr; best_score = -1e9f;
    for (const auto& f : available_formats_) {
        if (f.is_dsd != want_dsd) continue;
        float s = score(f);
        if (s > best_score) { best_score = s; best = &f; }
    }
    if (best) {
        LOGW("find_best_format: cross-family fallback → %s (src %d Hz %d-bit, family %d→%d)",
             best->name.c_str(), sample_rate, bit_depth,
             src_family, sample_rate_family(best->sample_rate));
        return best;
    }

    // 5. Абсолютный fallback: первый не-DSD формат
    for (const auto& f : available_formats_) {
        if (!f.is_dsd) {
            LOGW("find_best_format: last resort fallback to %s", f.name.c_str());
            return &f;
        }
    }
    return nullptr;
}

// ─── set_audio_format ────────────────────────────────────────────────────────

bool UsbAudioEnhancedDriver::set_audio_format(const UsbAudioFormat& fmt) {
    // Validate the format is in our known list
    bool valid = false;
    for (size_t i = 0; i < available_formats_.size(); i++) {
        const UsbAudioFormat& f = available_formats_[i];
        if (f.sample_rate == fmt.sample_rate &&
            f.alt_setting == fmt.alt_setting  &&
            f.is_dsd      == fmt.is_dsd)
        { valid = true; break; }
    }
    if (!valid) {
        LOGE("set_audio_format: %s not in available list", fmt.name.c_str());
        return false;
    }

    current_format_ = fmt;
    LOGI("set_audio_format: %s (alt=%d)", fmt.name.c_str(), fmt.alt_setting);

    // ── Step 1: Reset to alt 0 (zero-bandwidth) ───────────────────────────────
    int r = libusb_set_interface_alt_setting(handle_, audio_interface_, 0);
    if (r < 0) {
        LOGE("  alt 0 reset failed: %s", libusb_error_name(r));
        return false;
    }
    LOGI("  alt 0 reset OK");
    sleep_ms(100);

    // ── Step 2: Activate target alt setting ───────────────────────────────────
    r = libusb_set_interface_alt_setting(handle_, audio_interface_, fmt.alt_setting);
    if (r < 0) {
        LOGE("  alt %d activate failed: %s", fmt.alt_setting, libusb_error_name(r));
        return false;
    }
    LOGI("  alt %d activated OK", fmt.alt_setting);
    sleep_ms(150);

    // ── Step 3: Set sample rate ───────────────────────────────────────────────
    bool ok;
    if (uac_version_ == 2 && fmt.has_clock_source)
        ok = set_sample_rate_uac2(fmt.sample_rate, fmt.clock_source_id);
    else
        ok = set_sample_rate_uac1(fmt.sample_rate);

    if (!ok) {
        LOGW("  Sample rate SET_CUR failed — device may auto-configure");
    } else {
        LOGI("  Sample rate set to %d Hz", fmt.sample_rate);
    }
    sleep_ms(100);

    // Reset accumulator
    actual_samples_per_uframe_.store((double)fmt.sample_rate / 8000.0,
                                     std::memory_order_relaxed);
    sample_accumulator_ = 0.0;

    LOGI("  Ready: %d Hz / %d-bit / %s",
         fmt.sample_rate, fmt.bit_depth, fmt.is_dsd ? "DSD/DoP" : "PCM");
    return true;
}

// ─── set_sample_rate_uac1 ────────────────────────────────────────────────────

bool UsbAudioEnhancedDriver::set_sample_rate_uac1(int sample_rate) {
    // 3-byte UAC1 standard (endpoint destination, bmRequestType 0x22)
    uint8_t data3[3] = {
            (uint8_t)( sample_rate        & 0xFF),
            (uint8_t)((sample_rate >> 8)  & 0xFF),
            (uint8_t)((sample_rate >> 16) & 0xFF)
    };
    // 4-byte variant used by Moondrop Dawn Pro / some CS43131 dongles
    // (interface destination, bmRequestType 0x21) — see main_full.cpp
    uint8_t data4[4] = {
            (uint8_t)( sample_rate        & 0xFF),
            (uint8_t)((sample_rate >> 8)  & 0xFF),
            (uint8_t)((sample_rate >> 16) & 0xFF),
            (uint8_t)((sample_rate >> 24) & 0xFF)
    };

    // Dawn Pro order first: 0x21 + 4 bytes + wIndex 0x0500 / 0x0300
    {
        const uint16_t idx[] = {0x0500, 0x0300, 0x0100};
        for (uint16_t wIndex : idx) {
            int r = libusb_control_transfer(handle_,
                                            0x21, UAC1_SET_CUR, 0x0100, wIndex, data4, 4, 1000);
            if (r == 4) {
                LOGI("  UAC1 SET_CUR OK (iface 0x21, 4-byte, idx=0x%04X)", (int)wIndex);
                return true;
            }
        }
    }

    // Generic UAC1 endpoint path
    const uint16_t eps[] = {0x0100, 0x0101, 0x0500, 0x0300, 0x0200};
    for (int i = 0; i < 5; i++) {
        int r = libusb_control_transfer(handle_,
                                        0x22, UAC1_SET_CUR, 0x0100, eps[i], data3, 3, 1000);
        if (r == 3) {
            LOGI("  UAC1 SET_CUR OK (ep 0x22, 3-byte, idx=0x%04X)", (int)eps[i]);
            return true;
        }
    }
    LOGW("  UAC1 SET_CUR failed on all variants");
    return false;
}

// ─── set_sample_rate_uac2 ────────────────────────────────────────────────────

bool UsbAudioEnhancedDriver::set_sample_rate_uac2(int sample_rate, uint8_t clock_id) {
    uint8_t data[4] = {
            (uint8_t)( sample_rate        & 0xFF),
            (uint8_t)((sample_rate >> 8)  & 0xFF),
            (uint8_t)((sample_rate >> 16) & 0xFF),
            (uint8_t)((sample_rate >> 24) & 0xFF)
    };
    int r = libusb_control_transfer(handle_,
                                    0x21, UAC2_CS_CUR, 0x0100,
                                    (uint16_t)((clock_id << 8) | 0x00),
                                    data, 4, 1000);
    if (r == 4) {
        LOGI("  UAC2 Clock Source SET_CUR OK (clock_id=%d)", (int)clock_id);
        return true;
    }
    LOGW("  UAC2 SET_CUR failed (%s), trying UAC1 fallback", libusb_error_name(r));
    return set_sample_rate_uac1(sample_rate);
}

// ─── free helpers ─────────────────────────────────────────────────────────────

void UsbAudioEnhancedDriver::free_transfers() {
    for (size_t i = 0; i < transfers_.size(); i++) {
        if (transfers_[i]) libusb_free_transfer(transfers_[i]);
    }
    transfers_.clear();
    buffers_.clear();
}

void UsbAudioEnhancedDriver::free_feedback() {
    if (feedback_transfer_) {
        libusb_free_transfer(feedback_transfer_);
        feedback_transfer_ = nullptr;
    }
    feedback_buffer_.clear();
}

// ─── setup_transfers ─────────────────────────────────────────────────────────
bool UsbAudioEnhancedDriver::setup_transfers() {
    free_transfers();

    // FIX: guard на NULL handle_.
    //
    // Без этой проверки: libusb_fill_iso_transfer(t, NULL, ...) записывает
    // NULL в t->dev_handle. Затем libusb_submit_transfer(t) разыменовывает
    // t->dev_handle->dev (offset 8 от dev_handle) = NULL+8 = 0x8 → SIGSEGV.
    //
    // handle_ может быть NULL если:
    //   - reusingContext=true, но предыдущая сессия завершилась некорректно
    //   - device disconnect между stop() и setup_transfers()
    // В обоих случаях возвращаем false → openLibUsb() завершится с ошибкой,
    // nativeInit вернёт false, Kotlin получит сигнал переоткрыть устройство.
    if (!handle_) {
        LOGE("setup_transfers: handle_ is NULL — cannot fill ISO transfers");
        return false;
    }

    // ── Динамический размер ring buffer ──────────────────────────────────────
    {
        const int    sr      = (current_format_.sample_rate > 0) ? current_format_.sample_rate : 44100;
        const int    bps     = (current_format_.bytes_per_sample > 0) ? current_format_.bytes_per_sample : 2;
        const size_t raw     = (size_t)sr * 2 * bps * buffer_ms_ / 1000;
        const size_t ring_sz = (raw + 4095) & ~(size_t)4095;
        ring_buf_ = std::make_unique<AudioRingBuffer>(ring_sz);
        LOGI("setup_transfers: ring buffer = %zu bytes (%d ms @ %d Hz/%d-bit/stereo)",
             ring_sz, buffer_ms_, sr, bps * 8);
    }

    if (current_format_.endpoint.address == 0) {
        LOGE("setup_transfers: no OUT endpoint configured");
        return false;
    }

    const int dev_frame  = current_format_.bytes_per_sample * 2;
    const int sr         = current_format_.sample_rate;
    const int nominal_fr = sr / 8000;
    const int nominal_b  = nominal_fr * dev_frame;
    int       ep_max     = (int)current_format_.endpoint.max_packet_size;
    const int max_pkt    = (ep_max > 0)
                           ? (ep_max * 2 < MAX_ISO_PACKET_SZ ? ep_max * 2 : MAX_ISO_PACKET_SZ)
                           : MAX_ISO_PACKET_SZ;

    actual_samples_per_uframe_.store((double)sr / 8000.0, std::memory_order_relaxed);
    sample_accumulator_ = 0.0;

    LOGI("setup_transfers: %d ISO transfers, sr=%d, frame=%dB, nominal_pkt=%dB, max_pkt=%dB",
         NUM_USB_TRANSFERS, sr, dev_frame, nominal_b, max_pkt);

    transfers_.resize(NUM_USB_TRANSFERS, nullptr);
    buffers_.resize(NUM_USB_TRANSFERS);

    for (int i = 0; i < NUM_USB_TRANSFERS; i++) {
        buffers_[i].assign((size_t)max_pkt, 0);

        transfers_[i] = libusb_alloc_transfer(1);
        if (!transfers_[i]) {
            LOGE("libusb_alloc_transfer failed at index %d", i);
            return false;
        }

        libusb_fill_iso_transfer(
                transfers_[i], handle_,
                current_format_.endpoint.address,
                buffers_[i].data(), max_pkt,
                1,
                transfer_callback, this,
                5000);

        transfers_[i]->iso_packet_desc[0].length = (unsigned)nominal_b;
    }

    LOGI("setup_transfers: OK (%d × %dB)", NUM_USB_TRANSFERS, nominal_b);
    return true;
}

// ─── setup_feedback ──────────────────────────────────────────────────────────

bool UsbAudioEnhancedDriver::setup_feedback() {
    free_feedback();

    if (!current_format_.has_feedback) {
        LOGI("setup_feedback: no feedback endpoint");
        return true;
    }

    feedback_buffer_.assign(4, 0);
    feedback_transfer_ = libusb_alloc_transfer(1);
    if (!feedback_transfer_) return false;

    libusb_fill_iso_transfer(
            feedback_transfer_, handle_,
            current_format_.feedback_endpoint.address,
            feedback_buffer_.data(), 4,
            1, feedback_callback, this, 1000);

    libusb_set_iso_packet_lengths(feedback_transfer_, 4);

    LOGI("setup_feedback: EP=0x%02X", (int)current_format_.feedback_endpoint.address);
    return true;
}

// ─── start ───────────────────────────────────────────────────────────────────
void UsbAudioEnhancedDriver::start() {
    if (running_.load()) return;

    running_            = true;
    stop_requested_     = false;
    underrun_count_     = 0;
    sample_accumulator_ = 0.0;
    muted_.store(false, std::memory_order_relaxed);

    {
        int fade_samples = current_format_.sample_rate / 40;
        if (fade_samples < 1024) fade_samples = 1024;
        fade_in_remaining_.store(fade_samples, std::memory_order_relaxed);
        fade_in_total_.store(fade_samples, std::memory_order_relaxed);
    }

    // FIX (click on track switch / sample-rate change): previously AudioOutput::open()
    // pushed 100ms of literal silence into ring_buf_ before calling start(). fade_in_remaining_
    // is decremented in fill_transfer_buffer() on ANY frames read from the ring buffer,
    // silence or not — so the ~25ms fade-in envelope was entirely consumed while draining
    // that pushed silence, and the real decoded audio (arriving up to 100ms later) started
    // at full amplitude with no ramp: an audible click. arm_prebuffer() makes
    // fill_transfer_buffer() return synthesized silence via memset() while waiting for real
    // data to cross the threshold — that path returns BEFORE the fade-in logic runs, so the
    // envelope stays intact until actual audio is what's being read. Same mechanism
    // flush_ring_buffer() already uses for seeks; this just applies it to a fresh start too.
    arm_prebuffer(20);

    LOGI("start: submitting ISO pipeline...");

    libusb_context* ctx_local = ctx_;
    event_thread_ = std::thread([this, ctx_local]() {
        struct sched_param sp{};
        sp.sched_priority = 70;
        if (pthread_setschedparam(pthread_self(), SCHED_FIFO, &sp) == 0) {
            LOGI("event_thread: SCHED_FIFO prio=70");
        } else {
            LOGW("event_thread: SCHED_FIFO unavailable, falling back to nice=-19");
            if (setpriority(PRIO_PROCESS, 0, -19) == 0)
                LOGI("event_thread: nice=-19");
            else
                LOGW("event_thread: setpriority failed");
        }

        {
            cpu_set_t cpuset;
            CPU_ZERO(&cpuset);
            int num_cores = sysconf(_SC_NPROCESSORS_ONLN);
            if (num_cores <= 0) num_cores = 8;
            int start_core = std::max(0, num_cores - 4);
            for (int c = start_core; c < num_cores; ++c) CPU_SET(c, &cpuset);
            if (sched_setaffinity(0, sizeof(cpuset), &cpuset) == 0) {
                LOGI("event_thread: pinned to big cores %d-%d (total %d)",
                     start_core, num_cores - 1, num_cores);
            } else {
                LOGW("event_thread: CPU affinity unavailable");
            }
        }

        struct timeval tv = {0, 500};
        while (!stop_requested_.load(std::memory_order_relaxed)) {
            libusb_handle_events_timeout(ctx_local, &tv);
        }
    });

    if (feedback_transfer_) {
        int r = libusb_submit_transfer(feedback_transfer_);
        if (r < 0) LOGW("  feedback submit: %s", libusb_error_name(r));
        else        LOGI("  feedback transfer submitted");
    }

    int submitted = 0;
    for (size_t i = 0; i < transfers_.size(); i++) {

        // FIX: проверяем и transfers_[i] И dev_handle внутри него.
        //
        // transfers_[i]==NULL:        alloc_transfer вернул NULL (OOM)
        // dev_handle==NULL:           fill_iso_transfer был вызван с handle_=NULL
        //
        // Второй случай — реальная причина SIGSEGV at 0x8:
        //   libusb_submit_transfer(t) делает:
        //     ctx = HANDLE_CTX(t->dev_handle)  →  t->dev_handle->dev->ctx
        //   если dev_handle=NULL: разыменование NULL+8 → SIGSEGV.
        //
        // handle_ guard в setup_transfers() предотвращает это заранее.
        // Этот guard — финальная защита.
        if (!transfers_[i] || !transfers_[i]->dev_handle) {
            LOGE("start: transfers_[%zu] invalid (ptr=%p dev_handle=%p) — aborting",
                 i,
                 static_cast<void*>(transfers_[i]),
                 transfers_[i] ? static_cast<void*>(transfers_[i]->dev_handle) : nullptr);
            running_        = false;
            stop_requested_ = true;
            if (event_thread_.joinable()) {
                event_thread_.join();
            }
            return;
        }

        int r = libusb_submit_transfer(transfers_[i]);
        if (r < 0) {
            LOGE("  transfer[%zu] submit failed: %s", i, libusb_error_name(r));
            running_ = false;
            return;
        }
        submitted++;
    }
    LOGI("  %d audio transfers submitted", submitted);
}

// ─── mute / unmute ───────────────────────────────────────────────────────────
// See the extended comment on the declarations in UsbAudioDriver.h for why
// these exist: pause and track-switch now go through here instead of
// stop()/start(), so the ISO transfer queue is never cancelled or resubmitted
// for those cases — only the real teardown path (device disconnect, app exit,
// genuine format change) still calls stop().

void UsbAudioEnhancedDriver::mute() {
    if (!running_.load(std::memory_order_relaxed)) {
        LOGW("mute: not running, nothing to mute");
        return;
    }
    if (muted_.load(std::memory_order_relaxed)) {
        return; // already muted, no-op
    }

    int fade_samples = current_format_.sample_rate / 40;
    if (fade_samples < 1024) fade_samples = 1024;
    fade_out_remaining_.store(fade_samples, std::memory_order_relaxed);
    fade_out_total_.store(fade_samples, std::memory_order_relaxed);

    // Mark muted BEFORE the fade completes on purpose: fill_transfer_buffer()
    // checks muted_ first, but only substitutes hard silence once
    // fade_out_remaining_ has actually reached 0 — until then it falls through
    // to the normal read+fade path below, so whatever's currently buffered
    // still fades out smoothly rather than cutting instantly.
    muted_.store(true, std::memory_order_release);

    // Unblock any decode-thread call currently parked in push_audio_blocking()
    // waiting for ring buffer space — there's nothing more to feed until
    // unmute(), so let it return immediately instead of waiting out the buffer.
    seek_interrupt_.store(true, std::memory_order_release);

    LOGI("mute: fading to silence over %d samples, ISO pipeline stays alive", fade_samples);
}

void UsbAudioEnhancedDriver::unmute() {
    if (!running_.load(std::memory_order_relaxed)) {
        LOGW("unmute: not running — caller should start() instead");
        return;
    }

    // Drop whatever's left in the ring buffer from before the mute (already
    // faded to silence, no longer relevant) so the new track's real audio
    // isn't preceded by stale leftover bytes.
    if (ring_buf_) {
        ring_buf_->reset();
    }

    // FIX (click/glitch on quick track-switch): cancel any fade-out still in
    // progress from a preceding mute(). jobToJoin?.join() on the Kotlin side
    // only guarantees the decode coroutine stopped — it says nothing about
    // whether mute()'s ~25ms fade-out has actually finished playing out on
    // this (still-running) event thread. If unmute() runs before that
    // finishes, fade_out_remaining_/fade_out_total_ are left nonzero, and the
    // fade-out block below (which checks them independently of muted_) can
    // still apply a decaying envelope to the NEW track's freshly-arrived
    // audio, stacked on top of the fade-in this function is about to arm.
    // Explicitly zeroing both here makes unmute() unconditionally win.
    fade_out_remaining_.store(0, std::memory_order_relaxed);
    fade_out_total_.store(0, std::memory_order_relaxed);

    seek_interrupt_.store(false, std::memory_order_release);
    muted_.store(false, std::memory_order_release);

    int fade_samples = current_format_.sample_rate / 40;
    if (fade_samples < 1024) fade_samples = 1024;
    fade_in_remaining_.store(fade_samples, std::memory_order_relaxed);
    fade_in_total_.store(fade_samples, std::memory_order_relaxed);

    // Same prebuffer gate a fresh start() uses: hold synthesized silence until
    // real decoded audio has actually queued up, so the fade-in applies to the
    // real attack of the new track instead of being consumed on nothing.
    arm_prebuffer(20);

    LOGI("unmute: ready for new audio, ISO pipeline was never interrupted");
}

// ═══════════════════════════════════════════════════════════════════════════
// PATCH v2: UsbAudioDriver.cpp — заменить функции stop(), setup_transfers(), start()
//
// КОРНЕВАЯ ПРИЧИНА КРАША (SIGSEGV fault addr 0x8, transfers_[i]->dev_handle == NULL):
//
//   В предыдущем патче sleep_ms(50) → sleep_ms(10) в stop(). Это нарушает
//   требование libusb: libusb_free_transfer() нельзя вызывать пока callback
//   transfer'а ещё не пришёл. С 10ms часть из 256 transfers не получала
//   LIBUSB_TRANSFER_CANCELLED callback до вызова free_transfers() в
//   следующем setup_transfers(). Это портило внутренний пул libusb, и
//   следующий libusb_alloc_transfer() возвращал struct с dev_handle=NULL.
//   libusb_submit_transfer(t) → разыменование NULL->dev (offset 8) → 0x8.
//
// ИСПРАВЛЕНИЯ:
//   stop():            sleep_ms(50) возвращён, drain loop 5→10 итераций.
//   setup_transfers(): guard handle_!=NULL перед libusb_fill_iso_transfer.
//   start():           null guard расширен на dev_handle (реальная причина crash).
// ═══════════════════════════════════════════════════════════════════════════


// ─── stop ────────────────────────────────────────────────────────────────────
void UsbAudioEnhancedDriver::stop() {
    bool expected = false;
    if (!stopping_.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        LOGD("stop: already stopping, skipping");
        return;
    }

    if (!running_.load(std::memory_order_acquire)) {
        stopping_.store(false, std::memory_order_release);
        return;
    }

    LOGI("stop: starting fade-out + cancelling transfers...");

    // ── ПОРЯДОК КРИТИЧЕН ─────────────────────────────────────────────────────
    // БЫЛО (щелчок при паузе/переключении треков):
    //   fade_out_remaining_ = 25ms → stop_requested_=true → cancel
    //   transfer_callback видит stop_requested_=true → return сразу
    //   fill_transfer_buffer НИКОГДА не вызывается → fade не воспроизводится
    //   Результат: аудио обрывается резко.
    //
    // СТАЛО:
    //   running_=false + seek_interrupt_=true → decode thread останавливается
    //   fade_out_remaining_ = 25ms
    //   sleep_ms(35) → event thread ПРОДОЛЖАЕТ работу, callbacks вызываются,
    //     fill_transfer_buffer читает ring_buf + применяет fade → FADE ИГРАЕТ
    //   stop_requested_=true → event thread выходит
    //   cancel + sleep_ms(50) → drain cancelled callbacks
    // ─────────────────────────────────────────────────────────────────────────

    // Шаг 1: останавливаем подачу данных, разблокируем push_audio_blocking
    running_.store(false, std::memory_order_release);
    seek_interrupt_.store(true, std::memory_order_release);
    muted_.store(true, std::memory_order_release);

    // Шаг 2: запускаем fade-out пока event thread ещё жив
    {
        int fade_samples = current_format_.sample_rate / 40;  // 25ms
        if (fade_samples < 1024) fade_samples = 1024;
        fade_out_remaining_.store(fade_samples, std::memory_order_relaxed);
        fade_out_total_.store(fade_samples, std::memory_order_relaxed);
    }

    // Шаг 3: ждём пока fade отыграет (fade duration + запас).
    // Event thread продолжает: callbacks → fill_transfer_buffer читает ring_buf,
    // применяет cosine fade. Когда ring_buf пуст — fade нулей = тишина.
    //
    // FIX: sleep duration теперь считается от реальной длительности fade_samples,
    // а не хардкод 35ms. При низких sample rate (< ~29kHz) fade_samples упирается
    // в floor 1024 и его длительность в ms превышает 35ms — раньше это обрезало
    // fade на середине (щелчок). При обычных 44.1/48kHz+ это ~25ms + запас 10ms,
    // как и было.
    if (event_thread_.joinable()) {
        int fade_samples_for_sleep = current_format_.sample_rate / 40;
        if (fade_samples_for_sleep < 1024) fade_samples_for_sleep = 1024;
        int fade_ms = (current_format_.sample_rate > 0)
                      ? (fade_samples_for_sleep * 1000) / current_format_.sample_rate
                      : 25;
        sleep_ms(fade_ms + 10);
    }

    // Шаг 4: теперь останавливаем event thread
    stop_requested_.store(true, std::memory_order_release);

    // Шаг 5: отменяем ISO-трансферы
    for (auto* t : transfers_) {
        if (t) libusb_cancel_transfer(t);
    }
    if (feedback_transfer_) libusb_cancel_transfer(feedback_transfer_);

    // FIX: восстановлен sleep_ms(50).
    //
    // libusb требует: libusb_free_transfer() вызывать ТОЛЬКО после того как
    // callback transfer'а был вызван. Если transfer submitted но callback ещё
    // не пришёл — free_transfer() UB, портит внутренний пул libusb.
    //
    // С sleep_ms(10): event_thread делает 20 итераций (10ms / 500µs).
    // При 256 transfers это недостаточно — часть CANCELLED callbacks не успевала
    // прийти → free_transfers() в setup_transfers() при следующем nativeInit
    // портил пул → alloc_transfer() возвращал struct с dev_handle=NULL →
    // submit_transfer() → SIGSEGV at 0x8.
    //
    // С sleep_ms(50): 100 итераций — все 256 cancelled callbacks успевают прийти.
    sleep_ms(50);

    if (event_thread_.joinable()) {
        event_thread_.join();
    }

    // Дрейн оставшихся events из libusb после join
    if (ctx_) {
        struct timeval tv = {0, 10000};
        for (int i = 0; i < 10; i++) {
            if (libusb_handle_events_timeout(ctx_, &tv) != 0) break;
        }
    }

    // Сбрасываем флаги — при следующем start() не должны мешать
    seek_interrupt_.store(false, std::memory_order_relaxed);
    flush_pending_.store(false, std::memory_order_relaxed);
    muted_.store(false, std::memory_order_relaxed);

    uint32_t uc = underrun_count_.load();
    if (uc > 0) LOGW("stop: %u underrun(s) occurred", uc);
    else        LOGI("stop: clean playback (0 underruns)");

    fade_in_remaining_.store(0, std::memory_order_relaxed);
    fade_in_total_.store(0, std::memory_order_relaxed);
    fade_out_remaining_.store(0, std::memory_order_relaxed);
    fade_out_total_.store(0, std::memory_order_relaxed);

    stopping_.store(false, std::memory_order_release);
}

// ─── push_audio ──────────────────────────────────────────────────────────────

size_t UsbAudioEnhancedDriver::push_audio(const uint8_t* data, size_t size) {
    if (!data || size == 0) return 0;
    return ring_buf_->write(data, size);
}

// ─── push_audio_blocking ─────────────────────────────────────────────────────
//
// БЫЛО: проверял только stop_requested_ и running_.
//       При seek decode-поток мог ждать здесь до ~500ms пока
//       ring_buf не дренировался DAC'ом до нужного свободного места.
//
// СТАЛО: дополнительно проверяет seek_interrupt_.
//        Когда flush_ring_buffer() взводит seek_interrupt_, эта функция
//        немедленно возвращает управление — decode-поток выходит за ≤0.5ms.
//        Частично записанные данные неважны: ring_buf всё равно сбросится
//        через flush_pending_ в следующем колбэке event_thread'а.
//        Возвращаем (ssize_t)size (успех) а не -1 (ошибка), чтобы
//        nativeDecodeAndPlay перешёл к следующей итерации и увидел g_seek_requested.
//
ssize_t UsbAudioEnhancedDriver::push_audio_blocking(const uint8_t* data, size_t size) {
    if (!data || size == 0) return 0;

    size_t written = 0;

    while (written < size) {
        // Стоп: драйвер остановлен
        if (stop_requested_.load(std::memory_order_relaxed) ||
            !running_.load(std::memory_order_relaxed)) {
            return -1;
        }

        // ИСПРАВЛЕНИЕ: seek/flush запрошен — немедленно выходим.
        // ring_buf будет сброшен в fill_transfer_buffer через flush_pending_.
        // Возвращаем size (не -1) — это не ошибка, просто прерывание по seek.
        // nativeDecodeAndPlay увидит это как успех и перейдёт к следующей
        // итерации, где прочтёт g_seek_requested.
        if (seek_interrupt_.load(std::memory_order_acquire)) {
            return (ssize_t)size;
        }

        size_t pushed = ring_buf_->write(data + written, size - written);
        written += pushed;

        if (written < size) {
            // Ring buffer временно заполнен. Ждём половину USB микрофрейма (500µs).
            // За это время проверяем флаги на следующей итерации.
            struct timespec ts = { 0, 500000L };
            nanosleep(&ts, nullptr);
        }
    }

    return (ssize_t)written;
}

// ─── fill_transfer_buffer ────────────────────────────────────────────────────
// (без изменений относительно предыдущего патча)
void UsbAudioEnhancedDriver::fill_transfer_buffer(uint8_t* buf, size_t len) {
    if (len == 0) return;

    const int frame = current_format_.bytes_per_sample * 2;
    if (frame > 0) len = (len / (size_t)frame) * (size_t)frame;
    if (len == 0) return;

    // FIX: flush при seek/смене позиции — читаем последний буфер из ring_buf
    // и применяем быстрый cosine fade-out (1 колбэк ≈ 3ms при 44100Hz)
    // вместо немедленной тишины.
    //
    // БЕЗ этого: аудио(N-1) → тишина(flush) → тишина(prebuffer) → fade-in
    //   На границе аудио(N-1)→тишина происходит клик (скачок амплитуды).
    //
    // С этим: аудио(N-1) → fade-out(flush callback) → тишина(prebuffer) → fade-in
    //   Плавный переход, клик исчезает.
    if (flush_pending_.load(std::memory_order_acquire)) {
        flush_pending_.store(false,  std::memory_order_release);
        seek_interrupt_.store(false, std::memory_order_release);

        // Читаем доступные данные из ring_buf (старое аудио или тишина)
        size_t got = ring_buf_->read(buf, len);
        if (got < len) std::memset(buf + got, 0, len - got);

        // Применяем cosine fade-out от текущей амплитуды к нулю
        const int bps = current_format_.bytes_per_sample;
        if (bps > 0 && got > 0) {
            const int frames = (int)(got / (size_t)(bps * 2));
            if (frames > 0) {
                for (int i = 0; i < frames; ++i) {
                    // cosine: 1 → 0 за один буфер
                    float scale = 0.5f * (1.0f + cosf((float)M_PI * (float)i / (float)frames));

                    if (bps == 2) {
                        int16_t* p = reinterpret_cast<int16_t*>(buf) + i * 2;
                        p[0] = (int16_t)((float)p[0] * scale);
                        p[1] = (int16_t)((float)p[1] * scale);
                    } else if (bps == 3) {
                        uint8_t* p = buf + i * 6;
                        for (int ch = 0; ch < 2; ++ch) {
                            int32_t v = (int32_t)p[0] | ((int32_t)p[1] << 8) | ((int32_t)p[2] << 16);
                            if (v & 0x00800000) v |= (int32_t)0xFF000000;
                            v = (int32_t)((float)v * scale);
                            p[0] = (uint8_t)(v & 0xFF);
                            p[1] = (uint8_t)((v >> 8) & 0xFF);
                            p[2] = (uint8_t)((v >> 16) & 0xFF);
                            p += 3;
                        }
                    } else if (bps == 4) {
                        int32_t* p = reinterpret_cast<int32_t*>(buf) + i * 2;
                        p[0] = (int32_t)((float)p[0] * scale);
                        p[1] = (int32_t)((float)p[1] * scale);
                    }
                }
            }
        }

        ring_buf_->reset();  // сбрасываем оставшееся старое аудио
        return;
    }

    // FIX (crackle on stop/pause/track-switch): a fade-out (from stop() or mute())
    // takes ~25ms to actually complete (fade_out_remaining_ counting down), but
    // fade_out_total_ / muted_ stay set for as long as we want silence held —
    // for stop() that's just the brief remainder of its sleep before the hard
    // cutoff; for mute() it can be an arbitrary pause duration. Once the fade
    // has finished, hold pure silence without reading ring_buf_ at all — don't
    // drain it, don't count underruns, just wait for unmute() (or the cancel in
    // stop()'s case).
    if (muted_.load(std::memory_order_relaxed)) {
        int fo_left = fade_out_remaining_.load(std::memory_order_relaxed);
        if (fo_left == 0) {
            std::memset(buf, 0, len);
            return;
        }
        // else: fall through to the normal read+fade-out path below, which
        // will consume fade_out_remaining_ down to 0 over the next few
        // callbacks, fading whatever was still in ring_buf_ down to silence.
    }

    // FIX #1: prebuffer — тишина пока буфер не накоплен
    size_t prebuf = prebuffer_threshold_bytes_.load(std::memory_order_relaxed);
    if (prebuf > 0) {
        if (ring_buf_->size() < prebuf) {
            std::memset(buf, 0, len);
            return;
        }
        prebuffer_threshold_bytes_.store(0, std::memory_order_relaxed);
    }

    size_t got = ring_buf_->read(buf, len);
    if (got < len) {
        underrun_count_.fetch_add(1, std::memory_order_relaxed);
    }

    const int bps = current_format_.bytes_per_sample;
    const int frames_this_buf = (got > 0) ? (int)(got / (size_t)(bps * 2)) : 0;

    // ── Fade-out ──────────────────────────────────────────────────────────────
    int fade_out_left  = fade_out_remaining_.load(std::memory_order_relaxed);
    int fade_out_total = fade_out_total_.load(std::memory_order_relaxed);
    if (fade_out_left > 0 && frames_this_buf > 0 && fade_out_total > 0) {
        int apply    = std::min(fade_out_left, frames_this_buf);
        int pos_base = fade_out_total - fade_out_left;

        for (int i = 0; i < apply; ++i) {
            float t = (float)(pos_base + i) / (float)fade_out_total;
            if (t > 1.0f) t = 1.0f;
            float scale = 0.5f * (1.0f + cosf((float)M_PI * t));

            if (bps == 2) {
                int16_t* p = reinterpret_cast<int16_t*>(buf) + i * 2;
                p[0] = (int16_t)((float)p[0] * scale);
                p[1] = (int16_t)((float)p[1] * scale);
            } else if (bps == 3) {
                uint8_t* p = buf + i * 6;
                for (int ch = 0; ch < 2; ++ch) {
                    int32_t v = (int32_t)p[0] | ((int32_t)p[1] << 8) | ((int32_t)p[2] << 16);
                    if (v & 0x00800000) v |= (int32_t)0xFF000000;
                    v = (int32_t)((float)v * scale);
                    p[0] = (uint8_t)(v & 0xFF);
                    p[1] = (uint8_t)((v >> 8) & 0xFF);
                    p[2] = (uint8_t)((v >> 16) & 0xFF);
                    p += 3;
                }
            } else if (bps == 4) {
                int32_t* p = reinterpret_cast<int32_t*>(buf) + i * 2;
                p[0] = (int32_t)((float)p[0] * scale);
                p[1] = (int32_t)((float)p[1] * scale);
            }
        }

        fade_out_remaining_.fetch_sub(apply, std::memory_order_relaxed);
        if (fade_out_remaining_.load(std::memory_order_relaxed) <= 0)
            fade_out_remaining_.store(0, std::memory_order_relaxed);
    }

    // ── Fade-in ───────────────────────────────────────────────────────────────
    int fade_in_left  = fade_in_remaining_.load(std::memory_order_relaxed);
    int fade_in_total = fade_in_total_.load(std::memory_order_relaxed);
    if (fade_in_left > 0 && frames_this_buf > 0 && fade_out_left == 0 && fade_in_total > 0) {
        int apply    = std::min(fade_in_left, frames_this_buf);
        int pos_base = fade_in_total - fade_in_left;

        for (int i = 0; i < apply; ++i) {
            float t = (float)(pos_base + i) / (float)fade_in_total;
            if (t > 1.0f) t = 1.0f;
            float scale = 0.5f * (1.0f - cosf((float)M_PI * t));

            if (bps == 2) {
                int16_t* p = reinterpret_cast<int16_t*>(buf) + i * 2;
                p[0] = (int16_t)((float)p[0] * scale);
                p[1] = (int16_t)((float)p[1] * scale);
            } else if (bps == 3) {
                uint8_t* p = buf + i * 6;
                for (int ch = 0; ch < 2; ++ch) {
                    int32_t v = (int32_t)p[0] | ((int32_t)p[1] << 8) | ((int32_t)p[2] << 16);
                    if (v & 0x00800000) v |= (int32_t)0xFF000000;
                    v = (int32_t)((float)v * scale);
                    p[0] = (uint8_t)(v & 0xFF);
                    p[1] = (uint8_t)((v >> 8) & 0xFF);
                    p[2] = (uint8_t)((v >> 16) & 0xFF);
                    p += 3;
                }
            } else if (bps == 4) {
                int32_t* p = reinterpret_cast<int32_t*>(buf) + i * 2;
                p[0] = (int32_t)((float)p[0] * scale);
                p[1] = (int32_t)((float)p[1] * scale);
            }
        }

        fade_in_remaining_.fetch_sub(apply, std::memory_order_relaxed);
    }
}

// ─── transfer_callback ───────────────────────────────────────────────────────
// Runs in the event thread every 125 µs per transfer.

void UsbAudioEnhancedDriver::transfer_callback(libusb_transfer* transfer) {
    auto* drv = static_cast<UsbAudioEnhancedDriver*>(transfer->user_data);
    if (!drv || drv->stop_requested_.load(std::memory_order_relaxed)) return;

    const int frame = drv->current_format_.bytes_per_sample * 2;  // stereo bytes

    // ── Adaptive packet sizing ────────────────────────────────────────────────
    // sample_accumulator tracks the fractional sample count so the average
    // throughput exactly equals sample_rate (e.g. 44100/8000 = 5.5125).
    double s_per_u = drv->actual_samples_per_uframe_.load(std::memory_order_relaxed);
    drv->sample_accumulator_ += s_per_u;
    int num_s = (int)drv->sample_accumulator_;
    drv->sample_accumulator_ -= (double)num_s;

    int raw  = num_s * frame;
    int max  = (int)transfer->length;
    int pkt  = (raw < max) ? raw : max;
    if (pkt < frame) pkt = frame;
    pkt = (pkt / frame) * frame;
    if (pkt == 0) pkt = frame;

    drv->fill_transfer_buffer(transfer->buffer, (size_t)pkt);
    transfer->iso_packet_desc[0].length = (unsigned)pkt;

    libusb_submit_transfer(transfer);
}

// ─── feedback_callback ───────────────────────────────────────────────────────
// Parses the device's isochronous feedback and adjusts actual_samples_per_uframe.

void UsbAudioEnhancedDriver::feedback_callback(libusb_transfer* transfer) {
    auto* drv = static_cast<UsbAudioEnhancedDriver*>(transfer->user_data);
    if (!drv || drv->stop_requested_.load(std::memory_order_relaxed)) return;

    if (transfer->status == LIBUSB_TRANSFER_COMPLETED &&
        transfer->iso_packet_desc[0].actual_length >= 3)
    {
        int      fb_len = (int)transfer->iso_packet_desc[0].actual_length;
        uint32_t raw    = 0;
        for (int i = 0; i < fb_len && i < 4; i++)
            raw |= ((uint32_t)transfer->buffer[i] << (i * 8));

        double s_per_u;
        if (fb_len == 3)
            s_per_u = (double)raw / 16384.0;   // UAC1: Q10.14
        else
            s_per_u = (double)raw / 65536.0;   // UAC2: Q16.16

        // Sanity-check: ±10% of nominal
        double expected = (double)drv->current_format_.sample_rate / 8000.0;
        if (s_per_u >= expected * 0.9 && s_per_u <= expected * 1.1)
            drv->actual_samples_per_uframe_.store(s_per_u, std::memory_order_relaxed);
    }

    if (!drv->stop_requested_.load())
        libusb_submit_transfer(transfer);
}

// ─── Volume control ───────────────────────────────────────────────────────────

bool UsbAudioEnhancedDriver::set_volume(int pct) {
    if (!handle_) return false;
    if (pct < 0)   pct = 0;
    if (pct > 100) pct = 100;

    uint16_t vol = (uint16_t)((pct * 65535) / 100);
    uint8_t  data[2] = {(uint8_t)(vol & 0xFF), (uint8_t)(vol >> 8)};

    // Feature Unit: VOLUME_CONTROL (0x02) for master channel (0x01)
    uint16_t wValue = (uint16_t)(0x0200 | 0x01);
    uint16_t wIndex = (uint16_t)((feature_unit_id_ << 8) | (uint8_t)audio_interface_);

    int r = libusb_control_transfer(handle_,
                                    0x21, UAC1_SET_CUR, wValue, wIndex, data, 2, 1000);
    if (r == 2) { LOGI("Volume=%d%%", pct); return true; }

    // UAC2 fallback
    r = libusb_control_transfer(handle_,
                                0x21, UAC2_CS_CUR, wValue, wIndex, data, 2, 1000);
    if (r == 2) { LOGI("Volume=%d%% (UAC2)", pct); return true; }

    LOGE("set_volume failed: %s", libusb_error_name(r));
    return false;
}

int UsbAudioEnhancedDriver::get_volume() {
    if (!handle_) return 50;

    uint16_t wValue = (uint16_t)(0x0200 | 0x01);
    uint16_t wIndex = (uint16_t)((feature_unit_id_ << 8) | (uint8_t)audio_interface_);
    uint8_t  data[2] = {0, 0};

    int r = libusb_control_transfer(handle_,
                                    0xA1, UAC1_GET_CUR, wValue, wIndex, data, 2, 1000);
    if (r == 2) {
        uint16_t vol = (uint16_t)(data[0] | (data[1] << 8));
        return (int)((vol * 100) / 65535);
    }
    return 50;
}

bool UsbAudioEnhancedDriver::set_hw_mute(bool mute) {
    if (!handle_ || feature_unit_id_ == 0) return false;

    uint8_t data = mute ? 1 : 0;
    // Feature Unit: MUTE_CONTROL (0x01) for master channel (0x01) — separate
    // control selector from VOLUME_CONTROL (0x02) used in set_volume() above.
    // MUTE_CONTROL's data payload is a single boolean byte, not a 2-byte value.
    uint16_t wValue = (uint16_t)(0x0100 | 0x01);
    uint16_t wIndex = (uint16_t)((feature_unit_id_ << 8) | (uint8_t)audio_interface_);

    int r = libusb_control_transfer(handle_,
                                    0x21, UAC1_SET_CUR, wValue, wIndex, &data, 1, 1000);
    if (r == 1) {
        LOGI("set_hw_mute: %s", mute ? "ON" : "OFF");
        return true;
    }

    // UAC2 fallback
    r = libusb_control_transfer(handle_,
                                0x21, UAC2_CS_CUR, wValue, wIndex, &data, 1, 1000);
    if (r == 1) {
        LOGI("set_hw_mute: %s (UAC2)", mute ? "ON" : "OFF");
        return true;
    }

    // Not fatal — some Feature Units don't implement MUTE_CONTROL at all.
    // Caller should proceed with the format change regardless.
    LOGW("set_hw_mute(%s) failed: %s — device may not support MUTE_CONTROL",
         mute ? "true" : "false", libusb_error_name(r));
    return false;
}