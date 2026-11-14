#pragma once
#include <vector>
#include <string>
#include <atomic>
#include <mutex>
#include <cstdint>
#include "config.h"

extern "C" {
#include <libavutil/samplefmt.h>
}

// Оставляем для обратной совместимости
struct EqualizerBand {
    float frequency;
    float width;
    float gain;
};

// Расширенный список форматов для wire PCM данных
enum class RawSampleFormat {
    UNKNOWN,
    S16_LE,   // 2 байта/сэмпл, знаковый LE
    S24_3LE,  // 3 байта/сэмпл, знаковый LE — типичный USB DAC wire format
    S24_LE,   // 3 байта данных в 4-байтном контейнере (LSB=0)
    S32_LE,   // 4 байта/сэмпл, знаковый LE
    F32,      // 4 байта, IEEE 754 float
};

// Типы биквад-фильтров (соответствуют формату AutoEQ ParametricEQ.txt: PK / LSC / HSC)
enum class BiquadType : int {
    PEAKING    = 0,  // PK
    LOW_SHELF  = 1,  // LSC
    HIGH_SHELF = 2   // HSC
};

struct EqBandConfig {
    bool       enabled   = true;
    BiquadType type      = BiquadType::PEAKING;
    float      frequency = 1000.0f;
    float      gainDb    = 0.0f;
    float      q         = 1.41f;
};

struct DspConfig {
    static constexpr int kMaxChannels = 8;

    // Громкость и предусиление
    int   volumePercent = 100;   // [0..200]
    float preampDb      = 0.0f;  // [-15.0 .. +15.0]

    // Параметрический EQ / AutoEQ
    bool                      eqEnabled = false;
    std::string               eqProfileName;
    std::vector<EqBandConfig> eqBands;

    // Аудиоэффекты
    bool  monoMode    = false;
    float balance     = 0.0f;   // [-1.0 .. +1.0]
    float stereoWidth = 1.0f;   // [0.0 .. 2.0], 1.0 = оригинал

    bool  crossfeedEnabled = false;
    float crossfeedLevel   = 0.35f; // [0.0 .. 1.0]

    bool  reverbEnabled  = false;
    float reverbRoomSize = 0.5f;    // [0.0 .. 1.0]
    float reverbDamping  = 0.5f;    // [0.0 .. 1.0]
    float reverbWet      = 0.25f;   // [0.0 .. 1.0]

    // Динамика (Limiter)
    bool  limiterEnabled     = false;
    float limiterThresholdDb = -0.5f; // [-12.0 .. 0.0]
    float limiterReleaseMs   = 80.0f; // [10.0 .. 500.0]

    bool isBypass() const;
    bool hasEffectsActive() const;
};

class AudioFilter {
public:
    AudioFilter();
    ~AudioFilter();

    // Инициализация с актуальными sampleRate и channels (после SWR, перед выводом на ЦАП!)
    bool init(int sampleRate, int channels, AVSampleFormat format);

    void            setRawFormat(RawSampleFormat fmt) { rawFormat_ = fmt; }
    RawSampleFormat getRawFormat() const              { return rawFormat_; }

    // Потокобезопасные сеттеры из JNI / UI
    void setVolume(int volumePercent);
    int  getVolume() const;

    void setDspConfig(const DspConfig& cfg);
    DspConfig getDspConfig() const;

    // Старые методы для совместимости
    void setEqualizer(const std::vector<EqualizerBand>& bands);
    void setLimiter(float thresholdDB, float ratio);

    // Основная обработка буфера на decode-потоке
    bool process(const uint8_t* input, size_t inputSize,
                 std::vector<uint8_t>& output);

private:
    // Внутренний Biquad (коэффициенты и состояние в double — стабильность на 192/384кГц и НЧ)
    struct BiquadState {
        double b0 = 1.0, b1 = 0.0, b2 = 0.0;
        double a1 = 0.0, a2 = 0.0;
        double z1[DspConfig::kMaxChannels] = {};
        double z2[DspConfig::kMaxChannels] = {};

        void resetState() {
            for (int c = 0; c < DspConfig::kMaxChannels; ++c) {
                z1[c] = 0.0;
                z2[c] = 0.0;
            }
        }
        inline double tick(double x, int ch) {
            double y = b0 * x + z1[ch];
            z1[ch] = b1 * x - a1 * y + z2[ch];
            z2[ch] = b2 * x - a2 * y;
            return y;
        }
    };

    // Простой Freeverb (8 comb + 4 allpass на канал)
    struct CombFilter {
        std::vector<float> buf;
        int    pos        = 0;
        float  filterStore = 0.0f;
        float  feedback   = 0.5f;
        float  damp1      = 0.5f;
        float  damp2      = 0.5f;

        void resize(int size) {
            buf.assign(size > 1 ? size : 1, 0.0f);
            pos = 0;
            filterStore = 0.0f;
        }
        inline float process(float input) {
            float output = buf[pos];
            filterStore = (output * damp2) + (filterStore * damp1);
            buf[pos] = input + (filterStore * feedback);
            if (++pos >= (int)buf.size()) pos = 0;
            return output;
        }
    };

    struct AllpassFilter {
        std::vector<float> buf;
        int pos = 0;

        void resize(int size) {
            buf.assign(size > 1 ? size : 1, 0.0f);
            pos = 0;
        }
        inline float process(float input) {
            float bufOut = buf[pos];
            float output = -input + bufOut;
            buf[pos] = input + (bufOut * 0.5f);
            if (++pos >= (int)buf.size()) pos = 0;
            return output;
        }
    };

    struct ReverbEngine {
        static constexpr int kNumCombs     = 8;
        static constexpr int kNumAllpasses = 4;
        CombFilter    comb[2][kNumCombs];
        AllpassFilter allpass[2][kNumAllpasses];
        int           initializedRate = 0;

        void prepare(int sampleRate);
        void updateParams(float roomSize, float damping);
        void processStereo(double& l, double& r, float wet);
    };

    struct CrossfeedEngine {
        std::vector<float> delayL;
        std::vector<float> delayR;
        int    delayPos       = 0;
        double lpfL           = 0.0;
        double lpfR           = 0.0;
        double lpfCoeff       = 0.1;
        int    initializedRate = 0;

        void prepare(int sampleRate);
        void processStereo(double& l, double& r, float level);
    };

    int             sampleRate_ = 44100;
    int             channels_   = 2;
    AVSampleFormat  format_     = AV_SAMPLE_FMT_S16;
    RawSampleFormat rawFormat_  = RawSampleFormat::UNKNOWN;

    // Конфигурация с защитой от гонок при обновлении из UI
    mutable std::mutex configMutex_;
    DspConfig          pendingConfig_;
    std::atomic<bool>  configDirty_{false};

    // Рабочая копия (используется только в decode-потоке)
    DspConfig                activeConfig_;
    std::vector<BiquadState> eqBiquads_;
    CrossfeedEngine          crossfeed_;
    ReverbEngine             reverb_;

    // Состояние лимитера
    double limiterEnvGain_     = 1.0;
    double limiterThreshLin_   = 1.0;
    double limiterReleaseCoef_ = 0.999;

    // Буфер для промежуточных сэмплов в float64
    std::vector<double> workBuf_;
    uint32_t            ditherState_ = 0x12345678u;

    RawSampleFormat resolveSampleFormat() const;
    void syncAndUpdateCoefficients(bool forceResetState);
    void computeBiquad(BiquadState& bq, const EqBandConfig& band, int sampleRate);

    // 24-bit LE helpers
    static inline int32_t read_s24le(const uint8_t* p) {
        int32_t v = (int32_t)p[0] | ((int32_t)p[1] << 8) | ((int32_t)p[2] << 16);
        if (v & 0x00800000) v |= (int32_t)0xFF000000;
        return v;
    }

    static inline void write_s24le(uint8_t* p, int32_t v) {
        p[0] = (uint8_t)( v        & 0xFF);
        p[1] = (uint8_t)((v >>  8) & 0xFF);
        p[2] = (uint8_t)((v >> 16) & 0xFF);
    }
};