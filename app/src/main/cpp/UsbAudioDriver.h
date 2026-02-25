#pragma once
// ─────────────────────────────────────────────────────────────────────────────
// UsbAudioDriver.h  —  Enhanced USB Audio Class driver for Android
//
// Ported from usb_audio_enhanced.cpp and adapted for Android / JNI use:
//   • UsbAudioDescriptorParser  – dynamic UAC1/UAC2 descriptor parsing
//   • AudioRingBuffer           – lock-free SPSC ring buffer
//   • UsbAudioEnhancedDriver    – isochronous transfers + feedback endpoint
//
// Data flow (replaces the old bulk-transfer path):
//   AudioDecoder → AudioOutput::write() → ring_buf → ISO callback → USB DAC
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
// 64 transfers × 125 µs = 8 ms — enough depth for Android's preemption latency.
#define NUM_USB_TRANSFERS  64
#define MAX_ISO_PACKET_SZ  2048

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
    uint8_t  sync_type       = 0;   // 0x08 = sync, 0x0C = adaptive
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
//
//  Producer : AudioOutput::write() / push_audio()   (decoder thread)
//  Consumer : transfer_callback()                   (libusb event thread)
//
// The buffer stores audio already in device byte format so the callback only
// needs a plain memcpy — no allocation, no lock, no format conversion.
// ─────────────────────────────────────────────────────────────────────────────
class AudioRingBuffer {
public:
    explicit AudioRingBuffer(size_t capacity_bytes)
            : cap_(capacity_bytes + 1)
            , buf_(cap_, 0)
            , rd_(0)
            , wr_(0)
    {}

    // Non-copyable / non-movable (const member)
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

    // Producer: write up to len bytes; returns bytes actually written.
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

    // Producer: write len bytes of silence (zero-fill).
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

    // Consumer: read len bytes; underrun tail is zero-filled (silence).
    size_t read(uint8_t* dst, size_t len) {
        size_t avail = size();
        if (avail == 0) {
            std::memset(dst, 0, len);
            return 0;
        }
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

    // Reset (call only when no active reader/writer).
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
//
// Walks the raw USB descriptor tree and extracts every Audio Streaming
// alt-setting together with its endpoint and format information.
// Handles both UAC1 and UAC2 devices.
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
//
// Full isochronous USB Audio Class driver replacing the old bulk-transfer path.
//
// Typical usage:
//   1. driver.open(ctx, vid, pid, fd, use_fd)
//   2. fmt = driver.find_best_format(sampleRate, bitDepth, false)
//   3. driver.set_audio_format(*fmt)
//   4. driver.setup_transfers()  +  driver.setup_feedback()
//   5. driver.start()
//   6. loop: driver.push_audio(pcm, size)  ←  from AudioDecoder
//   7. driver.stop()  /  driver.close()
// ─────────────────────────────────────────────────────────────────────────────
class UsbAudioEnhancedDriver {
public:
    UsbAudioEnhancedDriver();
    ~UsbAudioEnhancedDriver();

    // ── Device lifecycle ──────────────────────────────────────────────────────
    // ctx must remain valid until close() is called.
    bool open(libusb_context* ctx,
              uint16_t vid, uint16_t pid,
              int fd, bool use_android_fd);
    void close();

    // ── Format selection ──────────────────────────────────────────────────────
    const std::vector<UsbAudioFormat>& get_available_formats() const {
        return available_formats_;
    }

    // Returns the best matching UsbAudioFormat or nullptr.
    // Pass 0 / false to leave a parameter unconstrained.
    const UsbAudioFormat* find_best_format(int sample_rate,
                                           int bit_depth,
                                           bool want_dsd) const;

    // Configure the device for the given format (alt-setting + sample rate).
    bool set_audio_format(const UsbAudioFormat& fmt);

    // ── Transfer pipeline ─────────────────────────────────────────────────────
    bool setup_transfers();
    bool setup_feedback();
    void start();
    void stop();
    bool is_running() const { return running_.load(); }

    // ── Audio data input ──────────────────────────────────────────────────────
    // Non-blocking: returns bytes actually queued (may be less if buffer is full).
    size_t push_audio(const uint8_t* data, size_t size);

    // Blocking: spins with 0.5 ms sleeps until ALL bytes are written or the
    // driver is stopped.  Returns size on success, -1 if the driver stopped.
    // This is the preferred call from the decoder thread — it makes the thread
    // clock-lock to the DAC rate without any JVM scheduler involvement.
    ssize_t push_audio_blocking(const uint8_t* data, size_t size);

    // ── Volume control ────────────────────────────────────────────────────────
    bool set_volume(int volume_percent);
    int  get_volume();

    // ── Accessors ─────────────────────────────────────────────────────────────
    libusb_device_handle*  get_handle()         const { return handle_; }
    const UsbAudioFormat&  get_current_format() const { return current_format_; }
    uint32_t               underrun_count()     const { return underrun_count_.load(); }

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

    // Ring buffer: filled by push_audio_blocking(), drained by transfer_callback().
    //
    // Size budget:
    //   352 kHz / 32-bit / stereo = 2 818 560 bytes/s  →  2 MB ≈ 720 ms
    //    44 kHz / 16-bit / stereo =   176 400 bytes/s  →  2 MB ≈ 11 s
    //
    // 2 MB gives enough headroom for any Android scheduler preemption even at
    // the highest supported sample rate, while staying well within app RAM limits.
    static const size_t RING_BYTES = 2 * 1024 * 1024;  // 2 MB
    AudioRingBuffer ring_buf_;

    std::atomic<uint32_t> underrun_count_{0};

    bool set_sample_rate_uac1(int sample_rate);
    bool set_sample_rate_uac2(int sample_rate, uint8_t clock_id);

    void fill_transfer_buffer(uint8_t* buf, size_t len);
    void free_transfers();
    void free_feedback();

    static void transfer_callback(libusb_transfer* transfer);
    static void feedback_callback(libusb_transfer* transfer);
    std::atomic<bool>   stopping_{false};
};