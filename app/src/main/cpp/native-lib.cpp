#include <jni.h>
#include <memory>
#include <vector>
#include <string>
#include <map>
#include <android/log.h>
#include <sys/stat.h>
#include <fstream>  // Добавьте этот заголовок
#include <cstring>  // Добавьте этот заголовок
#include <algorithm>  // Добавьте этот заголовок
#include "AudioDecoder.h"
#include "AudioOutput.h"
#include "AudioFilter.h"
#include "AudioMetadata.h"
#include "config.h"

#ifdef USE_LIBUSB
#include <libusb.h>
#endif

#define LOG_TAG "NativeAudio"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)


// Глобальные объекты для ALSA режима
std::unique_ptr<AudioDecoder> g_decoder;
std::unique_ptr<AudioOutput> g_output;
std::unique_ptr<AudioFilter> g_filter;

// Глобальные объекты для USB режима
std::map<jlong, std::unique_ptr<AudioOutput>> usbOutputs;
jlong nextUsbHandle = 1;
std::atomic<bool> g_stop_requested{false};

// Текущий путь к файлу для воспроизведения
std::string g_currentFilePath;

// ── Seek support ──────────────────────────────────────────────────────────────
// nativeSeek() устанавливает эти атомики из Kotlin-потока.
// nativeDecodeAndPlay() читает их в начале каждого пакета, выполняет seekTo,
// сбрасывает кольцевой буфер и снимает флаг — всё в decode-потоке без локов.
std::atomic<bool>    g_seek_requested{false};
std::atomic<int64_t> g_seek_position_ms{0};

// ── Pending volume ────────────────────────────────────────────────────────────
// Если setFilterVolume вызывается ДО инициализации плеера (g_filter == null),
// значение сохраняется здесь и применяется при следующем nativeInit().
std::atomic<int> g_pending_volume{100};

// ── Buffer duration ───────────────────────────────────────────────────────────
// Настраивается из Settings screen через nativeSetBufferMs().
// 0 = использовать DEFAULT_RING_BUFFER_MS (200 мс).
std::atomic<int> g_buffer_ms{0};

// FD от UsbDeviceConnection, выданный Java-слоем перед nativeInit для USB устройств
static int g_pendingUsbFd = -1;


// Получить FD от Java-слоя до вызова nativeInit — нужно для USB на Android
extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetPendingUsbFd(
        JNIEnv* env, jclass clazz, jint fd) {
    g_pendingUsbFd = (int)fd;
    LOGD("nativeSetPendingUsbFd: fd=%d", g_pendingUsbFd);
}

// НОВАЯ ФУНКЦИЯ: Получить информацию о файле из базы и декодировать для теста
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeTestDecodeFile(
        JNIEnv* env, jobject thiz,
        jstring jFilePath, jint maxSamples) {

    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) {
        LOGE("nativeTestDecodeFile: filepath is null");
        return nullptr;
    }

    LOGD("nativeTestDecodeFile: START testing decode for %s", filepath);

// Создаем декодер
    auto decoder = std::make_unique<AudioDecoder>();
    if (!decoder->openFile(filepath)) {
        LOGE("Failed to open audio file: %s", filepath);
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    LOGD("nativeTestDecodeFile: File opened successfully");

// Получаем информацию о потоке
    auto info = decoder->getStreamInfo();
    LOGD("Stream info: rate=%d, channels=%d, bits=%d, duration=%ld ms, format=%d",
         info.sampleRate, info.channels, info.bitDepth, info.durationMs, info.format);

// Подготавливаем буфер для сырых данных
    std::vector<uint8_t> rawAudioData;
    int decodedPackets = 0;
    const int maxPackets = 5; // Ограничиваем 5 пакетами для теста

    LOGD("nativeTestDecodeFile: Starting to decode packets...");

// Декодируем пакеты
    while (decodedPackets < maxPackets) {
        std::vector<uint8_t> decodedBuffer;

        LOGD("nativeTestDecodeFile: Attempting to decode packet %d", decodedPackets);

        if (!decoder->decodePacket(decodedBuffer)) {
            LOGD("End of file or decoding error after %d packets", decodedPackets);
            break;
        }

// Добавляем декодированные данные в общий буфер
        size_t oldSize = rawAudioData.size();
        rawAudioData.resize(oldSize + decodedBuffer.size());
        memcpy(rawAudioData.data() + oldSize, decodedBuffer.data(), decodedBuffer.size());

        LOGD("Decoded packet %d: %zu bytes, total: %zu bytes",
             decodedPackets, decodedBuffer.size(), rawAudioData.size());

        decodedPackets++;

// Небольшая пауза для избежания блокировки
        usleep(1000); // 1ms
    }

    LOGD("nativeTestDecodeFile: Total decoded: %zu bytes from %d packets", rawAudioData.size(), decodedPackets);

// Создаем Java byte array
    jbyteArray result = nullptr;
    if (!rawAudioData.empty()) {
        result = env->NewByteArray(rawAudioData.size());
        env->SetByteArrayRegion(result, 0, rawAudioData.size(),
                                reinterpret_cast<const jbyte*>(rawAudioData.data()));
    } else {
        LOGE("nativeTestDecodeFile: No data was decoded");
    }

// Очищаем
    decoder->close();
    env->ReleaseStringUTFChars(jFilePath, filepath);

    LOGD("nativeTestDecodeFile: END");
    return result;
}

// НОВАЯ ФУНКЦИЯ: Просто декодировать и сохранить в файл для анализа
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeDumpRawAudio(
        JNIEnv* env, jobject thiz,
        jstring jFilePath, jstring jOutputPath) {

    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    const char* outputpath = env->GetStringUTFChars(jOutputPath, nullptr);

    if (!filepath || !outputpath) {
        LOGE("nativeDumpRawAudio: invalid paths");
        if (filepath) env->ReleaseStringUTFChars(jFilePath, filepath);
        if (outputpath) env->ReleaseStringUTFChars(jOutputPath, outputpath);
        return JNI_FALSE;
    }

    LOGD("nativeDumpRawAudio: dumping %s to %s", filepath, outputpath);

// Создаем декодер
    auto decoder = std::make_unique<AudioDecoder>();
    if (!decoder->openFile(filepath)) {
        LOGE("Failed to open audio file: %s", filepath);
        env->ReleaseStringUTFChars(jFilePath, filepath);
        env->ReleaseStringUTFChars(jOutputPath, outputpath);
        return JNI_FALSE;
    }

// Получаем информацию о потоке
    auto info = decoder->getStreamInfo();

// Открываем файл для записи
    std::ofstream outFile(outputpath, std::ios::binary);
    if (!outFile.is_open()) {
        LOGE("Failed to open output file: %s", outputpath);
        decoder->close();
        env->ReleaseStringUTFChars(jFilePath, filepath);
        env->ReleaseStringUTFChars(jOutputPath, outputpath);
        return JNI_FALSE;
    }

// Записываем заголовок с информацией
    char header[256];
    snprintf(header, sizeof(header),
             "Audio File: %s\n"
             "Sample Rate: %d\n"
             "Channels: %d\n"
             "Bit Depth: %d\n"
             "Format: %d\n"
             "Duration: %ld ms\n"
             "--- RAW DATA ---\n",
             filepath, info.sampleRate, info.channels,
             info.bitDepth, info.format, info.durationMs);
    outFile.write(header, strlen(header));

// Декодируем и сохраняем данные
    int totalPackets = 0;
    size_t totalBytes = 0;

    while (totalPackets < 100) { // Ограничиваем 100 пакетами для теста
        std::vector<uint8_t> decodedBuffer;

        if (!decoder->decodePacket(decodedBuffer)) {
            LOGD("End of file after %d packets", totalPackets);
            break;
        }

// Записываем данные в файл
        outFile.write(reinterpret_cast<const char*>(decodedBuffer.data()),
                      decodedBuffer.size());

// Логируем прогресс
        if (totalPackets % 10 == 0) {
            LOGD("Dumped packet %d: %zu bytes", totalPackets, decodedBuffer.size());
        }

        totalBytes += decodedBuffer.size();
        totalPackets++;
    }

    outFile.close();
    decoder->close();

    LOGD("Dump complete: %d packets, %zu bytes to %s",
         totalPackets, totalBytes, outputpath);

    env->ReleaseStringUTFChars(jFilePath, filepath);
    env->ReleaseStringUTFChars(jOutputPath, outputpath);

    return JNI_TRUE;
}

// НОВАЯ ФУНКЦИЯ: Получить информацию о файле через декодер
extern "C" JNIEXPORT jobject JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetFileInfo(
        JNIEnv* env, jobject thiz, jstring jFilePath) {

    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) {
        LOGE("nativeGetFileInfo: filepath is null");
        return nullptr;
    }

    LOGD("nativeGetFileInfo: getting info for %s", filepath);

// Создаем декодер
    auto decoder = std::make_unique<AudioDecoder>();
    if (!decoder->openFile(filepath)) {
        LOGE("Failed to open audio file: %s", filepath);
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

// Получаем информацию о потоке
    auto info = decoder->getStreamInfo();

// Создаем Java объект HashMap для результата
    jclass hashMapClass = env->FindClass("java/util/HashMap");
    if (!hashMapClass) {
        LOGE("HashMap class not found");
        decoder->close();
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    jmethodID hashMapInit = env->GetMethodID(hashMapClass, "<init>", "()V");
    jmethodID hashMapPut = env->GetMethodID(hashMapClass, "put",
                                            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");

    if (!hashMapInit || !hashMapPut) {
        LOGE("HashMap methods not found");
        decoder->close();
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    jobject hashMap = env->NewObject(hashMapClass, hashMapInit);

// Функция для добавления данных
    auto putString = [&](const char* key, const char* value) {
        jstring jKey = env->NewStringUTF(key);
        jstring jValue = env->NewStringUTF(value);
        env->CallObjectMethod(hashMap, hashMapPut, jKey, jValue);
        env->DeleteLocalRef(jKey);
        env->DeleteLocalRef(jValue);
    };

    auto putInt = [&](const char* key, int value) {
        jstring jKey = env->NewStringUTF(key);
        jclass integerClass = env->FindClass("java/lang/Integer");
        if (integerClass) {
            jmethodID intInit = env->GetMethodID(integerClass, "<init>", "(I)V");
            if (intInit) {
                jobject intValue = env->NewObject(integerClass, intInit, value);
                env->CallObjectMethod(hashMap, hashMapPut, jKey, intValue);
                env->DeleteLocalRef(intValue);
            }
            env->DeleteLocalRef(integerClass);
        }
        env->DeleteLocalRef(jKey);
    };

    auto putLong = [&](const char* key, int64_t value) {
        jstring jKey = env->NewStringUTF(key);
        jclass longClass = env->FindClass("java/lang/Long");
        if (longClass) {
            jmethodID longInit = env->GetMethodID(longClass, "<init>", "(J)V");
            if (longInit) {
                jobject longValue = env->NewObject(longClass, longInit, (jlong)value);
                env->CallObjectMethod(hashMap, hashMapPut, jKey, longValue);
                env->DeleteLocalRef(longValue);
            }
            env->DeleteLocalRef(longClass);
        }
        env->DeleteLocalRef(jKey);
    };

// Добавляем информацию о потоке
    putInt("sampleRate", info.sampleRate);
    putInt("channels", info.channels);
    putLong("channelLayout", info.channelLayout);
    putInt("format", info.format);
    putLong("durationMs", info.durationMs);
    putInt("bitDepth", info.bitDepth);

// Тест: декодируем один пакет и добавляем информацию о нем
    std::vector<uint8_t> testBuffer;
    if (decoder->decodePacket(testBuffer)) {
        putInt("testPacketSize", (int)testBuffer.size());

// Логируем информацию о тестовом пакете
        LOGD("Test packet decoded: %zu bytes", testBuffer.size());

        if (testBuffer.size() > 0) {
// Логируем первые 32 байта в hex
            char hexBuffer[100];
            int offset = 0;
            for (int i = 0; i < std::min(32, (int)testBuffer.size()); i++) {
                offset += sprintf(hexBuffer + offset, "%02x ", testBuffer[i]);
                if ((i + 1) % 16 == 0) {
                    LOGD("Bytes %d-%d: %s", i-15, i, hexBuffer);
                    offset = 0;
                }
            }
            if (offset > 0) {
                LOGD("Bytes: %s", hexBuffer);
            }

// Если это 16-bit PCM, логируем первые 8 сэмплов
            if (info.bitDepth == 16 && testBuffer.size() >= 16) {
                int16_t* samples = (int16_t*)testBuffer.data();
                LOGD("First 8 samples (16-bit):");
                for (int i = 0; i < std::min(8, (int)testBuffer.size()/2); i++) {
                    LOGD("  Sample %d: %d (0x%04x)", i, samples[i], samples[i]);
                }
            }
        }
    }

    decoder->close();
    env->ReleaseStringUTFChars(jFilePath, filepath);

    LOGD("nativeGetFileInfo: completed for %s", filepath);
    return hashMap;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeInit(
        JNIEnv* env, jobject thiz,
        jstring jFilePath, jstring jDevice,
        jint sampleRate, jint channels, jint bitDepth) {

// ── ВСЕГДА сбрасываем флаг остановки при новой инициализации ─────────────
// Без этого, если cleanup не был вызван между stop и init,
// nativeDecodeAndPlay немедленно вернёт -4 и воспроизведение встанет.
    g_stop_requested.store(false, std::memory_order_relaxed);

    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    const char* device = env->GetStringUTFChars(jDevice, nullptr);

    LOGD("nativeInit: file=%s, device=%s, rate=%d, ch=%d, bits=%d",
         filepath, device, sampleRate, channels, bitDepth);

// Сохраняем путь к файлу
    g_currentFilePath = filepath;

// Создаем декодер
    g_decoder = std::make_unique<AudioDecoder>();
    if (!g_decoder->openFile(filepath)) {
        LOGE("Failed to open audio file: %s", filepath);
        env->ReleaseStringUTFChars(jFilePath, filepath);
        env->ReleaseStringUTFChars(jDevice, device);
        return JNI_FALSE;
    }

// Получаем информацию о потоке
    auto info = g_decoder->getStreamInfo();
    LOGD("Audio stream info: rate=%d, channels=%d, bits=%d, duration=%ld",
         info.sampleRate, info.channels, info.bitDepth, info.durationMs);

// Настройки вывода
    AudioOutputConfig outputConfig;

// Проверяем, USB ли это устройство
    std::string deviceStr(device);
    if (deviceStr.find("usb_") == 0) {
// USB режим
        outputConfig.mode = OutputMode::MODE_LIBUSB;

// Парсим VID и PID из строки device (формат: "usb_vid_pid")
        unsigned int vid = 0, pid = 0;
        if (sscanf(device, "usb_%x_%x", &vid, &pid) == 2) {
            outputConfig.usbParams.vid = static_cast<int>(vid);
            outputConfig.usbParams.pid = static_cast<int>(pid);
            LOGD("USB device VID=0x%04X, PID=0x%04X", vid, pid);
        } else {
            outputConfig.usbParams.vid = 0x1234;
            outputConfig.usbParams.pid = 0x5678;
            LOGD("Using default USB VID/PID");
        }

// Используем FD от Java UsbDeviceConnection (выдан через nativeSetPendingUsbFd).
// fd нужен только при первом открытии libusb. При повторном запуске после
// stopTransfers() openLibUsb() переиспользует живой context/driver без fd.
        if (g_pendingUsbFd > 0) {
            outputConfig.usbParams.fd = g_pendingUsbFd;
            outputConfig.usbParams.useAndroidFd = true;
            LOGD("Using Android USB fd=%d", g_pendingUsbFd);
            g_pendingUsbFd = -1; // сбрасываем после использования
        } else {
            if (!g_output) {
                // First-time open with no fd. libusb_wrap_sys_device() needs the fd
                // that Android's UsbManager.openDevice() gave us. Without it the
                // driver would fall back to libusb_open_device_with_vid_pid() which
                // scans /dev/bus/usb — SELinux blocks that for untrusted_app.
                // The caller must call nativeSetPendingUsbFd(conn.getFileDescriptor())
                // before nativeInit().
                LOGE("nativeInit: USB mode, no pending fd, and no existing AudioOutput. "
                     "Call nativeSetPendingUsbFd() with UsbDeviceConnection.getFileDescriptor() first.");
                env->ReleaseStringUTFChars(jFilePath, filepath);
                env->ReleaseStringUTFChars(jDevice, device);
                return JNI_FALSE;
            }
            // fd not provided — AudioOutput already holds a live libusb context
            // from a previous open() (pause/resume path). Safe to reuse.
            LOGD("No pending USB fd — reusing existing AudioOutput (libusb context alive)");
        }
    } else {
// ALSA режим (запасной вариант)
        outputConfig.mode = OutputMode::MODE_TINYALSA;
    }

    outputConfig.deviceName = device;
    outputConfig.sampleRate = (sampleRate > 0) ? sampleRate : info.sampleRate;
    outputConfig.channels = (channels > 0) ? channels : info.channels;
    outputConfig.bitsPerSample = (bitDepth > 0) ? bitDepth : info.bitDepth;
// Передаём размер буфера из настроек (0 = использовать DEFAULT_RING_BUFFER_MS)
    outputConfig.bufferMs = g_buffer_ms.load(std::memory_order_relaxed);

// Переиспользуем g_output если он уже существует (после stopTransfers).
// Это сохраняет libusb context и device handle живыми.
// Если g_output null (первый запуск или после nativeCleanup) — создаём новый.
    if (!g_output) {
        g_output = std::make_unique<AudioOutput>();
        LOGD("nativeInit: created new AudioOutput");
    } else {
        LOGD("nativeInit: reusing existing AudioOutput (libusb context alive)");
    }

    if (!g_output->open(outputConfig)) {
        LOGE("Failed to open audio output");
        g_decoder->close();
        env->ReleaseStringUTFChars(jFilePath, filepath);
        env->ReleaseStringUTFChars(jDevice, device);
        return JNI_FALSE;
    }

// Создаём фильтр СНАЧАЛА ────────────────────────────────────────────────
    g_filter = std::make_unique<AudioFilter>();
    if (!g_filter->init(info.sampleRate, info.channels, info.format)) {
        LOGD("Filter initialization failed, continuing without filter");
        g_filter.reset();
    }

// Применяем ожидающий уровень громкости (мог быть установлен до init)
    if (g_filter) {
        g_filter->setVolume(g_pending_volume.load(std::memory_order_relaxed));
    }

// ── Потом определяем реальный формат ЦАП и настраиваем SWR + rawFormat ────
    {
        const UsbAudioFormat* actualFmt = g_output->getActualFormat();
        if (actualFmt) {
// 1. Настраиваем rawFormat для AudioFilter (громкость в правильном формате)
            if (g_filter) {
                RawSampleFormat rawFmt = RawSampleFormat::UNKNOWN;
                switch (actualFmt->format_type) {
                    case UsbAudioFormatType::PCM_S16_LE:  rawFmt = RawSampleFormat::S16_LE;  break;
                    case UsbAudioFormatType::PCM_S24_3LE: rawFmt = RawSampleFormat::S24_3LE; break;
                    case UsbAudioFormatType::PCM_S24_LE:  rawFmt = RawSampleFormat::S24_LE;  break;
                    case UsbAudioFormatType::PCM_S32_LE:  rawFmt = RawSampleFormat::S32_LE;  break;
                    default: break;
                }
                if (rawFmt != RawSampleFormat::UNKNOWN) {
                    g_filter->setRawFormat(rawFmt);
                    LOGI("Filter raw format set to %d", (int)rawFmt);
                }
            }

// 2. Настраиваем SWR в декодере если частота/битность ЦАП отличается от файла
//    БЕЗ этого аудио играет с неправильной скоростью (ускорение/замедление).
            int dacRate    = actualFmt->sample_rate;
            int dacCh      = info.channels;   // каналы не меняем
            AVSampleFormat dacFmt = AV_SAMPLE_FMT_NONE;
            switch (actualFmt->format_type) {
                case UsbAudioFormatType::PCM_S16_LE:
                    dacFmt = AV_SAMPLE_FMT_S16; break;
                case UsbAudioFormatType::PCM_S24_3LE:
                case UsbAudioFormatType::PCM_S24_LE:
                case UsbAudioFormatType::PCM_S32_LE:
                    dacFmt = AV_SAMPLE_FMT_S32; break;
                default:
                    dacFmt = info.format; break;
            }

            bool needsResample = (dacRate != info.sampleRate) ||
                                 (dacFmt  != info.format);
            if (needsResample && dacFmt != AV_SAMPLE_FMT_NONE) {
                if (!g_decoder->setOutputFormat(dacRate, dacCh, dacFmt)) {
                    LOGE("setOutputFormat failed — audio will play at wrong speed!");
                } else {
                    LOGI("SWR configured: file %d Hz %s → DAC %d Hz %s",
                         info.sampleRate, av_get_sample_fmt_name(info.format),
                         dacRate,         av_get_sample_fmt_name(dacFmt));
                }
            }
        }
    }

    env->ReleaseStringUTFChars(jFilePath, filepath);
    env->ReleaseStringUTFChars(jDevice, device);

    LOGD("Native audio player initialized successfully");
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeDecodeAndPlay(
        JNIEnv* env, jobject thiz, jint bufferSize) {

    if (!g_decoder || !g_output) {
        LOGE("Player not initialized");
        return -1;
    }

    if (g_stop_requested.load(std::memory_order_relaxed)) {
        return -4;  // Стоп запрошен
    }

// ── Seek: выполняем в decode-потоке, сбрасываем кольцевой буфер ──────────
// nativeSeek() устанавливает флаг из Kotlin-потока.
// Здесь (в decode-потоке, между пакетами) мы безопасно выполняем seek.
    if (g_seek_requested.load(std::memory_order_acquire)) {
        int64_t seekMs = g_seek_position_ms.load(std::memory_order_relaxed);
        g_seek_requested.store(false, std::memory_order_release);  // снимаем флаг ДО seekTo

        if (g_decoder->seekTo(seekMs)) {
// Сбрасываем кольцевой буфер чтобы не воспроизводились стые данные
            if (g_output && g_output->isOpen()) {
// Доступ к ring_buf_.flush через flush_ring_buffer()
                auto* usbDrv = g_output->getUsbDriver();
                if (usbDrv) usbDrv->flush_ring_buffer();
            }
            LOGD("Seek to %ld ms complete, ring buffer flushed", seekMs);
        } else {
            LOGE("Seek to %ld ms failed", seekMs);
        }
        return 0;  // возвращаем 0 — не конец файла, просто seeked
    }

// Decode one FFmpeg frame
    std::vector<uint8_t> decodedBuffer;
    if (!g_decoder->decodePacket(decodedBuffer)) {
        LOGD("End of file or decoding error");
        return -2;
    }

// Apply filters if present
    std::vector<uint8_t> filteredBuffer;
    if (g_filter) {
        if (!g_filter->process(decodedBuffer.data(), decodedBuffer.size(), filteredBuffer)) {
            filteredBuffer = std::move(decodedBuffer);
        }
    } else {
        filteredBuffer = std::move(decodedBuffer);
    }

// write() is now blocking — it returns only after all bytes fit in the ring
// buffer, or -1 if the driver was stopped.  No pending-data logic needed.
    ssize_t written = g_output->write(filteredBuffer.data(), filteredBuffer.size());
    if (written < 0) {
        // Driver was stopped (e.g. stopPlayback() called from Kotlin)
        return -4;
    }

    return 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSeek(
        JNIEnv* env, jobject thiz, jlong positionMs) {

    if (!g_decoder) {
        LOGE("Decoder not initialized");
        return JNI_FALSE;
    }

    LOGD("Seek requested: %ld ms", positionMs);

    if (g_output && g_output->isOpen()) {
        // Воспроизведение активно — устанавливаем атомарный флаг.
        // decode-поток выполнит seekTo + flush ring buffer между пакетами
        // (в nativeDecodeAndPlay), что гарантирует thread-safety без локов.
        g_seek_position_ms.store(positionMs, std::memory_order_relaxed);
        g_seek_requested.store(true, std::memory_order_release);
    } else {
        // Воспроизведение не активно — seekTo безопасно вызвать напрямую
        bool ok = g_decoder->seekTo(positionMs);
        return ok ? JNI_TRUE : JNI_FALSE;
    }

    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeFlushRingBuffer(
        JNIEnv* env, jobject thiz) {

    if (g_output && g_output->getUsbDriver()) {
        g_output->getUsbDriver()->flush_ring_buffer();
        LOGD("nativeFlushRingBuffer: ring buffer flushed successfully");
    } else {
        LOGD("nativeFlushRingBuffer: no active g_output or USB driver");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeResetFade(
        JNIEnv* env, jobject thiz) {

    if (g_output && g_output->getUsbDriver()) {
        auto* driver = g_output->getUsbDriver();
        driver->fade_in_remaining_.store(0, std::memory_order_relaxed);
        driver->fade_in_total_.store(0, std::memory_order_relaxed);
        driver->fade_out_remaining_.store(0, std::memory_order_relaxed);
        driver->fade_out_total_.store(0, std::memory_order_relaxed);
        driver->flush_ring_buffer();
        LOGD("nativeResetFade: fade and ring buffer reset");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeStop(
        JNIEnv* env, jobject thiz) {

    LOGD("nativeStop: stopping ISO transfers (libusb context and fd kept alive)");
    g_stop_requested.store(true, std::memory_order_relaxed);

// stopTransfers() = только join transfer thread.
// НЕ вызываем close() / libusb_exit() — Android выдал fd один раз,
// повторно его получить без root нельзя.
    if (g_output) {
        g_output->stopTransfers();
        LOGD("nativeStop: transfers stopped");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeCleanup(
        JNIEnv* env, jobject thiz) {

    LOGD("nativeCleanup: releasing all resources (including libusb context)");

    g_stop_requested.store(false, std::memory_order_relaxed);

// close() вызывает полный closeLibUsb() + libusb_exit().
// Вызывается только при смене устройства или выходе из приложения —
// не при обычной паузе (там stopTransfers()).
    if (g_output) {
        if (g_output->isOpen()) g_output->close();
        g_output.reset();  // при следующем nativeInit() создастся заново с новым fd
    }

    if (g_decoder) {
        g_decoder->close();
        g_decoder.reset();
    }

    if (g_filter) {
        g_filter.reset();
    }

    g_currentFilePath.clear();
    LOGD("nativeCleanup: done");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetVolume(
        JNIEnv* env, jobject thiz, jstring jDevice, jint volumePercent) {

    const char* device = env->GetStringUTFChars(jDevice, nullptr);

    LOGD("nativeSetVolume: device=%s, volume=%d%%", device, volumePercent);

    bool result = false;

    if (g_output && g_output->isOpen()) {
        // Используем общий метод setVolume
        result = g_output->setVolume(std::string(device), volumePercent);
    }

// Также проверяем USB устройства
    std::string deviceStr(device);
    if (deviceStr.find("usb_") == 0) {
        // Для USB устройств, которые уже открыты
        for (const auto& [handle, output] : usbOutputs) {
            if (output && output->isOpen()) {
                result = output->setVolume(std::string(device), volumePercent);
                break;
            }
        }
    }

    env->ReleaseStringUTFChars(jDevice, device);
    return result ? JNI_TRUE : JNI_FALSE;
}


// USB функции
extern "C" JNIEXPORT jlong JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeOpenUsbDevice(
        JNIEnv* env, jobject thiz,
        jint vid, jint pid, jint fd,
        jint busNumber, jint deviceAddress,
        jint sampleRate, jint channels, jint bitDepth) {

    LOGD("Opening USB device: VID=0x%04X, PID=0x%04X, fd=%d", vid, pid, fd);

    AudioOutputConfig config;
    config.mode = OutputMode::MODE_LIBUSB;
    config.sampleRate = sampleRate;
    config.channels = channels;
    config.bitsPerSample = bitDepth;
    config.deviceName = "usb_audio";

    config.usbParams.vid = vid;
    config.usbParams.pid = pid;
    config.usbParams.fd = fd;
    config.usbParams.busNumber = busNumber;
    config.usbParams.deviceAddress = deviceAddress;
    config.usbParams.useAndroidFd = (fd > 0);

    auto output = std::make_unique<AudioOutput>();
    if (output->open(config)) {
        jlong handle = nextUsbHandle++;
        usbOutputs[handle] = std::move(output);
        LOGD("USB device opened successfully, handle=%ld", handle);
        return handle;
    }

    LOGE("Failed to open USB device");
    return 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeWriteUsbAudio(
        JNIEnv* env, jobject thiz,
        jlong handle, jbyteArray audioData, jint size) {

    auto it = usbOutputs.find(handle);
    if (it == usbOutputs.end() || !it->second) {
        LOGE("Invalid USB handle: %ld", handle);
        return JNI_FALSE;
    }

    jbyte* data = env->GetByteArrayElements(audioData, nullptr);
    ssize_t written = it->second->write(reinterpret_cast<uint8_t*>(data), size);
    env->ReleaseByteArrayElements(audioData, data, 0);

    return (written == size) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeCloseUsbDevice(
        JNIEnv* env, jobject thiz, jlong handle) {

    auto it = usbOutputs.find(handle);
    if (it != usbOutputs.end()) {
        LOGD("Closing USB device handle: %ld", handle);
        it->second->close();
        usbOutputs.erase(it);
    } else {
        LOGE("USB handle not found: %ld", handle);
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetUsbSupportedFormats(
        JNIEnv* env, jobject thiz, jlong handle) {

    auto it = usbOutputs.find(handle);
    if (it == usbOutputs.end() || !it->second) {
        return nullptr;
    }

// Возвращаем пустой массив (можно расширить для реальных форматов)
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) {
        return nullptr;
    }

// Создаем массив с одним элементом
    jobjectArray result = env->NewObjectArray(1, stringClass, nullptr);

// Добавляем дефолтный формат
    jstring format = env->NewStringUTF("S16_LE");
    env->SetObjectArrayElement(result, 0, format);
    env->DeleteLocalRef(format);

    return result;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetMetadata(
        JNIEnv* env, jobject thiz, jstring jFilePath) {
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) {
        LOGE("nativeGetMetadata: filepath is null");
        return nullptr;
    }

    LOGD("nativeGetMetadata: scanning %s", filepath);

// Проверяем существование файла и его размер
    struct stat fileStat;
    if (stat(filepath, &fileStat) != 0) {
        LOGE("File does not exist: %s", filepath);
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    if (fileStat.st_size == 0) {
        LOGE("File is empty: %s", filepath);
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

// Устанавливаем таймаут для FFmpeg операций
    av_log_set_level(AV_LOG_ERROR);

// Сканируем файл
    AudioMetadataScanner scanner;
    AudioMetadataNative metadata;

    try {
        metadata = scanner.scanFile(filepath);
    } catch (const std::exception& e) {
        LOGE("Exception during metadata scan: %s", e.what());
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    } catch (...) {
        LOGE("Unknown exception during metadata scan");
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    env->ReleaseStringUTFChars(jFilePath, filepath);

// Создаем Java объект HashMap
    jclass hashMapClass = env->FindClass("java/util/HashMap");
    if (!hashMapClass) {
        LOGE("HashMap class not found");
        return nullptr;
    }

    jmethodID hashMapInit = env->GetMethodID(hashMapClass, "<init>", "()V");
    if (!hashMapInit) {
        LOGE("HashMap constructor not found");
        return nullptr;
    }

    jobject hashMap = env->NewObject(hashMapClass, hashMapInit);
    if (!hashMap) {
        LOGE("Failed to create HashMap");
        return nullptr;
    }

    jmethodID hashMapPut = env->GetMethodID(hashMapClass, "put",
                                            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
    if (!hashMapPut) {
        LOGE("HashMap.put method not found");
        return nullptr;
    }

// Функция для добавления строк
    auto putString = [&](const char* key, const std::string& value) {
        if (!value.empty()) {
            jstring jKey = env->NewStringUTF(key);
            jstring jValue = env->NewStringUTF(value.c_str());
            env->CallObjectMethod(hashMap, hashMapPut, jKey, jValue);
            env->DeleteLocalRef(jKey);
            env->DeleteLocalRef(jValue);
        }
    };

// Функция для добавления чисел
    auto putLong = [&](const char* key, int64_t value) {
        jstring jKey = env->NewStringUTF(key);
        jclass longClass = env->FindClass("java/lang/Long");
        if (longClass) {
            jmethodID longInit = env->GetMethodID(longClass, "<init>", "(J)V");
            if (longInit) {
                jobject longValue = env->NewObject(longClass, longInit, (jlong)value);
                env->CallObjectMethod(hashMap, hashMapPut, jKey, longValue);
                env->DeleteLocalRef(longValue);
            }
            env->DeleteLocalRef(longClass);
        }
        env->DeleteLocalRef(jKey);
    };

    auto putInt = [&](const char* key, int value) {
        jstring jKey = env->NewStringUTF(key);
        jclass integerClass = env->FindClass("java/lang/Integer");
        if (integerClass) {
            jmethodID intInit = env->GetMethodID(integerClass, "<init>", "(I)V");
            if (intInit) {
                jobject intValue = env->NewObject(integerClass, intInit, (jint)value);
                env->CallObjectMethod(hashMap, hashMapPut, jKey, intValue);
                env->DeleteLocalRef(intValue);
            }
            env->DeleteLocalRef(integerClass);
        }
        env->DeleteLocalRef(jKey);
    };

// Получаем имя файла без расширения для использования по умолчанию
    std::string filename = filepath;
    size_t lastSlash = filename.find_last_of("/\\");
    std::string nameOnly = (lastSlash != std::string::npos) ?
                           filename.substr(lastSlash + 1) : filename;
    size_t lastDot = nameOnly.find_last_of('.');
    if (lastDot != std::string::npos) {
        nameOnly = nameOnly.substr(0, lastDot);
    }

// Добавляем основные метаданны с проверками
    putString("path", metadata.path);
    putString("title", !metadata.title.empty() ? metadata.title : nameOnly);
    putString("artist", !metadata.artist.empty() ? metadata.artist : "Unknown Artist");
    putString("album", !metadata.album.empty() ? metadata.album : "Unknown Album");
    putString("genre", metadata.genre);
    putString("comment", metadata.comment);
    putString("composer", metadata.composer);
    putString("year", metadata.year);
    putString("track", metadata.track);
    putString("disc", metadata.disc);

// Техническая информация
    putInt("sampleRate", metadata.sampleRate);
    putInt("channels", metadata.channels);
    putInt("bitDepth", metadata.bitDepth);
    putLong("durationMs", metadata.durationMs);
    putLong("bitRate", metadata.bitRate);
    putString("codec", metadata.codec);
    putString("format", metadata.format);

    putString("album_artist", metadata.album_artist);
    putString("isrc", metadata.isrc);
    putString("encoder", metadata.encoder);
    putString("mood", metadata.mood);
    putString("lyrics", metadata.lyrics);
    putLong("fileSize", metadata.fileSize);

// Информация об обложке
    if (!metadata.coverData.empty()) {
        jbyteArray coverArray = env->NewByteArray(metadata.coverData.size());
        env->SetByteArrayRegion(coverArray, 0, metadata.coverData.size(),
                                reinterpret_cast<const jbyte*>(metadata.coverData.data()));

        jstring jKey = env->NewStringUTF("coverData");
        env->CallObjectMethod(hashMap, hashMapPut, jKey, coverArray);
        env->DeleteLocalRef(jKey);
        env->DeleteLocalRef(coverArray);

        putString("coverMimeType", metadata.coverMimeType);
        putInt("coverWidth", metadata.coverWidth);
        putInt("coverHeight", metadata.coverHeight);
    }

// Время последнего изменения файла
    putLong("lastModified", metadata.lastModified);

// Добавляем дополнительные теги
    for (const auto& tag : metadata.extraTags) {
        putString(tag.first.c_str(), tag.second);
    }

    LOGD("nativeGetMetadata: completed for %s", metadata.path.c_str());
    return hashMap;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetCoverArt(
        JNIEnv* env, jobject thiz, jstring jFilePath) {
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);

    AudioMetadataScanner scanner;
// Используем новый метод, который сначала пробует TagLib, потом FFmpeg
    std::vector<uint8_t> coverData = scanner.extractCover(filepath);

    env->ReleaseStringUTFChars(jFilePath, filepath);

    if (coverData.empty()) {
        return nullptr;
    }

    jbyteArray result = env->NewByteArray(coverData.size());
    env->SetByteArrayRegion(result, 0, coverData.size(),
                            reinterpret_cast<const jbyte*>(coverData.data()));

    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeHasCoverArt(
        JNIEnv* env, jobject thiz, jstring jFilePath) {
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);

    AudioMetadataScanner scanner;
    std::vector<uint8_t> coverData = scanner.extractCover(filepath);

    env->ReleaseStringUTFChars(jFilePath, filepath);

    return coverData.empty() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetUsbVolume(
        JNIEnv* env, jobject thiz,
        jlong handle, jstring jControlName, jstring jChannel, jint volumePercent) {

    auto it = usbOutputs.find(handle);
    if (it == usbOutputs.end() || !it->second) {
        LOGE("Invalid USB handle: %ld", handle);
        return JNI_FALSE;
    }

    const char* controlName = env->GetStringUTFChars(jControlName, nullptr);
    const char* channel = env->GetStringUTFChars(jChannel, nullptr);

    LOGD("Setting USB volume: control=%s, channel=%s, volume=%d%%",
         controlName, channel, volumePercent);

// Преобразуем проценты в 16-битное значение (0-65535)
    uint16_t volumeValue = (volumePercent * 65535) / 100;

// Определяем параметры control transfer на основе имени контрола и канала
    uint8_t requestType = 0x21; // Host to device, interface
    uint8_t request = 0x01;     // SET_CUR
    uint16_t value = 0x0200;    // CS_AUDIO_VOLUME (по умолчанию)
    uint16_t index = 0x0100;    // Interface 1, Terminal 0 (по умолчанию)

// Настройка параметров в зависимости от контрола
    if (strcmp(controlName, "Master") == 0) {
        if (strcmp(channel, "Left") == 0) {
            value = 0x0202; // Left channel
        } else if (strcmp(channel, "Right") == 0) {
            value = 0x0203; // Right channel
        } else {
            value = 0x0201; // Master channel
        }
    } else if (strcmp(controlName, "Headphone") == 0) {
        index = 0x0200; // Interface 2
        if (strcmp(channel, "Left") == 0) {
            value = 0x0202;
        } else if (strcmp(channel, "Right") == 0) {
            value = 0x0203;
        } else {
            value = 0x0201;
        }
    } else if (strcmp(controlName, "Speaker") == 0) {
        index = 0x0300; // Interface 3
        value = 0x0201; // Master channel
    }

// Подготавливаем данные (little-endian)
    uint8_t data[2];
    data[0] = volumeValue & 0xFF;        // LSB
    data[1] = (volumeValue >> 8) & 0xFF; // MSB

// Отправляем control transfer
    int ret = libusb_control_transfer(
            it->second->getUsbHandle(),
            requestType,
            request,
            value,
            index,
            data,
            sizeof(data),
            1000 // timeout ms
    );

    env->ReleaseStringUTFChars(jControlName, controlName);
    env->ReleaseStringUTFChars(jChannel, channel);

    if (ret == sizeof(data)) {
        LOGD("USB volume set successfully");
        return JNI_TRUE;
    } else {
        LOGE("Failed to set USB volume: ret=%d", ret);
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetUsbVolume(
        JNIEnv* env, jobject thiz,
        jlong handle, jstring jControlName, jstring jChannel) {

    auto it = usbOutputs.find(handle);
    if (it == usbOutputs.end() || !it->second) {
        LOGE("Invalid USB handle: %ld", handle);
        return 0;
    }

    const char* controlName = env->GetStringUTFChars(jControlName, nullptr);
    const char* channel = env->GetStringUTFChars(jChannel, nullptr);

// Определяем параметры для GET_CUR запроса
    uint8_t requestType = 0xA1; // Device to host, interface
    uint8_t request = 0x81;     // GET_CUR
    uint16_t value = 0x0200;    // CS_AUDIO_VOLUME
    uint16_t index = 0x0100;    // Interface 1, Terminal 0

// Аналогично настраиваем параметры как в nativeSetUsbVolume
    if (strcmp(controlName, "Master") == 0) {
        if (strcmp(channel, "Left") == 0) {
            value = 0x0202;
        } else if (strcmp(channel, "Right") == 0) {
            value = 0x0203;
        } else {
            value = 0x0201;
        }
    } else if (strcmp(controlName, "Headphone") == 0) {
        index = 0x0200;
        if (strcmp(channel, "Left") == 0) {
            value = 0x0202;
        } else if (strcmp(channel, "Right") == 0) {
            value = 0x0203;
        } else {
            value = 0x0201;
        }
    } else if (strcmp(controlName, "Speaker") == 0) {
        index = 0x0300;
        value = 0x0201;
    }

    uint8_t data[2];
    int ret = libusb_control_transfer(
            it->second->getUsbHandle(),
            requestType,
            request,
            value,
            index,
            data,
            sizeof(data),
            1000
    );

    env->ReleaseStringUTFChars(jControlName, controlName);
    env->ReleaseStringUTFChars(jChannel, channel);

    if (ret == sizeof(data)) {
// Преобразуем 16-битное значение в проценты
        uint16_t volumeValue = data[0] | (data[1] << 8);
        int volumePercent = (volumeValue * 100) / 65535;
        LOGD("Got USB volume: %d%%", volumePercent);
        return volumePercent;
    } else {
        LOGE("Failed to get USB volume: ret=%d", ret);
        return 50; // Возвращаем значение по умолчанию
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetUsbVolumeChannels(
        JNIEnv* env, jobject thiz, jlong handle) {

    auto it = usbOutputs.find(handle);
    if (it == usbOutputs.end() || !it->second) {
        LOGE("Invalid USB handle: %ld", handle);
        return nullptr;
    }

    libusb_device_handle* usbHandle = it->second->getUsbHandle();
    if (!usbHandle) {
        LOGE("nativeGetUsbVolumeChannels: null USB handle");
        return nullptr;
    }

// ── Helper: query a single volume channel via GET_CUR ────────────────────
// Returns 0-100 percent, or -1 on error.
    auto queryVolumeChannel = [&](uint16_t wValue, uint16_t wIndex) -> int {
        uint8_t data[2] = {0, 0};
        int r = libusb_control_transfer(usbHandle,
                                        0xA1,        // Device→Host, Class, Interface
                                        UAC1_GET_CUR,
                                        wValue, wIndex,
                                        data, sizeof(data), 1000);
        if (r != 2) return -1;
        uint16_t vol = (uint16_t)(data[0] | (data[1] << 8));
        return (int)((vol * 100) / 65535);
    };

// ── Build result HashMap ──────────────────────────────────────────────────
    jclass hashMapClass = env->FindClass("java/util/HashMap");
    jmethodID hashMapInit = env->GetMethodID(hashMapClass, "<init>", "()V");
    jmethodID hashMapPut  = env->GetMethodID(hashMapClass, "put",
                                             "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
    jobject result = env->NewObject(hashMapClass, hashMapInit);

    jclass intClass    = env->FindClass("java/lang/Integer");
    jmethodID intInit  = env->GetMethodID(intClass, "<init>", "(I)V");

    jclass innerMapClass = env->FindClass("java/util/HashMap");
    jmethodID innerInit  = env->GetMethodID(innerMapClass, "<init>", "()V");

// Master channels: wValue = 0x0202/0x0203, wIndex = 0x0100
    struct { const char* name; uint16_t wValue; } channels[] = {
            {"Left",  0x0202},
            {"Right", 0x0203},
    };

    jobject masterChannels = env->NewObject(innerMapClass, innerInit);
    for (auto& ch : channels) {
        int pct = queryVolumeChannel(ch.wValue, 0x0100);
        if (pct < 0) pct = 50;  // default if query failed

        jstring jKey   = env->NewStringUTF(ch.name);
        jobject jValue = env->NewObject(intClass, intInit, (jint)pct);
        env->CallObjectMethod(masterChannels, hashMapPut, jKey, jValue);
        env->DeleteLocalRef(jKey);
        env->DeleteLocalRef(jValue);
    }

    jstring masterKey = env->NewStringUTF("Master");
    env->CallObjectMethod(result, hashMapPut, masterKey, masterChannels);
    env->DeleteLocalRef(masterKey);
    env->DeleteLocalRef(masterChannels);

    return result;
}

// Устанавливает громкость 0..200 (100 = unity, 0 = mute, 200 = +6dB).
// Потокобезопасно: AudioFilter::setVolume() использует std::atomic.
// Если g_filter ещё не создан (до nativeInit или после nativeCleanup),
// значение сохраняется в g_pending_volume и применяется при следующем nativeInit().
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetFilterVolume(
        JNIEnv* env, jobject thiz, jint volumePercent) {

// Всегда сохраняем — применится при следующем nativeInit() если фильтр не готов
    g_pending_volume.store((int)volumePercent, std::memory_order_relaxed);

    if (!g_filter) {
        LOGD("nativeSetFilterVolume: filter not ready, saved pending volume=%d", (int)volumePercent);
        return JNI_FALSE;  // false = не применено сейчас, но сохранено
    }

    g_filter->setVolume((int)volumePercent);
    LOGD("nativeSetFilterVolume: set to %d%%", (int)volumePercent);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetFilterVolume(
        JNIEnv* env, jobject thiz) {

// Если фильтр активен — возвращаем реальное значение из него.
// Иначе возвращаем g_pending_volume: оно всегда актуально,
// т.к. nativeSetFilterVolume() всегда пишет в g_pending_volume.
// Старый вариант (return 100) ломал VOL+/VOL− вне воспроизведения:
// getFilterVolume() всегда возвращал 100 → диапазон был заморожен [90, 100].
    if (!g_filter) return g_pending_volume.load(std::memory_order_relaxed);
    return (jint)g_filter->getVolume();
}

// Устанавливает длительность кольцевого буфера (мс) для следующего открытия устройства.
// Вызывается из Settings screen. Значение применяется при следующем nativeInit().
// Допустимые значения: 50..2000. Меньше = быстрее реакция на изменение громкости/seek.
extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetBufferMs(
        JNIEnv* env, jobject thiz, jint bufferMs) {
    int clamped = bufferMs < 50 ? 50 : (bufferMs > 2000 ? 2000 : (int)bufferMs);
    g_buffer_ms.store(clamped, std::memory_order_relaxed);
    LOGD("nativeSetBufferMs: %d ms (takes effect on next nativeInit)", clamped);
}