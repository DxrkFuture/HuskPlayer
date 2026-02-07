#pragma once
#include <vector>
#include <string>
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

class AudioFilter {
public:
    AudioFilter();
    ~AudioFilter();

    // Инициализация цепочки фильтров
    bool init(int sampleRate, int channels, AVSampleFormat format);

    // Установка параметров эквалайзера
    void setEqualizer(const std::vector<EqualizerBand>& bands);

    // Установка лимитера
    void setLimiter(float thresholdDB, float ratio);

    // Обработка аудио
    bool process(const uint8_t* input, size_t inputSize,
                 std::vector<uint8_t>& output);

private:
    AVFilterGraph* filterGraph_ = nullptr;
    AVFilterContext* bufferSrcCtx_ = nullptr;
    AVFilterContext* bufferSinkCtx_ = nullptr;
    AVFilterContext* equalizerCtx_ = nullptr;
    AVFilterContext* limiterCtx_ = nullptr;

    int sampleRate_;
    int channels_;
    AVSampleFormat format_;

    bool createFilterChain();
    std::string buildEqualizerFilterString(const std::vector<EqualizerBand>& bands);
};