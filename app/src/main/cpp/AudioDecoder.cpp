#include "AudioDecoder.h"
#include <algorithm>
#include <cstring>
#include <android/log.h>

#define LOG_TAG "AudioDecoder"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
// FIX #5: LOGD закомментирован в production.
// Лог на каждый пакет/фрейм = ~43-200+ write() syscall в секунду.
// При переполнении logd-буфера блокируется на 1-5ms → периодические лаги.
// Раскомментировать только для локального дебага, никогда не коммитить включённым.
// #define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGD(...) ((void)0)

AudioDecoder::AudioDecoder() : formatCtx_(nullptr), codecCtx_(nullptr),
                               packet_(nullptr), frame_(nullptr), swrCtx_(nullptr),
                               audioStreamIndex_(-1), currentPts_(0) {}

AudioDecoder::~AudioDecoder() {
    close();
}

bool AudioDecoder::openFile(const std::string& filepath) {
    close();

    if (avformat_open_input(&formatCtx_, filepath.c_str(), nullptr, nullptr) < 0) {
        LOGE("Cannot open file: %s", filepath.c_str());
        return false;
    }

    if (avformat_find_stream_info(formatCtx_, nullptr) < 0) {
        LOGE("Cannot find stream info");
        return false;
    }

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

    packet_ = av_packet_alloc();
    frame_  = av_frame_alloc();

    if (!packet_ || !frame_) {
        LOGE("Cannot allocate packet or frame");
        return false;
    }

    streamInfo_.sampleRate = codecCtx_->sample_rate;
    streamInfo_.channels   = codecCtx_->ch_layout.nb_channels;
    if (codecCtx_->ch_layout.order == AV_CHANNEL_ORDER_NATIVE) {
        streamInfo_.channelLayout = codecCtx_->ch_layout.u.mask;
    } else {
        streamInfo_.channelLayout = 0;
    }
    streamInfo_.format     = codecCtx_->sample_fmt;
    streamInfo_.durationMs = (formatCtx_->duration * 1000LL) / AV_TIME_BASE;

    // FIX: av_get_bytes_per_sample(sample_fmt) reflects the CONTAINER FFmpeg
    // decoded into, not the file's actual encoded bit depth. There's no native
    // 24-bit sample format in FFmpeg — a 24-bit FLAC decodes into
    // AV_SAMPLE_FMT_S32 exactly the same as a genuine 32-bit source, so this
    // always reported 24-bit content as "32-bit" (visible e.g. as a wrong
    // quality badge in the library, and as bitDepth=32 in every log line).
    // codecCtx_->bits_per_raw_sample carries the true encoded depth when the
    // codec provides it (FLAC does); fall back to the container-derived value
    // for codecs that don't set it (leaves prior behavior unchanged for those).
    if (codecCtx_->bits_per_raw_sample > 0) {
        streamInfo_.bitDepth = codecCtx_->bits_per_raw_sample;
    } else {
        streamInfo_.bitDepth = av_get_bytes_per_sample(codecCtx_->sample_fmt) * 8;
    }

    LOGI("File opened: %s, rate=%d, channels=%d, format=%d, bitDepth=%d (raw=%d)",
         filepath.c_str(), streamInfo_.sampleRate,
         streamInfo_.channels, streamInfo_.format,
         streamInfo_.bitDepth, codecCtx_->bits_per_raw_sample);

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
    eofSent_ = false;
}

AudioStreamInfo AudioDecoder::getStreamInfo() const {
    return streamInfo_;
}

bool AudioDecoder::decodePacket(std::vector<uint8_t>& outputBuffer) {
    int ret;

    while (true) {
        // FIX: always try to drain a pending frame from the decoder FIRST, before
        // ever sending a new packet. This is the actual FFmpeg send_packet/
        // receive_frame contract — send_packet can legitimately return EAGAIN to
        // mean "drain me first", and the previous version of this fix (and the
        // original code) treated any negative send_packet return as fatal, which
        // would abort decoding on a condition the API considers normal.
        ret = avcodec_receive_frame(codecCtx_, frame_);

        if (ret == AVERROR_EOF) {
            LOGD("Codec EOF: fully drained");
            return false;
        }

        if (ret != 0 && ret != AVERROR(EAGAIN)) {
            LOGE("Error during decoding: %s", av_err2str(ret));
            return false;
        }

        if (ret == AVERROR(EAGAIN)) {
            // Decoder needs more input.
            if (eofSent_) {
                // Already flushed and receive_frame said EAGAIN instead of EOF —
                // shouldn't normally happen post-flush, but nothing left to feed
                // it either way. Treat as drained.
                return false;
            }

            ret = av_read_frame(formatCtx_, packet_);
            if (ret < 0) {
                if (ret != AVERROR_EOF) {
                    LOGE("Error reading frame: %s", av_err2str(ret));
                    return false;
                }

                // FIX: previously, hitting container EOF here caused an immediate
                // `return false`, discarding whatever frames the codec still had
                // buffered internally (reordering/lookahead/priming delay — real
                // for audio codecs too, not just video; amount varies by codec/
                // encoder). That silently truncated the real tail of every track.
                // Send an explicit flush (nullptr packet) instead, then loop back
                // to receive_frame to drain what's left.
                LOGI("Container EOF — flushing decoder for any buffered frames");
                int flushRet = avcodec_send_packet(codecCtx_, nullptr);
                eofSent_ = true;
                if (flushRet < 0 && flushRet != AVERROR_EOF) {
                    LOGE("Error flushing decoder: %s", av_err2str(flushRet));
                    return false;
                }
                continue;
            }

            if (packet_->stream_index != audioStreamIndex_) {
                av_packet_unref(packet_);
                continue;
            }

            // FIX #5: убран LOGD("Read packet: ...") — syscall на каждый пакет

            int sendRet = avcodec_send_packet(codecCtx_, packet_);
            av_packet_unref(packet_);

            if (sendRet < 0 && sendRet != AVERROR(EAGAIN)) {
                LOGE("Error sending packet to decoder: %s", av_err2str(sendRet));
                return false;
            }
            // sendRet == EAGAIN here would mean the decoder already has pending
            // output despite just telling us EAGAIN on receive — shouldn't happen,
            // but either way looping back to receive_frame is the correct move.
            continue;
        }

        // ret == 0: got a frame.
        // FIX #5: убраны LOGD внутри цикла (frame info, first sample, etc.)

        bool isDsd = codecCtx_->codec_id == AV_CODEC_ID_DSD_LSBF ||
                     codecCtx_->codec_id == AV_CODEC_ID_DSD_MSBF ||
                     codecCtx_->codec_id == AV_CODEC_ID_DSD_LSBF_PLANAR ||
                     codecCtx_->codec_id == AV_CODEC_ID_DSD_MSBF_PLANAR;

        if (isDsd) {
            LOGE("DSD format not supported");
            av_frame_unref(frame_);
            return false;
        }

        int    channels       = frame_->ch_layout.nb_channels;
        int    bytes_per_sample = av_get_bytes_per_sample(codecCtx_->sample_fmt);
        size_t frameSize      = (size_t)bytes_per_sample * channels * frame_->nb_samples;

        // ── SWR resampling path ──────────────────────────────────────────
        if (swrCtx_) {
            int outCh  = (outputChannels_ > 0) ? outputChannels_ : channels;
            int outBps = av_get_bytes_per_sample(outputFormat_);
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

        } else {
            // ── Direct copy path ─────────────────────────────────────────
            outputBuffer.resize(frameSize);

            const int bps = av_get_bytes_per_sample(codecCtx_->sample_fmt);
            uint8_t* dst  = outputBuffer.data();

            if (av_sample_fmt_is_planar(codecCtx_->sample_fmt)) {
                for (int i = 0; i < frame_->nb_samples; ++i) {
                    for (int ch = 0; ch < channels; ++ch) {
                        const uint8_t* src = frame_->data[ch] + i * bps;
                        std::memcpy(dst, src, bps);
                        dst += bps;
                    }
                }
            } else {
                std::memcpy(dst, frame_->data[0], frameSize);
            }
        }

        currentPts_ = frame_->pts;
        av_frame_unref(frame_);
        return true;
    }
}

bool AudioDecoder::seekTo(int64_t positionMs) {
    if (!formatCtx_ || audioStreamIndex_ < 0) {
        return false;
    }

    // FIX #9: используем av_rescale_q вместо ручного расчёта.
    // Старый код: av_rescale(ms, tb.den, tb.num) / 1000
    // Некорректен при time_base.num > 1 (некоторые форматы — APE, WavPack).
    // av_rescale_q корректно учитывает оба компонента time_base.
    AVRational ms_tb = {1, 1000};
    int64_t target_ts = av_rescale_q(positionMs, ms_tb,
                                     formatCtx_->streams[audioStreamIndex_]->time_base);

    if (av_seek_frame(formatCtx_, audioStreamIndex_, target_ts, AVSEEK_FLAG_BACKWARD) < 0) {
        return false;
    }

    avcodec_flush_buffers(codecCtx_);
    eofSent_ = false;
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
                                  &out_layout,           outputFormat_,     outputSampleRate_,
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
    if (codecCtx_) return initSwrContext();
    return true;
}