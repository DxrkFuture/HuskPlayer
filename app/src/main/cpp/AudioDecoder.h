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

    // Configure an output sample rate / format that differs from the source.
    // When set, decodePacket() will resample each frame via libswresample so
    // the caller always receives PCM at the requested rate/format.
    // Must be called after openFile().
    bool setOutputFormat(int sampleRate, int channels, AVSampleFormat fmt);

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

    // FIX: tracks whether we've sent the EOF flush packet (avcodec_send_packet with
    // nullptr) to the codec. av_read_frame() hitting EOF only means the container is
    // out of packets — the codec can still be holding buffered/delayed frames that
    // need an explicit flush + drain to retrieve. Reset on openFile()/close()/seekTo().
    bool eofSent_ = false;

    // Target output format for SWR resampling (0 = passthrough)
    int            outputSampleRate_ = 0;
    int            outputChannels_   = 0;
    AVSampleFormat outputFormat_     = AV_SAMPLE_FMT_NONE;

    bool initSwrContext();
    bool decodeFrame(AVFrame** outputFrame);
};