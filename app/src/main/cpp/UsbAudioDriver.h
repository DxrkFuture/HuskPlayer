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

#include "libusb.h"

// ─────────────────────────────────────────────────────────────────────────────
// USB Audio Class constants
// ─────────────────────────────────────────────────────────────────────────────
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

// Transfer pipeline depth.
// 256 transfers × 125 µs = 32 ms — enough depth for Android's preemption latency.
#define NUM_USB_TRANSFERS  256
#define MAX_ISO_PACKET_SZ  2048

// Default ring buffer duration (milliseconds).
// ── WHY 500 ms ───────────────────────────────────────────────────────────────
// 200 ms caused random glitches at screen-off: Android cpufreq governor drops
// CPU frequency in powersave mode even with PARTIAL_WAKE_LOCK, occasionally
// delaying the event_thread beyond the underrun threshold.
// 500 ms gives 2.5× more headroom for scheduler jitter without perceptible
// seek/volume latency (500 ms is within acceptable range for a music player).
// Overridable at runtime via setBufferMs() (Settings screen, min 50 ms).
#define DEFAULT_RING_BUFFER_MS  1000

// ─────────────────────────────────────────────────────────────────────────────
// Enums / structs
// ─────────────────────────────────────────────────────────────────────────────

enum class UsbAudioFormatType {
    PCM_S16_LE,
    PCM_S24_3LE,
    PCM_S24_LE,
    PCM_S32_LE,
    DSD_DoP24,
    UNKNOWN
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

struct UsbClockSource {
    uint8_t id         = 0;
    uint8_t attributes = 0;
    uint8_t controls   = 0;
};

struct UsbFeatureUnit {
    uint8_t id        = 0;
    uint8_t source_id = 0;
};

// ─────────────────────────────────────────────────────────────────────────────
// AudioRingBuffer  —  lock-free Single-Producer / Single-Consumer ring buffer
// ─────────────────────────────────────────────────────────────────────────────
class AudioRingBuffer {
public:
    explicit AudioRingBuffer(size_t capacity_bytes)
            : cap_(capacity_bytes + 1)
            , buf_(cap_, 0)
            , rd_(0)
            , wr_(0)
    {}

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
        size_t w     = wr_.load(std::memory_order_relaxed);
        size_t first = cap_ - w;
        if (len < first) first = len;
        size_t second = len - first;
        std::memcpy(buf_.data() + w, src, first);
        if (second) std::memcpy(buf_.data(), src + first, second);
        wr_.store((w + len) % cap_, std::memory_order_release);
        return len;
    }

    size_t write_silence(size_t len) {
        size_t avail = free_space();
        if (avail == 0) return 0;
        if (len > avail) len = avail;
        size_t w     = wr_.load(std::memory_order_relaxed);
        size_t first = cap_ - w;
        if (len < first) first = len;
        size_t second = len - first;
        std::memset(buf_.data() + w, 0, first);
        if (second) std::memset(buf_.data(), 0, second);
        wr_.store((w + len) % cap_, std::memory_order_release);
        return len;
    }

    size_t read(uint8_t* dst, size_t len) {
        size_t avail = size();
        if (avail == 0) { std::memset(dst, 0, len); return 0; }
        size_t to_read = (len < avail) ? len : avail;
        size_t r       = rd_.load(std::memory_order_relaxed);
        size_t first   = cap_ - r;
        if (to_read < first) first = to_read;
        size_t second  = to_read - first;
        std::memcpy(dst, buf_.data() + r, first);
        if (second) std::memcpy(dst + first, buf_.data(), second);
        if (to_read < len) std::memset(dst + to_read, 0, len - to_read);
        rd_.store((r + to_read) % cap_, std::memory_order_release);
        return to_read;
    }

    // Reset — вызывать только когда нет активных reader/writer
    // (например, из decode-потока под seek-флагом).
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

    const std::vector<UsbAudioFormat>& get_formats(uint8_t interface_num) const {
        static const std::vector<UsbAudioFormat> empty;
        auto it = formats_by_interface_.find(interface_num);
        return (it != formats_by_interface_.end()) ? it->second : empty;
    }

    const std::vector<UsbClockSource>& get_clock_sources() const { return clock_sources_; }
    const std::vector<UsbFeatureUnit>& get_feature_units()  const { return feature_units_;  }

private:
    libusb_device*        device_;
    libusb_device_handle* handle_;
    int                   uac_version_ = 0;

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

    // ── Device lifecycle ──────────────────────────────────────────────────────
    bool open(libusb_context* ctx,
              uint16_t vid, uint16_t pid,
              int fd, bool use_android_fd);
    void close();

    // ── Buffer duration control ───────────────────────────────────────────────
    // Call before setup_transfers(). Value comes from the Settings screen.
    // Clamps to [50, 2000] ms. Default: DEFAULT_RING_BUFFER_MS (200 ms).
    void setBufferMs(int ms) {
        buffer_ms_ = (ms < 50) ? 50 : (ms > 2000) ? 2000 : ms;
    }
    int getBufferMs() const { return buffer_ms_; }

    // ── Format selection ──────────────────────────────────────────────────────
    const std::vector<UsbAudioFormat>& get_available_formats() const {
        return available_formats_;
    }

    const UsbAudioFormat* find_best_format(int sample_rate,
                                           int bit_depth,
                                           bool want_dsd) const;

    bool set_audio_format(const UsbAudioFormat& fmt);

    // ── Transfer pipeline ─────────────────────────────────────────────────────
    bool setup_transfers();
    bool setup_feedback();
    void start();
    void stop();
    bool is_running() const { return running_.load(); }

    // ── Audio data input ──────────────────────────────────────────────────────
    size_t  push_audio(const uint8_t* data, size_t size);
    ssize_t push_audio_blocking(const uint8_t* data, size_t size);

    // ── Seek support ──────────────────────────────────────────────────────────
    // Called from the decoder thread (same thread as push_audio_blocking).
    // Flushes buffered audio so that seeked audio plays immediately
    // without hearing stale pre-seek content.
    void flush_ring_buffer() {
        if (ring_buf_) ring_buf_->reset();
        arm_prebuffer(20);  // после seek/flush — тишина пока декодер не наполнит буфер
    }

    // ── Volume control ────────────────────────────────────────────────────────
    bool set_volume(int volume_percent);
    int  get_volume();

    // ── Accessors ─────────────────────────────────────────────────────────────
    libusb_device_handle*  get_handle()         const { return handle_; }
    const UsbAudioFormat&  get_current_format() const { return current_format_; }
    uint32_t               underrun_count()     const { return underrun_count_.load(); }

    std::atomic<int> fade_out_total_{0};
// Fade-in counter: set to N samples on start(), decremented in fill_transfer_buffer().
// Eliminates click when decoder starts mid-waveform after resume/seek.
// Stored as raw sample count (not frames) — divided by bps in fill_transfer_buffer.
    std::atomic<int> fade_in_remaining_{0};
// ── Fade-out (при stop/pause) ───────────────────────────────────────────────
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

    std::unique_ptr<UsbAudioDescriptorParser> parser_;
    std::vector<UsbAudioFormat>               available_formats_;

    // ── Ring buffer ───────────────────────────────────────────────────────────
    // Размер вычисляется динамически в setup_transfers() по формуле:
    //   bytes = sample_rate * channels * bytes_per_sample * buffer_ms_ / 1000
    // выровненные до 4 КБ. Это гарантирует что задержка изменения громкости
    // или реакция на seek не превышает buffer_ms_.
    int                              buffer_ms_ = DEFAULT_RING_BUFFER_MS;
    std::unique_ptr<AudioRingBuffer> ring_buf_;

    std::atomic<uint32_t> underrun_count_{0};

    // initial value of fade_in_remaining_, used for scale formula
    // для правильного расчёта scale

    bool set_sample_rate_uac1(int sample_rate);
    bool set_sample_rate_uac2(int sample_rate, uint8_t clock_id);

    void fill_transfer_buffer(uint8_t* buf, size_t len);
    void free_transfers();
    void free_feedback();

    // ── Prebuffer threshold ───────────────────────────────────────────────────
    // fill_transfer_buffer() выдаёт тишину пока ring_buf не содержит хотя бы
    // prebuffer_threshold_bytes_ байт. Снимает глитч при старте/seek/resume:
    // ISO-трансферы уже идут, но ЦАП слышит тишину пока декодер не наполнил буфер.
    // Сбрасывается в 0 автоматически когда порог достигнут.
    std::atomic<size_t> prebuffer_threshold_bytes_{0};

    void arm_prebuffer(int prebuffer_ms = 20) {
        if (prebuffer_ms <= 0 || current_format_.sample_rate <= 0) {
            prebuffer_threshold_bytes_.store(0, std::memory_order_relaxed);
            return;
        }
        size_t threshold = (size_t)current_format_.sample_rate
                           * 2                                    // stereo
                           * (size_t)current_format_.bytes_per_sample
                           * (size_t)prebuffer_ms / 1000;
        prebuffer_threshold_bytes_.store(threshold, std::memory_order_relaxed);
    }

    static void transfer_callback(libusb_transfer* transfer);
    static void feedback_callback(libusb_transfer* transfer);
    std::atomic<bool>   stopping_{false};
};