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

#define LOG_TAG "AudioDecoder"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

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
    streamInfo_.durationMs = (formatCtx_->duration * 1000LL) / AV_TIME_BASE;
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
            if (ret == AVERROR_EOF) {
                LOGI("End of file reached");
            } else {
                LOGE("Error reading frame: %s", av_err2str(ret));
            }
            return false;
        }

        if (packet_->stream_index != audioStreamIndex_) {
            av_packet_unref(packet_);
            continue;
        }

        LOGD("Read packet: size=%d, pts=%ld, dts=%ld",
             packet_->size, packet_->pts, packet_->dts);

        ret = avcodec_send_packet(codecCtx_, packet_);
        av_packet_unref(packet_);

        if (ret < 0) {
            LOGE("Error sending packet to decoder: %s", av_err2str(ret));
            return false;
        }

        while (ret >= 0) {
            ret = avcodec_receive_frame(codecCtx_, frame_);
            if (ret == AVERROR(EAGAIN)) {
                // Кодеку нужен ещё один пакет — выходим из внутреннего цикла,
                // продолжаем внешний (av_read_frame → avcodec_send_packet).
                break;
            }
            if (ret == AVERROR_EOF) {
                LOGD("Codec EOF: no more frames");
                return false;
            }
            if (ret < 0) {
                LOGE("Error during decoding: %s", av_err2str(ret));
                return false;
            }

            // Детальная информация о декодированном фрейме
            LOGD("Decoded frame: samples=%d, channels=%d, format=%s, pts=%ld",
                 frame_->nb_samples, frame_->ch_layout.nb_channels,
                 av_get_sample_fmt_name((AVSampleFormat)frame_->format),
                 frame_->pts);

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
            int bytes_per_sample = av_get_bytes_per_sample(codecCtx_->sample_fmt);
            size_t frameSize = bytes_per_sample * channels * frame_->nb_samples;

            LOGD("Frame details: channels=%d, bytes_per_sample=%d, frameSize=%zu",
                 channels, bytes_per_sample, frameSize);

            // ── SWR resampling path ────────────────────────────────────────────
            if (swrCtx_) {
                int outCh      = (outputChannels_ > 0) ? outputChannels_ : channels;
                int outBps     = av_get_bytes_per_sample(outputFormat_);
                // Max output samples (including any delay drained by this call)
                int64_t maxOut = av_rescale_rnd(
                        swr_get_delay(swrCtx_, codecCtx_->sample_rate) + frame_->nb_samples,
                        outputSampleRate_, codecCtx_->sample_rate, AV_ROUND_UP);

                outputBuffer.resize((size_t)(maxOut * outCh * outBps));
                uint8_t* outPtr = outputBuffer.data();

                int converted = swr_convert(swrCtx_,
                                            &outPtr, (int)maxOut,
                                            (const uint8_t**)frame_->data, frame_->nb_samples);
                if (converted < 0) {
                    LOGE("swr_convert failed: %s", av_err2str(converted));
                    av_frame_unref(frame_);
                    return false;
                }
                outputBuffer.resize((size_t)(converted * outCh * outBps));
                LOGD("SWR: %d → %d samples (%zu bytes out)", frame_->nb_samples, converted, outputBuffer.size());

            } else {
                // ── Direct copy path (no rate conversion needed) ───────────────────
                outputBuffer.resize(frameSize);

                // Копируем аудиоданные
                const int bps = av_get_bytes_per_sample(codecCtx_->sample_fmt);
                uint8_t* dst = outputBuffer.data();

                if (av_sample_fmt_is_planar(codecCtx_->sample_fmt)) {
                    LOGD("Planar format → deinterleaving (%d ch, %d bps)", channels, bps);
                    for (int i = 0; i < frame_->nb_samples; ++i) {
                        for (int ch = 0; ch < channels; ++ch) {
                            const uint8_t* src = frame_->data[ch] + i * bps;
                            std::memcpy(dst, src, bps);
                            dst += bps;
                        }
                    }
                } else {
                    LOGD("Packed format → direct copy (%zu bytes)", frameSize);
                    std::memcpy(dst, frame_->data[0], frameSize);
                }
            }

            if (frameSize >= 4) {
                int16_t* samples = (int16_t*)frame_->data[0];
                LOGD("First sample: %d", samples[0]);
            }
        } // end direct-copy path

        currentPts_ = frame_->pts;
        av_frame_unref(frame_);

        LOGD("Successfully decoded frame");
        return true;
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
    if (swrCtx_) {
        swr_free(&swrCtx_);
        swrCtx_ = nullptr;
    }

    if (!codecCtx_) return false;
    if (outputSampleRate_ <= 0 || outputFormat_ == AV_SAMPLE_FMT_NONE) return false;

    // SWR нужен всегда, если:
    // 1. разные частоты / каналы / формат
    // 2. источник planar, а целевой packed (очень частый случай для USB DAC)
    bool need_swr = (outputSampleRate_ != codecCtx_->sample_rate) ||
                    (outputChannels_   != codecCtx_->ch_layout.nb_channels) ||
                    (outputFormat_     != codecCtx_->sample_fmt) ||
                    (av_sample_fmt_is_planar(codecCtx_->sample_fmt) &&
                     !av_sample_fmt_is_planar(outputFormat_));

    if (!need_swr) {
        LOGI("No resampling needed (source matches target)");
        return true;
    }

    AVChannelLayout out_layout;
    if (outputChannels_ == 1)
        out_layout = AV_CHANNEL_LAYOUT_MONO;
    else
        out_layout = AV_CHANNEL_LAYOUT_STEREO;

    int ret = swr_alloc_set_opts2(&swrCtx_,
                                  &out_layout,         outputFormat_,     outputSampleRate_,
                                  &codecCtx_->ch_layout, codecCtx_->sample_fmt, codecCtx_->sample_rate,
                                  0, nullptr);
    if (ret < 0) {
        LOGE("swr_alloc_set_opts2 failed: %s", av_err2str(ret));
        return false;
    }

    ret = swr_init(swrCtx_);
    if (ret < 0) {
        LOGE("swr_init failed: %s", av_err2str(ret));
        swr_free(&swrCtx_);
        swrCtx_ = nullptr;
        return false;
    }

    LOGI("SWR resampler ready: %d Hz %s %dch  →  %d Hz %s %dch",
         codecCtx_->sample_rate, av_get_sample_fmt_name(codecCtx_->sample_fmt),
         codecCtx_->ch_layout.nb_channels,
         outputSampleRate_, av_get_sample_fmt_name(outputFormat_),
         outputChannels_);
    return true;
}

bool AudioDecoder::setOutputFormat(int sampleRate, int channels, AVSampleFormat fmt) {
    outputSampleRate_ = sampleRate;
    outputChannels_   = channels;
    outputFormat_     = fmt;
    // If file is already open, build the SWR context immediately.
    // If not yet open, initSwrContext() will be called lazily from openFile().
    if (codecCtx_) return initSwrContext();
    return true;
}