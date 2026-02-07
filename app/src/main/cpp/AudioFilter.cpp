#include "AudioFilter.h"
#include <cstring>
#include <android/log.h>

#define LOG_TAG "AudioFilter"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

AudioFilter::AudioFilter()
        : filterGraph_(nullptr), bufferSrcCtx_(nullptr), bufferSinkCtx_(nullptr),
          equalizerCtx_(nullptr), limiterCtx_(nullptr) {}

AudioFilter::~AudioFilter() {
    if (filterGraph_) {
        avfilter_graph_free(&filterGraph_);
    }
}

bool AudioFilter::init(int sampleRate, int channels, AVSampleFormat format) {
    sampleRate_ = sampleRate;
    channels_ = channels;
    format_ = format;

    LOGI("AudioFilter initialized: rate=%d, channels=%d", sampleRate, channels);
    return true; // Упрощенная версия - всегда успех
}

void AudioFilter::setEqualizer(const std::vector<EqualizerBand>& bands) {
    // TODO: Реализовать настройку эквалайзера
}

void AudioFilter::setLimiter(float thresholdDB, float ratio) {
    // TODO: Реализовать настройку лимитера
}

bool AudioFilter::process(const uint8_t* input, size_t inputSize,
                          std::vector<uint8_t>& output) {
    // Упрощенная версия - просто копируем данные
    output.resize(inputSize);
    std::memcpy(output.data(), input, inputSize);
    return true;
}

std::string AudioFilter::buildEqualizerFilterString(const std::vector<EqualizerBand>& bands) {
    return "";
}