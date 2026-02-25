#pragma once
#include <vector>
#include <string>
#include <atomic>
#include <cstdint>
#include "config.h"

extern "C" {
#include <libavfilter/avfilter.h>
#include <libavfilter/buffersrc.h>
#include <libavfilter/buffersink.h>
}

struct EqualizerBand {
    float frequency;  // Hz
    float width;      // Hz
    float gain;       // dB
};

// ─────────────────────────────────────────────────────────────────────────────
// RawSampleFormat — расширенный список форматов для wire PCM данных,
// включает S24_3LE которого нет в AVSampleFormat.
// ─────────────────────────────────────────────────────────────────────────────
enum class RawSampleFormat {
    UNKNOWN,
    S16_LE,   // 2 байта/сэмпл, знаковый LE
    S24_3LE,  // 3 байта/сэмпл, знаковый LE — типичный USB DAC wire format
    S24_LE,   // 3 байта данных в 4-байтном контейнере (LSB=0)
    S32_LE,   // 4 байта/сэмпл, знаковый LE
    F32,      // 4 байта, IEEE 754 float
};

// ─────────────────────────────────────────────────────────────────────────────
// AudioFilter
// ─────────────────────────────────────────────────────────────────────────────
class AudioFilter {
public:
    AudioFilter();
    ~AudioFilter();

    // Инициализация — передаётся AVSampleFormat из декодера
    bool init(int sampleRate, int channels, AVSampleFormat format);

    // Явно задать wire-формат если он отличается от AVSampleFormat.
    // Пример: когда USB DAC принимает S24_3LE, а декодер выдаёт S32.
    void            setRawFormat(RawSampleFormat fmt) { rawFormat_ = fmt; }
    RawSampleFormat getRawFormat() const              { return rawFormat_; }

    void setEqualizer(const std::vector<EqualizerBand>& bands);
    void setLimiter(float thresholdDB, float ratio);

    // Программная громкость [0..200], 100 = unity, 200 = +6dB, 0 = mute.
    // Потокобезопасно: std::atomic, записывается из JNI-потока,
    // читается из decode-потока без блокировок.
    void setVolume(int volumePercent);
    int  getVolume() const;

    // Обработка блока аудио: применяет громкость (и DSP если добавлено).
    bool process(const uint8_t* input, size_t inputSize,
                 std::vector<uint8_t>& output);

private:
    AVFilterGraph*   filterGraph_   = nullptr;
    AVFilterContext* bufferSrcCtx_  = nullptr;
    AVFilterContext* bufferSinkCtx_ = nullptr;
    AVFilterContext* equalizerCtx_  = nullptr;
    AVFilterContext* limiterCtx_    = nullptr;

    int             sampleRate_ = 44100;
    int             channels_   = 2;
    AVSampleFormat  format_     = AV_SAMPLE_FMT_S16;
    RawSampleFormat rawFormat_  = RawSampleFormat::UNKNOWN;

    // Q16 fixed-point множитель громкости: 100% = 65536
    std::atomic<int32_t> volumeQ16_{65536};

    bool        createFilterChain();
    std::string buildEqualizerFilterString(const std::vector<EqualizerBand>& bands);
    void        applyVolume(const uint8_t* src, uint8_t* dst, size_t bytes);

    // ── S24_3LE helper: знаковое чтение/запись 3-байтных сэмплов ─────────────

    static inline int32_t read_s24le(const uint8_t* p) {
        int32_t v = (int32_t)p[0]
                    | ((int32_t)p[1] <<  8)
                    | ((int32_t)p[2] << 16);
        if (v & 0x00800000) v |= (int32_t)0xFF000000;  // sign-extend бит 23
        return v;
    }

    static inline void write_s24le(uint8_t* p, int32_t v) {
        p[0] = (uint8_t)( v        & 0xFF);
        p[1] = (uint8_t)((v >>  8) & 0xFF);
        p[2] = (uint8_t)((v >> 16) & 0xFF);
    }
};