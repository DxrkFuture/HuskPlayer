#include "AudioFilter.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <android/log.h>

#define LOG_TAG "AudioFilter"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

// C++14: ODR-used static constexpr member needs an out-of-class definition.
constexpr int DspConfig::kMaxChannels;

static inline float clampf(float v, float lo, float hi) {
    return (v < lo) ? lo : ((v > hi) ? hi : v);
}

static inline double clampd(double v, double lo, double hi) {
    return (v < lo) ? lo : ((v > hi) ? hi : v);
}

static inline int32_t clamp16(int64_t v) {
    if (v >  32767LL) return  32767;
    if (v < -32768LL) return -32768;
    return (int32_t)v;
}

static inline int32_t clamp24(int64_t v) {
    if (v >  8388607LL) return  8388607;
    if (v < -8388608LL) return -8388608;
    return (int32_t)v;
}

static inline int32_t clamp32(int64_t v) {
    if (v >  2147483647LL) return  2147483647;
    if (v < -2147483648LL) return -2147483648;
    return (int32_t)v;
}

// ─────────────────────────────────────────────────────────────────────────────
// DspConfig helpers
// ─────────────────────────────────────────────────────────────────────────────

bool DspConfig::hasEffectsActive() const {
    if (monoMode) return true;
    if (std::abs(balance) > 0.005f) return true;
    if (std::abs(stereoWidth - 1.0f) > 0.005f) return true;
    if (crossfeedEnabled || reverbEnabled) return true;
    return false;
}

bool DspConfig::isBypass() const {
    if (volumePercent != 100) return false;
    if (std::abs(preampDb) > 0.01f) return false;
    if (eqEnabled) {
        for (size_t i = 0; i < eqBands.size(); ++i) {
            if (eqBands[i].enabled && std::abs(eqBands[i].gainDb) > 0.01f) {
                return false;
            }
        }
    }
    if (hasEffectsActive()) return false;
    if (limiterEnabled) return false;
    return true;
}

// ─────────────────────────────────────────────────────────────────────────────
// CrossfeedEngine (Meier / Bauer style для наушников)
// ─────────────────────────────────────────────────────────────────────────────

void AudioFilter::CrossfeedEngine::prepare(int sampleRate) {
    if (sampleRate <= 0) sampleRate = 44100;
    if (initializedRate == sampleRate && !delayL.empty()) return;

    // ~280 мкс межушная задержка (ITD)
    int delaySamples = std::max(1, (int)std::lround(0.00028 * (double)sampleRate));
    delayL.assign((size_t)delaySamples, 0.0f);
    delayR.assign((size_t)delaySamples, 0.0f);
    delayPos = 0;
    lpfL = 0.0;
    lpfR = 0.0;

    // Однополюсный LPF ~700 Гц
    double fc = 700.0;
    lpfCoeff = 1.0 - std::exp(-2.0 * M_PI * fc / (double)sampleRate);
    initializedRate = sampleRate;
}

void AudioFilter::CrossfeedEngine::processStereo(double& l, double& r, float level) {
    float lv = clampf(level, 0.0f, 1.0f);
    if (lv <= 0.001f || delayL.empty()) return;

    // Фильтруем перекрёстный сигнал по ВЧ
    lpfL += lpfCoeff * (l - lpfL);
    lpfR += lpfCoeff * (r - lpfR);

    // Читаем задержанный сигнал и пишем новый
    float delayedL = delayL[delayPos];
    float delayedR = delayR[delayPos];
    delayL[delayPos] = (float)lpfL;
    delayR[delayPos] = (float)lpfR;

    if (++delayPos >= (int)delayL.size()) delayPos = 0;

    double crossGain  = 0.42 * (double)lv;
    double directGain = 1.0 - 0.25 * (double)lv;

    double outL = directGain * l + crossGain * (double)delayedR;
    double outR = directGain * r + crossGain * (double)delayedL;
    l = outL;
    r = outR;
}

// ─────────────────────────────────────────────────────────────────────────────
// ReverbEngine (Freeverb)
// ─────────────────────────────────────────────────────────────────────────────

void AudioFilter::ReverbEngine::prepare(int sampleRate) {
    if (sampleRate <= 0) sampleRate = 44100;
    if (initializedRate == sampleRate) return;

    static const int kCombTuning[kNumCombs]     = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
    static const int kAllpassTuning[kNumAllpasses] = {556, 441, 341, 225};
    static const int kStereoSpread = 23;

    double scale = (double)sampleRate / 44100.0;
    for (int i = 0; i < kNumCombs; ++i) {
        comb[0][i].resize(std::max(8, (int)std::lround(kCombTuning[i] * scale)));
        comb[1][i].resize(std::max(8, (int)std::lround((kCombTuning[i] + kStereoSpread) * scale)));
    }
    for (int i = 0; i < kNumAllpasses; ++i) {
        allpass[0][i].resize(std::max(8, (int)std::lround(kAllpassTuning[i] * scale)));
        allpass[1][i].resize(std::max(8, (int)std::lround((kAllpassTuning[i] + kStereoSpread) * scale)));
    }
    initializedRate = sampleRate;
}

void AudioFilter::ReverbEngine::updateParams(float roomSize, float damping) {
    float rs = clampf(roomSize, 0.0f, 1.0f);
    float dm = clampf(damping,  0.0f, 1.0f);

    float fb    = 0.70f + rs * 0.28f; // [0.70 .. 0.98]
    float damp1 = dm * 0.40f;
    float damp2 = 1.0f - damp1;

    for (int ch = 0; ch < 2; ++ch) {
        for (int i = 0; i < kNumCombs; ++i) {
            comb[ch][i].feedback = fb;
            comb[ch][i].damp1    = damp1;
            comb[ch][i].damp2    = damp2;
        }
    }
}

void AudioFilter::ReverbEngine::processStereo(double& l, double& r, float wet) {
    float w = clampf(wet, 0.0f, 1.0f);
    if (w <= 0.001f) return;

    float monoIn = (float)((l + r) * 0.5 * 0.015);
    float outL = 0.0f;
    float outR = 0.0f;

    for (int i = 0; i < kNumCombs; ++i) {
        outL += comb[0][i].process(monoIn);
        outR += comb[1][i].process(monoIn);
    }
    for (int i = 0; i < kNumAllpasses; ++i) {
        outL = allpass[0][i].process(outL);
        outR = allpass[1][i].process(outR);
    }

    double dryGain = 1.0 - 0.35 * (double)w;
    double wetGain = 0.70 * (double)w;
    l = l * dryGain + (double)outL * wetGain;
    r = r * dryGain + (double)outR * wetGain;
}

// ─────────────────────────────────────────────────────────────────────────────
// AudioFilter lifecycle & configuration
// ─────────────────────────────────────────────────────────────────────────────

AudioFilter::AudioFilter() {}

AudioFilter::~AudioFilter() {}

bool AudioFilter::init(int sampleRate, int channels, AVSampleFormat format) {
    sampleRate_ = (sampleRate > 0) ? sampleRate : 44100;
    channels_   = (channels   > 0) ? std::min(channels, DspConfig::kMaxChannels) : 2;
    format_     = format;

    syncAndUpdateCoefficients(true);

    LOGI("AudioFilter init: rate=%d, ch=%d, avfmt=%d, rawfmt=%d",
         sampleRate_, channels_, (int)format_, (int)rawFormat_);
    return true;
}

void AudioFilter::setVolume(int volumePercent) {
    if (volumePercent < 0)   volumePercent = 0;
    if (volumePercent > 200) volumePercent = 200;

    std::lock_guard<std::mutex> lock(configMutex_);
    pendingConfig_.volumePercent = volumePercent;
    configDirty_.store(true, std::memory_order_release);
}

int AudioFilter::getVolume() const {
    std::lock_guard<std::mutex> lock(configMutex_);
    return pendingConfig_.volumePercent;
}

void AudioFilter::setDspConfig(const DspConfig& cfg) {
    std::lock_guard<std::mutex> lock(configMutex_);
    int currentVol = pendingConfig_.volumePercent;
    pendingConfig_ = cfg;
    // Если внешний вызов передал громкость < 0, сохраняем текущую
    if (pendingConfig_.volumePercent < 0) {
        pendingConfig_.volumePercent = currentVol;
    }
    pendingConfig_.volumePercent = std::max(0, std::min(200, pendingConfig_.volumePercent));
    pendingConfig_.preampDb      = clampf(pendingConfig_.preampDb, -18.0f, 18.0f);
    pendingConfig_.balance       = clampf(pendingConfig_.balance, -1.0f, 1.0f);
    pendingConfig_.stereoWidth   = clampf(pendingConfig_.stereoWidth, 0.0f, 2.0f);
    pendingConfig_.crossfeedLevel= clampf(pendingConfig_.crossfeedLevel, 0.0f, 1.0f);
    pendingConfig_.reverbRoomSize= clampf(pendingConfig_.reverbRoomSize, 0.0f, 1.0f);
    pendingConfig_.reverbDamping = clampf(pendingConfig_.reverbDamping, 0.0f, 1.0f);
    pendingConfig_.reverbWet     = clampf(pendingConfig_.reverbWet, 0.0f, 1.0f);
    pendingConfig_.limiterThresholdDb = clampf(pendingConfig_.limiterThresholdDb, -18.0f, 0.0f);
    pendingConfig_.limiterReleaseMs   = clampf(pendingConfig_.limiterReleaseMs, 10.0f, 500.0f);

    configDirty_.store(true, std::memory_order_release);
}

DspConfig AudioFilter::getDspConfig() const {
    std::lock_guard<std::mutex> lock(configMutex_);
    return pendingConfig_;
}

void AudioFilter::setDspChain(const DspChainConfig& chain) {
    std::lock_guard<std::mutex> lock(configMutex_);
    pendingChain_ = chain;
    configDirty_.store(true, std::memory_order_release);
}

DspChainConfig AudioFilter::getDspChain() const {
    std::lock_guard<std::mutex> lock(configMutex_);
    return pendingChain_;
}

void AudioFilter::setEqualizer(const std::vector<EqualizerBand>& bands) {
    std::lock_guard<std::mutex> lock(configMutex_);
    pendingConfig_.eqBands.clear();
    for (size_t i = 0; i < bands.size(); ++i) {
        EqBandConfig b;
        b.enabled   = true;
        b.type      = BiquadType::PEAKING;
        b.frequency = bands[i].frequency;
        b.gainDb    = bands[i].gain;
        b.q         = (bands[i].width > 0.0f) ? (bands[i].frequency / bands[i].width) : 1.41f;
        pendingConfig_.eqBands.push_back(b);
    }
    pendingConfig_.eqEnabled = !pendingConfig_.eqBands.empty();
    configDirty_.store(true, std::memory_order_release);
}

void AudioFilter::setLimiter(float thresholdDB, float /*ratio*/) {
    std::lock_guard<std::mutex> lock(configMutex_);
    pendingConfig_.limiterEnabled     = true;
    pendingConfig_.limiterThresholdDb = clampf(thresholdDB, -18.0f, 0.0f);
    configDirty_.store(true, std::memory_order_release);
}

// ─────────────────────────────────────────────────────────────────────────────
// Расчёт коэффициентов Biquad (RBJ Audio EQ Cookbook)
// ─────────────────────────────────────────────────────────────────────────────

void AudioFilter::computeBiquad(BiquadState& bq, const EqBandConfig& band, int sampleRate) {
    if (!band.enabled ||
        std::abs(band.gainDb) < 0.01f ||
        band.frequency <= 5.0f ||
        band.frequency >= 0.495f * (float)sampleRate)
    {
        bq.b0 = 1.0; bq.b1 = 0.0; bq.b2 = 0.0;
        bq.a1 = 0.0; bq.a2 = 0.0;
        return;
    }

    double fs = (double)sampleRate;
    double fc = (double)band.frequency;
    double q  = std::max(0.1, (double)band.q);
    double A  = std::pow(10.0, (double)band.gainDb / 40.0);
    double w0 = 2.0 * M_PI * fc / fs;
    double cs = std::cos(w0);
    double sn = std::sin(w0);
    double alpha = sn / (2.0 * q);

    double b0 = 1.0, b1 = 0.0, b2 = 0.0;
    double a0 = 1.0, a1 = 0.0, a2 = 0.0;

    switch (band.type) {
        case BiquadType::PEAKING:
            b0 = 1.0 + alpha * A;
            b1 = -2.0 * cs;
            b2 = 1.0 - alpha * A;
            a0 = 1.0 + alpha / A;
            a1 = -2.0 * cs;
            a2 = 1.0 - alpha / A;
            break;

        case BiquadType::LOW_SHELF: {
            double sq = 2.0 * std::sqrt(A) * alpha;
            b0 = A * ((A + 1.0) - (A - 1.0) * cs + sq);
            b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cs);
            b2 = A * ((A + 1.0) - (A - 1.0) * cs - sq);
            a0 = (A + 1.0) + (A - 1.0) * cs + sq;
            a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cs);
            a2 = (A + 1.0) + (A - 1.0) * cs - sq;
            break;
        }

        case BiquadType::HIGH_SHELF: {
            double sq = 2.0 * std::sqrt(A) * alpha;
            b0 = A * ((A + 1.0) + (A - 1.0) * cs + sq);
            b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cs);
            b2 = A * ((A + 1.0) + (A - 1.0) * cs - sq);
            a0 = (A + 1.0) - (A - 1.0) * cs + sq;
            a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cs);
            a2 = (A + 1.0) - (A - 1.0) * cs - sq;
            break;
        }
    }

    double invA0 = 1.0 / a0;
    bq.b0 = b0 * invA0;
    bq.b1 = b1 * invA0;
    bq.b2 = b2 * invA0;
    bq.a1 = a1 * invA0;
    bq.a2 = a2 * invA0;
}

void AudioFilter::syncAndUpdateCoefficients(bool forceResetState) {
    {
        std::lock_guard<std::mutex> lock(configMutex_);
        activeConfig_ = pendingConfig_;
        activeChain_  = pendingChain_;
        configDirty_.store(false, std::memory_order_release);
    }

    if (activeChain_.active) {
        chainEngine_.sync(activeChain_, sampleRate_, channels_, forceResetState);
        return;
    }

    // Сохраняем z1/z2 если размер таблицы полос не изменился и не просили полный сброс
    bool resizeNeeded = (eqBiquads_.size() != activeConfig_.eqBands.size());
    if (forceResetState || resizeNeeded) {
        eqBiquads_.resize(activeConfig_.eqBands.size());
        for (size_t i = 0; i < eqBiquads_.size(); ++i) {
            eqBiquads_[i].resetState();
        }
    }

    for (size_t i = 0; i < activeConfig_.eqBands.size(); ++i) {
        computeBiquad(eqBiquads_[i], activeConfig_.eqBands[i], sampleRate_);
    }

    if (activeConfig_.crossfeedEnabled) {
        crossfeed_.prepare(sampleRate_);
    }
    if (activeConfig_.reverbEnabled) {
        reverb_.prepare(sampleRate_);
        reverb_.updateParams(activeConfig_.reverbRoomSize, activeConfig_.reverbDamping);
    }

    limiterThreshLin_   = std::pow(10.0, (double)activeConfig_.limiterThresholdDb / 20.0);
    double releaseSec   = std::max(0.005, (double)activeConfig_.limiterReleaseMs / 1000.0);
    limiterReleaseCoef_ = std::exp(-1.0 / (releaseSec * (double)sampleRate_));
    if (forceResetState) {
        limiterEnvGain_ = 1.0;
    }
}

RawSampleFormat AudioFilter::resolveSampleFormat() const {
    if (rawFormat_ != RawSampleFormat::UNKNOWN) return rawFormat_;
    switch (format_) {
        case AV_SAMPLE_FMT_S16:
        case AV_SAMPLE_FMT_S16P: return RawSampleFormat::S16_LE;
        case AV_SAMPLE_FMT_S32:
        case AV_SAMPLE_FMT_S32P: return RawSampleFormat::S32_LE;
        case AV_SAMPLE_FMT_FLT:
        case AV_SAMPLE_FMT_FLTP: return RawSampleFormat::F32;
        default:                 return RawSampleFormat::UNKNOWN;
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// process — ядро DSP
// ─────────────────────────────────────────────────────────────────────────────

bool AudioFilter::process(const uint8_t* input, size_t inputSize,
                          std::vector<uint8_t>& output) {
    if (configDirty_.load(std::memory_order_acquire)) {
        syncAndUpdateCoefficients(false);
    }

    if (!input || inputSize == 0) {
        output.clear();
        return true;
    }

    // Полный Bit-Perfect bypass если вся обработка отключена и volume == 100%
    const bool isBypassNow = activeChain_.active
                             ? (activeConfig_.volumePercent == 100 && chainEngine_.isEmptyOrBypass())
                             : activeConfig_.isBypass();

    if (isBypassNow) {
        output.resize(inputSize);
        std::memcpy(output.data(), input, inputSize);
        return true;
    }

    const RawSampleFormat fmt = resolveSampleFormat();
    if (fmt == RawSampleFormat::UNKNOWN) {
        output.resize(inputSize);
        std::memcpy(output.data(), input, inputSize);
        return true;
    }

    // Быстрое обнуление при volume == 0
    if (activeConfig_.volumePercent == 0) {
        output.assign(inputSize, 0);
        return true;
    }

    int bytesPerSample = 2;
    switch (fmt) {
        case RawSampleFormat::S16_LE:  bytesPerSample = 2; break;
        case RawSampleFormat::S24_3LE: bytesPerSample = 3; break;
        case RawSampleFormat::S24_LE:
        case RawSampleFormat::S32_LE:
        case RawSampleFormat::F32:     bytesPerSample = 4; break;
        default: break;
    }

    const int    ch           = std::max(1, channels_);
    const size_t totalSamples = inputSize / (size_t)bytesPerSample;
    const size_t numFrames    = totalSamples / (size_t)ch;

    if (numFrames == 0) {
        output.resize(inputSize);
        std::memcpy(output.data(), input, inputSize);
        return true;
    }

    const size_t usedSamples = numFrames * (size_t)ch;
    workBuf_.resize(usedSamples);

    // ── Шаг 1: Конвертация входа в double [-1.0 .. 1.0] ──────────────────────
    switch (fmt) {
        case RawSampleFormat::S16_LE: {
            const int16_t* s = reinterpret_cast<const int16_t*>(input);
            constexpr double inv = 1.0 / 32768.0;
            for (size_t i = 0; i < usedSamples; ++i) workBuf_[i] = (double)s[i] * inv;
            break;
        }
        case RawSampleFormat::S24_3LE: {
            const uint8_t* s = input;
            constexpr double inv = 1.0 / 8388608.0;
            for (size_t i = 0; i < usedSamples; ++i, s += 3) {
                workBuf_[i] = (double)read_s24le(s) * inv;
            }
            break;
        }
        case RawSampleFormat::S24_LE: {
            const int32_t* s = reinterpret_cast<const int32_t*>(input);
            constexpr double inv = 1.0 / 8388608.0;
            for (size_t i = 0; i < usedSamples; ++i) {
                int32_t v24 = s[i] & 0x00FFFFFF;
                if (v24 & 0x00800000) v24 |= (int32_t)0xFF000000;
                workBuf_[i] = (double)v24 * inv;
            }
            break;
        }
        case RawSampleFormat::S32_LE: {
            const int32_t* s = reinterpret_cast<const int32_t*>(input);
            constexpr double inv = 1.0 / 2147483648.0;
            for (size_t i = 0; i < usedSamples; ++i) workBuf_[i] = (double)s[i] * inv;
            break;
        }
        case RawSampleFormat::F32: {
            const float* s = reinterpret_cast<const float*>(input);
            for (size_t i = 0; i < usedSamples; ++i) workBuf_[i] = (double)s[i];
            break;
        }
        default: break;
    }

    // ── Шаг 2: Обработка (модульная цепочка ИЛИ legacy DSP) ──────────────────
    if (activeChain_.active) {
        const double volumeLin = (double)activeConfig_.volumePercent / 100.0;
        if (activeConfig_.volumePercent != 100) {
            for (size_t i = 0; i < usedSamples; ++i) {
                workBuf_[i] *= volumeLin;
            }
        }
        chainEngine_.process(workBuf_.data(), numFrames, ch);
    } else {
        const double preampLin = std::pow(10.0, (double) activeConfig_.preampDb / 20.0);
        const double volumeLin = (double) activeConfig_.volumePercent / 100.0;
        const double inputGain = preampLin * volumeLin;

        const bool runEq = activeConfig_.eqEnabled && !eqBiquads_.empty();
        const bool runStereo = (ch == 2);
        const bool runMono = runStereo && activeConfig_.monoMode;
        const bool runWidth = runStereo && !runMono &&
                              (std::abs(activeConfig_.stereoWidth - 1.0f) > 0.005f);
        const bool runBalance = runStereo && (std::abs(activeConfig_.balance) > 0.005f);
        const bool runCrossfeed = runStereo && activeConfig_.crossfeedEnabled;
        const bool runReverb = runStereo && activeConfig_.reverbEnabled;
        const bool runLimiter = activeConfig_.limiterEnabled;

        const double balGainL = (activeConfig_.balance > 0.0f) ? (1.0 -
                                                                  (double) activeConfig_.balance)
                                                               : 1.0;
        const double balGainR = (activeConfig_.balance < 0.0f) ? (1.0 +
                                                                  (double) activeConfig_.balance)
                                                               : 1.0;

        for (size_t f = 0; f < numFrames; ++f) {
            double *frame = workBuf_.data() + f * (size_t) ch;

            // 2.1 Входное усиление + EQ для всех каналов
            for (int c = 0; c < ch; ++c) {
                double x = frame[c] * inputGain;
                if (runEq) {
                    for (size_t b = 0; b < eqBiquads_.size(); ++b) {
                        x = eqBiquads_[b].tick(x, c);
                    }
                }
                frame[c] = x;
            }

            // 2.2 Стерео-эффекты (при ch == 2)
            if (runStereo) {
                double l = frame[0];
                double r = frame[1];

                if (runCrossfeed) {
                    crossfeed_.processStereo(l, r, activeConfig_.crossfeedLevel);
                }
                if (runMono) {
                    double m = 0.5 * (l + r);
                    l = m;
                    r = m;
                } else if (runWidth) {
                    double mid = 0.5 * (l + r);
                    double side = 0.5 * (l - r) * (double) activeConfig_.stereoWidth;
                    l = mid + side;
                    r = mid - side;
                }
                if (runBalance) {
                    l *= balGainL;
                    r *= balGainR;
                }
                if (runReverb) {
                    reverb_.processStereo(l, r, activeConfig_.reverbWet);
                }

                frame[0] = l;
                frame[1] = r;
            }

            // 2.3 Peak Limiter (общий детектор по всем каналам для сохранения стереобаланса)
            if (runLimiter) {
                double peak = 0.0;
                for (int c = 0; c < ch; ++c) {
                    double a = std::abs(frame[c]);
                    if (a > peak) peak = a;
                }
                double targetGain = (peak > limiterThreshLin_)
                                    ? (limiterThreshLin_ / peak)
                                    : 1.0;
                if (targetGain < limiterEnvGain_) {
                    limiterEnvGain_ = targetGain; // мгновенная атака: без пробоя порога
                } else {
                    limiterEnvGain_ =
                            targetGain + limiterReleaseCoef_ * (limiterEnvGain_ - targetGain);
                }
                for (int c = 0; c < ch; ++c) {
                    frame[c] *= limiterEnvGain_;
                }
            }
        }
    }

    // ── Шаг 3: Конвертация обратно в целевой wire-формат ─────────────────────
    output.resize(inputSize);
    switch (fmt) {
        case RawSampleFormat::S16_LE: {
            int16_t* d = reinterpret_cast<int16_t*>(output.data());
            uint32_t rnd = ditherState_;
            for (size_t i = 0; i < usedSamples; ++i) {
                // TPDF дитеринг (±1 LSB) при округлении в 16 бит
                rnd ^= rnd << 13; rnd ^= rnd >> 17; rnd ^= rnd << 5;
                double t1 = ((double)(rnd & 0xFFFF) / 65536.0) - 0.5;
                rnd ^= rnd << 13; rnd ^= rnd >> 17; rnd ^= rnd << 5;
                double t2 = ((double)(rnd & 0xFFFF) / 65536.0) - 0.5;
                double scaled = clampd(workBuf_[i], -1.0, 1.0) * 32767.0 + (t1 + t2);
                d[i] = (int16_t)clamp16((int64_t)std::llround(scaled));
            }
            ditherState_ = rnd;
            break;
        }
        case RawSampleFormat::S24_3LE: {
            uint8_t* d = output.data();
            for (size_t i = 0; i < usedSamples; ++i, d += 3) {
                double scaled = clampd(workBuf_[i], -1.0, 1.0) * 8388607.0;
                write_s24le(d, clamp24((int64_t)std::llround(scaled)));
            }
            break;
        }
        case RawSampleFormat::S24_LE: {
            int32_t* d = reinterpret_cast<int32_t*>(output.data());
            for (size_t i = 0; i < usedSamples; ++i) {
                double scaled = clampd(workBuf_[i], -1.0, 1.0) * 8388607.0;
                d[i] = clamp24((int64_t)std::llround(scaled)) & 0x00FFFFFF;
            }
            break;
        }
        case RawSampleFormat::S32_LE: {
            int32_t* d = reinterpret_cast<int32_t*>(output.data());
            for (size_t i = 0; i < usedSamples; ++i) {
                double scaled = clampd(workBuf_[i], -1.0, 1.0) * 2147483647.0;
                d[i] = clamp32((int64_t)std::llround(scaled));
            }
            break;
        }
        case RawSampleFormat::F32: {
            float* d = reinterpret_cast<float*>(output.data());
            for (size_t i = 0; i < usedSamples; ++i) {
                d[i] = (float)clampd(workBuf_[i], -1.0, 1.0);
            }
            break;
        }
        default: break;
    }

    // Если хвост inputSize не кратен размеру фрейма — докопируем/обнулим
    size_t processedBytes = usedSamples * (size_t)bytesPerSample;
    if (processedBytes < inputSize) {
        std::memset(output.data() + processedBytes, 0, inputSize - processedBytes);
    }

    return true;
}