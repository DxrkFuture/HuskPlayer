#pragma once
#include <string>
#include <memory>
#include <vector>
#include "config.h"

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswresample/swresample.h>
#include <libavutil/version.h>
}

struct AudioStreamInfo {
    int sampleRate;
    int channels;
    int64_t channelLayout;
    AVSampleFormat format;
    int64_t durationMs;
    int bitDepth;
};

class AudioDecoder {
public:
    AudioDecoder();
    ~AudioDecoder();

    bool openFile(const std::string& filepath);
    void close();

    AudioStreamInfo getStreamInfo() const;

    // Декодирование одного пакета
    bool decodePacket(std::vector<uint8_t>& outputBuffer);

    // Позиционирование
    bool seekTo(int64_t positionMs);

    // Получение текущей позиции
    int64_t getCurrentPosition() const;

private:
    AVFormatContext* formatCtx_ = nullptr;
    AVCodecContext* codecCtx_ = nullptr;
    int audioStreamIndex_ = -1;
    AVPacket* packet_ = nullptr;
    AVFrame* frame_ = nullptr;
    SwrContext* swrCtx_ = nullptr;

    AudioStreamInfo streamInfo_;
    int64_t currentPts_ = 0;

    bool initSwrContext();
    bool decodeFrame(AVFrame** outputFrame);
};