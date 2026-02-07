#include <jni.h>
#include <memory>
#include <vector>
#include <string>
#include <map>
#include <android/log.h>
#include <sys/stat.h>
#include "AudioDecoder.h"
#include "AudioOutput.h"
#include "AudioFilter.h"
#include "AudioMetadata.h"
#include "config.h"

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

// Текущий путь к файлу для воспроизведения
std::string g_currentFilePath;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeInit(
        JNIEnv* env, jobject thiz,
        jstring jFilePath, jstring jDevice,
        jint sampleRate, jint channels, jint bitDepth) {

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
            // Дефолтные значения для теста
            outputConfig.usbParams.vid = 0x1234;
            outputConfig.usbParams.pid = 0x5678;
            LOGD("Using default USB VID/PID");
        }
    } else {
        // ALSA режим (запасной вариант)
        outputConfig.mode = OutputMode::MODE_TINYALSA;
    }

    outputConfig.deviceName = device;
    outputConfig.sampleRate = (sampleRate > 0) ? sampleRate : info.sampleRate;
    outputConfig.channels = (channels > 0) ? channels : info.channels;
    outputConfig.bitsPerSample = (bitDepth > 0) ? bitDepth : info.bitDepth;

    // Создаем вывод
    g_output = std::make_unique<AudioOutput>();
    if (!g_output->open(outputConfig)) {
        LOGE("Failed to open audio output");
        g_decoder->close();
        env->ReleaseStringUTFChars(jFilePath, filepath);
        env->ReleaseStringUTFChars(jDevice, device);
        return JNI_FALSE;
    }

    // Создаем фильтр (опционально)
    g_filter = std::make_unique<AudioFilter>();
    if (!g_filter->init(info.sampleRate, info.channels, info.format)) {
        LOGD("Filter initialization failed, continuing without filter");
        g_filter.reset();
    }

    env->ReleaseStringUTFChars(jFilePath, filepath);
    env->ReleaseStringUTFChars(jDevice, device);

    LOGD("Native audio player initialized successfully");
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeDecodeAndPlay(
        JNIEnv* env, jobject thiz, jint bufferSize) {

    if (!g_decoder || !g_output) {
        LOGE("Player not initialized");
        return -1;
    }

    std::vector<uint8_t> decodedBuffer;
    std::vector<uint8_t> filteredBuffer;

    // Декодируем пакет
    if (!g_decoder->decodePacket(decodedBuffer)) {
        LOGD("End of file or decoding error");
        return -2; // Конец файла или ошибка
    }

    // Применяем фильтры если есть
    if (g_filter) {
        if (!g_filter->process(decodedBuffer.data(), decodedBuffer.size(),
                               filteredBuffer)) {
            LOGD("Filter processing failed, using unfiltered data");
            filteredBuffer = std::move(decodedBuffer);
        }
    } else {
        filteredBuffer = std::move(decodedBuffer);
    }

    // Выводим
    ssize_t written = g_output->write(filteredBuffer.data(), filteredBuffer.size());
    if (written < 0) {
        LOGE("Write failed: %zd", written);
        return -4;
    }

    return 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeSeek(
        JNIEnv* env, jobject thiz, jlong positionMs) {

    if (!g_decoder) {
        LOGE("Decoder not initialized");
        return JNI_FALSE;
    }

    LOGD("Seeking to position: %ld ms", positionMs);
    bool result = g_decoder->seekTo(positionMs);
    return result ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeCleanup(
        JNIEnv* env, jobject thiz) {

    LOGD("Cleaning up native audio player");

    if (g_output) {
        g_output->close();
        g_output.reset();
    }

    if (g_decoder) {
        g_decoder->close();
        g_decoder.reset();
    }

    if (g_filter) {
        g_filter.reset();
    }

    g_currentFilePath.clear();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeSetVolume(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeOpenUsbDevice(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeWriteUsbAudio(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeCloseUsbDevice(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeGetUsbSupportedFormats(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeGetMetadata(
        JNIEnv* env, jobject thiz, jstring jFilePath) {
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) {
        LOGE("nativeGetMetadata: filepath is null");
        return nullptr;
    }

    LOGI("nativeGetMetadata: scanning %s", filepath);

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

    LOGI("nativeGetMetadata: completed for %s", metadata.path.c_str());
    return hashMap;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeGetCoverArt(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeHasCoverArt(
        JNIEnv* env, jobject thiz, jstring jFilePath) {
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);

    AudioMetadataScanner scanner;
    std::vector<uint8_t> coverData = scanner.extractCover(filepath);

    env->ReleaseStringUTFChars(jFilePath, filepath);

    return coverData.empty() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeSetUsbVolume(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeGetUsbVolume(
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
Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeGetUsbVolumeChannels(
        JNIEnv* env, jobject thiz, jlong handle) {

    auto it = usbOutputs.find(handle);
    if (it == usbOutputs.end() || !it->second) {
        LOGE("Invalid USB handle: %ld", handle);
        return nullptr;
    }

    // Создаем Java HashMap для результата
    jclass hashMapClass = env->FindClass("java/util/HashMap");
    jmethodID hashMapInit = env->GetMethodID(hashMapClass, "<init>", "()V");
    jmethodID hashMapPut = env->GetMethodID(hashMapClass, "put",
                                            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");

    jobject result = env->NewObject(hashMapClass, hashMapInit);

    // Получаем список контролов через USB descriptors
    // Это упрощенная версия - в реальности нужно парсить USB Audio Class descriptors

    // Master control
    jclass innerMapClass = env->FindClass("java/util/HashMap");
    jmethodID innerMapInit = env->GetMethodID(innerMapClass, "<init>", "()V");
    jobject masterChannels = env->NewObject(innerMapClass, innerMapInit);

    // Добавляем каналы Master
    jstring leftKey = env->NewStringUTF("Left");
    jstring rightKey = env->NewStringUTF("Right");

    // Получаем текущие значения громкости
    int leftVolume = Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeGetUsbVolume(
            env, thiz, handle, env->NewStringUTF("Master"), leftKey);
    int rightVolume = Java_com_dxrkfuture_alsaplayer_Utils_NativeAudioPlayer_nativeGetUsbVolume(
            env, thiz, handle, env->NewStringUTF("Master"), rightKey);

    env->CallObjectMethod(masterChannels, hashMapPut, leftKey,
                          env->NewObject(env->FindClass("java/lang/Integer"),
                                         env->GetMethodID(env->FindClass("java/lang/Integer"), "<init>", "(I)V"),
                                         leftVolume));

    env->CallObjectMethod(masterChannels, hashMapPut, rightKey,
                          env->NewObject(env->FindClass("java/lang/Integer"),
                                         env->GetMethodID(env->FindClass("java/lang/Integer"), "<init>", "(I)V"),
                                         rightVolume));

    // Добавляем Master control в результат
    env->CallObjectMethod(result, hashMapPut,
                          env->NewStringUTF("Master"), masterChannels);

    // Можно добавить дополнительные контролы (Headphone, Speaker и т.д.)
    // в зависимости от возможностей устройства

    return result;
}