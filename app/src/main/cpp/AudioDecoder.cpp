#include "AudioDecoder.h"
#include <algorithm>
#include <cstring>
#include <android/log.h>

#define LOG_TAG "AudioDecoder"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

AudioDecoder::AudioDecoder() : formatCtx_(nullptr), codecCtx_(nullptr),
                               packet_(nullptr), frame_(nullptr), swrCtx_(nullptr),
                               audioStreamIndex_(-1), currentPts_(0) {}

AudioDecoder::~AudioDecoder() {
    close();
}

bool AudioDecoder::openFile(const std::string& filepath) {
    close();

    // Открываем файл
    if (avformat_open_input(&formatCtx_, filepath.c_str(), nullptr, nullptr) < 0) {
        LOGE("Cannot open file: %s", filepath.c_str());
        return false;
    }

    if (avformat_find_stream_info(formatCtx_, nullptr) < 0) {
        LOGE("Cannot find stream info");
        return false;
    }

    // Находим аудио поток
    for (unsigned int i = 0; i < formatCtx_->nb_streams; i++) {
        if (formatCtx_->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) {
            audioStreamIndex_ = i;
            break;
        }
    }

    if (audioStreamIndex_ == -1) {
        LOGE("No audio stream found");
        return false;
    }

    // Получаем кодеки
    const AVCodec* codec = avcodec_find_decoder(
            formatCtx_->streams[audioStreamIndex_]->codecpar->codec_id);
    if (!codec) {
        LOGE("Unsupported codec");
        return false;
    }

    codecCtx_ = avcodec_alloc_context3(codec);
    if (!codecCtx_) {
        LOGE("Cannot allocate codec context");
        return false;
    }

    if (avcodec_parameters_to_context(codecCtx_,
                                      formatCtx_->streams[audioStreamIndex_]->codecpar) < 0) {
        LOGE("Cannot copy codec parameters");
        return false;
    }

    if (avcodec_open2(codecCtx_, codec, nullptr) < 0) {
        LOGE("Cannot open codec");
        return false;
    }

    // Инициализируем пакет и фрейм
    packet_ = av_packet_alloc();
    frame_ = av_frame_alloc();

    if (!packet_ || !frame_) {
        LOGE("Cannot allocate packet or frame");
        return false;
    }

    // Настраиваем информацию о потоке (используем новые поля из FFmpeg)
    streamInfo_.sampleRate = codecCtx_->sample_rate;
    // Используем ch_layout вместо устаревших channels/channel_layout
    streamInfo_.channels = codecCtx_->ch_layout.nb_channels;
    if (codecCtx_->ch_layout.order == AV_CHANNEL_ORDER_NATIVE) {
        streamInfo_.channelLayout = codecCtx_->ch_layout.u.mask;
    } else {
        streamInfo_.channelLayout = 0;
    }
    streamInfo_.format = codecCtx_->sample_fmt;
    streamInfo_.durationMs = formatCtx_->duration / 1000;
    streamInfo_.bitDepth = av_get_bytes_per_sample(codecCtx_->sample_fmt) * 8;

    LOGI("File opened: %s, rate=%d, channels=%d, format=%d",
         filepath.c_str(), streamInfo_.sampleRate,
         streamInfo_.channels, streamInfo_.format);

    return true;
}

void AudioDecoder::close() {
    if (swrCtx_) {
        swr_free(&swrCtx_);
        swrCtx_ = nullptr;
    }
    if (frame_) {
        av_frame_free(&frame_);
        frame_ = nullptr;
    }
    if (packet_) {
        av_packet_free(&packet_);
        packet_ = nullptr;
    }
    if (codecCtx_) {
        avcodec_free_context(&codecCtx_);
        codecCtx_ = nullptr;
    }
    if (formatCtx_) {
        avformat_close_input(&formatCtx_);
        formatCtx_ = nullptr;
    }
    audioStreamIndex_ = -1;
    currentPts_ = 0;
}

AudioStreamInfo AudioDecoder::getStreamInfo() const {
    return streamInfo_;
}

bool AudioDecoder::decodePacket(std::vector<uint8_t>& outputBuffer) {
    int ret;

    while (true) {
        ret = av_read_frame(formatCtx_, packet_);
        if (ret < 0) {
            // Конец файла или ошибка
            return false;
        }

        if (packet_->stream_index != audioStreamIndex_) {
            av_packet_unref(packet_);
            continue;
        }

        ret = avcodec_send_packet(codecCtx_, packet_);
        av_packet_unref(packet_);

        if (ret < 0) {
            LOGE("Error sending packet to decoder");
            return false;
        }

        while (ret >= 0) {
            ret = avcodec_receive_frame(codecCtx_, frame_);
            if (ret == AVERROR(EAGAIN) || ret == AVERROR_EOF) {
                return false;
            } else if (ret < 0) {
                LOGE("Error during decoding");
                return false;
            }

            // Проверяем DSD формат
            bool isDsd = codecCtx_->codec_id == AV_CODEC_ID_DSD_LSBF ||
                         codecCtx_->codec_id == AV_CODEC_ID_DSD_MSBF ||
                         codecCtx_->codec_id == AV_CODEC_ID_DSD_LSBF_PLANAR ||
                         codecCtx_->codec_id == AV_CODEC_ID_DSD_MSBF_PLANAR;

            if (isDsd) {
                LOGE("DSD format not supported");
                av_frame_unref(frame_);
                return false;
            }

            // Для PCM форматов
            int channels = frame_->ch_layout.nb_channels;
            size_t frameSize = av_get_bytes_per_sample(codecCtx_->sample_fmt) *
                               channels * frame_->nb_samples;

            outputBuffer.resize(frameSize);

            // Копируем аудиоданные
            if (av_sample_fmt_is_planar(codecCtx_->sample_fmt)) {
                // Для planar форматов
                int bytes_per_sample = av_get_bytes_per_sample(codecCtx_->sample_fmt);
                for (int ch = 0; ch < channels; ch++) {
                    uint8_t* dst = outputBuffer.data() + ch * bytes_per_sample;
                    const uint8_t* src = frame_->data[ch];
                    for (int i = 0; i < frame_->nb_samples; i++) {
                        memcpy(dst, src, bytes_per_sample);
                        dst += channels * bytes_per_sample;
                        src += bytes_per_sample;
                    }
                }
            } else {
                // Для packed форматов
                memcpy(outputBuffer.data(), frame_->data[0], frameSize);
            }

            currentPts_ = frame_->pts;
            av_frame_unref(frame_);
            return true;
        }
    }
}

bool AudioDecoder::seekTo(int64_t positionMs) {
    if (!formatCtx_ || audioStreamIndex_ < 0) {
        return false;
    }

    int64_t target_ts = av_rescale(positionMs,
                                   formatCtx_->streams[audioStreamIndex_]->time_base.den,
                                   formatCtx_->streams[audioStreamIndex_]->time_base.num) / 1000;

    if (av_seek_frame(formatCtx_, audioStreamIndex_, target_ts, AVSEEK_FLAG_BACKWARD) < 0) {
        return false;
    }

    avcodec_flush_buffers(codecCtx_);
    return true;
}

int64_t AudioDecoder::getCurrentPosition() const {
    return currentPts_;
}

bool AudioDecoder::initSwrContext() {
    // TODO: Implement resampling if needed
    return false;
}

bool AudioDecoder::decodeFrame(AVFrame** outputFrame) {
    // TODO: Implement frame decoding
    return false;
}