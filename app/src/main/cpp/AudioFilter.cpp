#include "AudioFilter.h"
#include <cstring>
#include <cstdint>
#include <android/log.h>

#define LOG_TAG "AudioFilter"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

// ─────────────────────────────────────────────────────────────────────────────
// Clamp helpers
// ─────────────────────────────────────────────────────────────────────────────

static inline int32_t clamp16(int32_t v) {
    if (v >  32767) return  32767;
    if (v < -32768) return -32768;
    return v;
}

static inline int32_t clamp24(int32_t v) {
    if (v >  8388607)  return  8388607;   // 2^23 - 1
    if (v < -8388608)  return -8388608;   // -2^23
    return v;
}

static inline int32_t clamp32(int64_t v) {
    if (v >  2147483647LL) return  2147483647;
    if (v < -2147483648LL) return -2147483648;
    return (int32_t)v;
}

// ─────────────────────────────────────────────────────────────────────────────
// Construction / Destruction
// ─────────────────────────────────────────────────────────────────────────────

AudioFilter::AudioFilter()
        : filterGraph_(nullptr), bufferSrcCtx_(nullptr), bufferSinkCtx_(nullptr),
          equalizerCtx_(nullptr), limiterCtx_(nullptr) {}

AudioFilter::~AudioFilter() {
    if (filterGraph_) {
        avfilter_graph_free(&filterGraph_);
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// init
// ─────────────────────────────────────────────────────────────────────────────

bool AudioFilter::init(int sampleRate, int channels, AVSampleFormat format) {
    sampleRate_ = sampleRate;
    channels_   = channels;
    format_     = format;

    // Устанавливаем rawFormat_ на основе AVSampleFormat
    switch (format) {
        case AV_SAMPLE_FMT_S16:
        case AV_SAMPLE_FMT_S16P:
            rawFormat_ = RawSampleFormat::S16_LE;
            break;
        case AV_SAMPLE_FMT_S32:
        case AV_SAMPLE_FMT_S32P:
            rawFormat_ = RawSampleFormat::S32_LE;
            break;
        case AV_SAMPLE_FMT_FLT:
        case AV_SAMPLE_FMT_FLTP:
            rawFormat_ = RawSampleFormat::F32;
            break;
        default:
            rawFormat_ = RawSampleFormat::UNKNOWN;
            break;
    }

    LOGI("AudioFilter init: rate=%d, channels=%d, avfmt=%d, rawfmt=%d",
         sampleRate, channels, (int)format, (int)rawFormat_);
    return true;
}

// ─────────────────────────────────────────────────────────────────────────────
// Volume (Q16 fixed-point, атомарный)
// ─────────────────────────────────────────────────────────────────────────────

void AudioFilter::setVolume(int volumePercent) {
    if (volumePercent < 0)   volumePercent = 0;
    if (volumePercent > 200) volumePercent = 200;

    int32_t q16 = (int32_t)((volumePercent * 65536LL) / 100);
    volumeQ16_.store(q16, std::memory_order_relaxed);

    LOGD("setVolume: %d%% → Q16=%d", volumePercent, q16);
}

int AudioFilter::getVolume() const {
    int32_t q16 = volumeQ16_.load(std::memory_order_relaxed);
    return (int)((q16 * 100LL) / 65536);
}

// ─────────────────────────────────────────────────────────────────────────────
// applyVolume — ядро DSP
//
// Поддерживаемые форматы:
//   S16_LE   — 2 байта/сэмпл
//   S24_3LE  — 3 байта/сэмпл (USB DAC packed format)
//   S24_LE   — 4 байта/сэмпл, данные в битах [0..23], бит 24..31 = 0
//   S32_LE   — 4 байта/сэмпл
//   F32      — 4 байта/сэмпл IEEE 754 float
//   UNKNOWN  — passthrough (копируем as-is)
// ─────────────────────────────────────────────────────────────────────────────

void AudioFilter::applyVolume(const uint8_t* src, uint8_t* dst, size_t bytes) {
    const int32_t q16 = volumeQ16_.load(std::memory_order_relaxed);

    // ── Быстрые пути ─────────────────────────────────────────────────────────
    if (q16 == 65536) {
        // Unity gain — просто копируем
        if (src != dst) std::memcpy(dst, src, bytes);
        return;
    }
    if (q16 == 0) {
        std::memset(dst, 0, bytes);
        return;
    }

    // Определяем реальный формат данных
    RawSampleFormat fmt = rawFormat_;
    if (fmt == RawSampleFormat::UNKNOWN) {
        // Fallback: определяем по AVSampleFormat
        switch (format_) {
            case AV_SAMPLE_FMT_S16:
            case AV_SAMPLE_FMT_S16P: fmt = RawSampleFormat::S16_LE; break;
            case AV_SAMPLE_FMT_S32:
            case AV_SAMPLE_FMT_S32P: fmt = RawSampleFormat::S32_LE; break;
            case AV_SAMPLE_FMT_FLT:
            case AV_SAMPLE_FMT_FLTP: fmt = RawSampleFormat::F32;    break;
            default:
                LOGW("applyVolume: unknown format, passthrough");
                if (src != dst) std::memcpy(dst, src, bytes);
                return;
        }
    }

    // ── Обработка по формату ──────────────────────────────────────────────────

    switch (fmt) {

        // ── S16_LE: 2 байта/сэмпл ────────────────────────────────────────────
        case RawSampleFormat::S16_LE: {
            const size_t count = bytes / 2;
            const int16_t* in  = reinterpret_cast<const int16_t*>(src);
            int16_t*       out = reinterpret_cast<int16_t*>(dst);
            for (size_t i = 0; i < count; ++i) {
                int32_t v = ((int32_t)in[i] * q16) >> 16;
                out[i] = (int16_t)clamp16(v);
            }
            break;
        }

            // ── S24_3LE: 3 байта/сэмпл ───────────────────────────────────────────
            // Типичный wire-формат USB DAC с 24-битным разрешением.
            // Читаем 3 байта → расширяем знак до 32 бит → умножаем → записываем 3 байта.
        case RawSampleFormat::S24_3LE: {
            const size_t count = bytes / 3;
            const uint8_t* in = src;
            uint8_t*      out = dst;
            for (size_t i = 0; i < count; ++i, in += 3, out += 3) {
                int32_t v = read_s24le(in);
                // Умножаем через 64-bit чтобы не потерять точность
                int64_t scaled = ((int64_t)v * q16) >> 16;
                write_s24le(out, clamp24((int32_t)scaled));
            }
            break;
        }

            // ── S24_LE: 24-bit в 32-bit контейнере ───────────────────────────────
            // Данные выровнены по MSB: реальное значение = word >> 8 (или >> 0).
            // Формат зависит от устройства — обрабатываем как S32 с клиппингом 24 бит.
        case RawSampleFormat::S24_LE: {
            const size_t count = bytes / 4;
            const int32_t* in  = reinterpret_cast<const int32_t*>(src);
            int32_t*       out = reinterpret_cast<int32_t*>(dst);
            for (size_t i = 0; i < count; ++i) {
                // Трактуем нижние 24 бита как значение
                int32_t v24 = in[i] & 0x00FFFFFF;
                if (v24 & 0x00800000) v24 |= (int32_t)0xFF000000;  // sign extend
                int64_t scaled = ((int64_t)v24 * q16) >> 16;
                out[i] = clamp24((int32_t)scaled) & 0x00FFFFFF;
            }
            break;
        }

            // ── S32_LE: 4 байта/сэмпл ────────────────────────────────────────────
        case RawSampleFormat::S32_LE: {
            const size_t count = bytes / 4;
            const int32_t* in  = reinterpret_cast<const int32_t*>(src);
            int32_t*       out = reinterpret_cast<int32_t*>(dst);
            for (size_t i = 0; i < count; ++i) {
                int64_t v = ((int64_t)in[i] * q16) >> 16;
                out[i] = clamp32(v);
            }
            break;
        }

            // ── F32: IEEE 754 float ───────────────────────────────────────────────
        case RawSampleFormat::F32: {
            const float gain    = (float)q16 / 65536.0f;
            const size_t count  = bytes / 4;
            const float* in     = reinterpret_cast<const float*>(src);
            float*       out    = reinterpret_cast<float*>(dst);
            for (size_t i = 0; i < count; ++i) {
                out[i] = in[i] * gain;
                // Мягкое клиппирование float (-1.0..+1.0) при усилении
                if (out[i] >  1.0f) out[i] =  1.0f;
                if (out[i] < -1.0f) out[i] = -1.0f;
            }
            break;
        }

        default:
            if (src != dst) std::memcpy(dst, src, bytes);
            break;
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Заглушки для эквалайзера и лимитера
// ─────────────────────────────────────────────────────────────────────────────

void AudioFilter::setEqualizer(const std::vector<EqualizerBand>& bands) {
    // TODO
}

void AudioFilter::setLimiter(float thresholdDB, float ratio) {
    // TODO
}

bool AudioFilter::createFilterChain() {
    return false;  // TODO
}

std::string AudioFilter::buildEqualizerFilterString(const std::vector<EqualizerBand>& bands) {
    return "";
}

// ─────────────────────────────────────────────────────────────────────────────
// process — основной entry point из native-lib.cpp
// ─────────────────────────────────────────────────────────────────────────────

bool AudioFilter::process(const uint8_t* input, size_t inputSize,
                          std::vector<uint8_t>& output) {
    output.resize(inputSize);
    applyVolume(input, output.data(), inputSize);
    return true;
}