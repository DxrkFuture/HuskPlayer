#include "AudioOutput.h"
#include <android/log.h>
#include <cstring>
#include <dlfcn.h>
#include "config.h"

#define LOG_TAG "AudioOutput"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

AudioOutput::AudioOutput() : isOpen_(false), currentMode_(OutputMode::MODE_LIBUSB) {}

AudioOutput::~AudioOutput() {
    close();
}

// Обертка для libusb_wrap_sys_device (может отсутствовать в старых версиях)
libusb_device_handle* AudioOutput::wrapSysDevice(intptr_t fd) {
    typedef libusb_device_handle* (*wrap_func)(libusb_context*, intptr_t, int*);

    // Динамическая загрузка функции
    static wrap_func func = nullptr;
    static bool initialized = false;

    if (!initialized) {
        void* handle = dlopen("libusb.so", RTLD_LAZY);
        if (handle) {
            func = (wrap_func)dlsym(handle, "libusb_wrap_sys_device");
        }
        initialized = true;
    }

    if (func) {
        int ret = 0;
        return func(usbContext_, fd, &ret);
    }

    LOGE("libusb_wrap_sys_device not available");
    return nullptr;
}

bool AudioOutput::open(const AudioOutputConfig& config) {
    close();

    config_ = config;
    currentMode_ = config.mode;

    bool result = false;
    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            result = openLibUsb();
            break;
        default:
            LOGE("Unsupported output mode");
            return false;
    }

    isOpen_ = result;
    return result;
}

bool AudioOutput::openLibUsb() {
    int ret;

    // Инициализация libusb
    ret = libusb_init(&usbContext_);
    if (ret < 0) {
        LOGE("Failed to init libusb: %d", ret);
        return false;
    }

    // Устанавливаем уровень логирования
#ifdef LIBUSB_OPTION_LOG_LEVEL
    libusb_set_option(usbContext_, LIBUSB_OPTION_LOG_LEVEL, LIBUSB_LOG_LEVEL_WARNING);
#endif

    // Открытие устройства
    if (config_.usbParams.fd > 0 && config_.usbParams.useAndroidFd) {
        // Пытаемся использовать файловый дескриптор Android
        usbHandle_ = wrapSysDevice(config_.usbParams.fd);
        if (!usbHandle_) {
            LOGD("wrapSysDevice failed, trying VID/PID...");
            usbHandle_ = libusb_open_device_with_vid_pid(usbContext_,
                                                         config_.usbParams.vid, config_.usbParams.pid);
        }
    } else {
        // Стандартное открытие по VID/PID
        usbHandle_ = libusb_open_device_with_vid_pid(usbContext_,
                                                     config_.usbParams.vid, config_.usbParams.pid);
    }

    if (!usbHandle_) {
        LOGE("Failed to open USB device VID=0x%04X, PID=0x%04X",
             config_.usbParams.vid, config_.usbParams.pid);
        libusb_exit(usbContext_);
        usbContext_ = nullptr;
        return false;
    }

    // Забираем интерфейс
    ret = libusb_claim_interface(usbHandle_, 0);
    if (ret < 0) {
        LOGE("Failed to claim interface: %d", ret);
        libusb_close(usbHandle_);
        libusb_exit(usbContext_);
        usbHandle_ = nullptr;
        usbContext_ = nullptr;
        return false;
    }

    // Ищем аудио эндпоинты
    if (!findUsbAudioEndpoints()) {
        LOGE("Failed to find USB audio endpoints");
        closeLibUsb();
        return false;
    }

    // Настраиваем аудиопоток
    if (!setupUsbAudioStream()) {
        LOGE("Failed to setup USB audio stream");
        closeLibUsb();
        return false;
    }

    LOGI("USB audio device opened: VID=0x%04X, PID=0x%04X, endpoint=0x%02X",
         config_.usbParams.vid, config_.usbParams.pid, usbIsochronousEndpoint_);

    return true;
}

bool AudioOutput::findUsbAudioEndpoints() {
    libusb_device* device = libusb_get_device(usbHandle_);
    if (!device) return false;

    libusb_device_descriptor desc;
    int ret = libusb_get_device_descriptor(device, &desc);
    if (ret < 0) return false;

    libusb_config_descriptor* config = nullptr;
    ret = libusb_get_config_descriptor(device, 0, &config);
    if (ret < 0) return false;

    bool found = false;

    for (int i = 0; i < config->bNumInterfaces && !found; i++) {
        const libusb_interface* interface = &config->interface[i];
        for (int j = 0; j < interface->num_altsetting && !found; j++) {
            const libusb_interface_descriptor* altsetting = &interface->altsetting[j];

            // Ищем аудио интерфейс (Class 1 = Audio)
            if (altsetting->bInterfaceClass == 1) {
                usbInterfaceNumber_ = altsetting->bInterfaceNumber;
                usbAltSetting_ = altsetting->bAlternateSetting;

                // Ищем изохронный выходной эндпоинт
                for (int k = 0; k < altsetting->bNumEndpoints; k++) {
                    const libusb_endpoint_descriptor* endpoint = &altsetting->endpoint[k];

                    if ((endpoint->bmAttributes & 0x03) == LIBUSB_TRANSFER_TYPE_ISOCHRONOUS) {
                        if (!(endpoint->bEndpointAddress & 0x80)) { // 0x80 = IN endpoint
                            // Output endpoint (0x00-0x7F)
                            usbIsochronousEndpoint_ = endpoint->bEndpointAddress;
                            found = true;
                            LOGD("Found audio output endpoint: 0x%02X", usbIsochronousEndpoint_);
                            break;
                        }
                    }
                }
            }
        }
    }

    libusb_free_config_descriptor(config);
    return found;
}

bool AudioOutput::setupUsbAudioStream() {
    // Выбираем альтернативный интерфейс
    int ret = libusb_set_interface_alt_setting(usbHandle_, usbInterfaceNumber_, usbAltSetting_);
    if (ret < 0) {
        LOGE("Failed to set interface alt setting: %d", ret);
        return false;
    }

    LOGI("USB audio stream configured: rate=%d, channels=%d, bits=%d",
         config_.sampleRate, config_.channels, config_.bitsPerSample);

    return true;
}

ssize_t AudioOutput::writeLibUsb(const uint8_t* data, size_t size) {
    if (!usbHandle_ || usbIsochronousEndpoint_ == 0) {
        return -1;
    }

    int transferred = 0;
    int timeout = 1000; // 1 секунда

    // Используем bulk transfer для передачи данных
    int ret = libusb_bulk_transfer(usbHandle_, usbIsochronousEndpoint_,
                                   (unsigned char*)data, (int)size,
                                   &transferred, timeout);

    if (ret < 0) {
        LOGE("USB bulk transfer failed: %d (endpoint=0x%02X)",
             ret, usbIsochronousEndpoint_);

        // Если bulk transfer не работает, пробуем control transfer для настройки
        if (ret == LIBUSB_ERROR_PIPE) {
            LOGD("Clearing halt on endpoint 0x%02X", usbIsochronousEndpoint_);
            libusb_clear_halt(usbHandle_, usbIsochronousEndpoint_);
        }

        return -1;
    }

    return transferred;
}

void AudioOutput::closeLibUsb() {
    if (usbHandle_) {
        libusb_release_interface(usbHandle_, usbInterfaceNumber_);
        libusb_close(usbHandle_);
        usbHandle_ = nullptr;
    }
    if (usbContext_) {
        libusb_exit(usbContext_);
        usbContext_ = nullptr;
    }
    usbIsochronousEndpoint_ = 0;
}

ssize_t AudioOutput::write(const uint8_t* data, size_t size) {
    if (!isOpen_) return -1;

    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            return writeLibUsb(data, size);
        case OutputMode::MODE_TINYALSA:
            // TODO: Реализовать TinyALSA вывод
            LOGE("TinyALSA mode not implemented");
            return -1;
        default:
            LOGE("Unsupported output mode");
            return -1;
    }
}

// Также в функции `AudioOutput::close`:
void AudioOutput::close() {
    if (!isOpen_) return;

    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            closeLibUsb();
            break;
        case OutputMode::MODE_TINYALSA:
            // TODO: Реализовать закрытие TinyALSA
            break;
    }

    isOpen_ = false;
}

bool AudioOutput::isOpen() const {
    return isOpen_;
}

// Реализация USB управления громкостью
bool AudioOutput::setVolumeLibUsb(int volumePercent) {
    if (!usbHandle_ || !isOpen_) {
        LOGE("USB device not open");
        return false;
    }

    // Для USB Audio Class 1.0/2.0
    // SET_CUR (0x01) request для Volume Control
    uint8_t requestType = 0x21; // Host to device, interface
    uint8_t request = 0x01;     // SET_CUR

    // Master Channel (0x0200) или другие каналы
    uint16_t value = 0x0200;    // Master Channel
    uint16_t index = 0x0100;    // Interface 1, Terminal 0

    // Преобразуем проценты в 16-битное значение (0-65535)
    uint16_t volumeValue = (volumePercent * 65535) / 100;

    // Little-endian данные
    uint8_t data[2];
    data[0] = volumeValue & 0xFF;        // LSB
    data[1] = (volumeValue >> 8) & 0xFF; // MSB

    int ret = libusb_control_transfer(
            usbHandle_,
            requestType,
            request,
            value,
            index,
            data,
            sizeof(data),
            1000 // timeout ms
    );

    if (ret == sizeof(data)) {
        currentVolume_ = volumePercent;
        LOGD("USB volume set to %d%% (0x%04X)", volumePercent, volumeValue);
        return true;
    } else {
        LOGE("Failed to set USB volume: %d", ret);
        return false;
    }
}

int AudioOutput::getVolumeLibUsb() {
    if (!usbHandle_ || !isOpen_) {
        return 0;
    }

    uint8_t requestType = 0xA1; // Device to host, interface
    uint8_t request = 0x81;     // GET_CUR
    uint16_t value = 0x0200;    // Master Channel
    uint16_t index = 0x0100;    // Interface 1, Terminal 0

    uint8_t data[2];
    int ret = libusb_control_transfer(
            usbHandle_,
            requestType,
            request,
            value,
            index,
            data,
            sizeof(data),
            1000
    );

    if (ret == sizeof(data)) {
        uint16_t volumeValue = data[0] | (data[1] << 8);
        currentVolume_ = (volumeValue * 100) / 65535;
        LOGD("Got USB volume: %d%% (0x%04X)", currentVolume_, volumeValue);
        return currentVolume_;
    } else {
        LOGE("Failed to get USB volume: %d", ret);
        return 50; // Значение по умолчанию
    }
}

// Обновленная реализация публичных методов
bool AudioOutput::setVolume(const std::string& device, int volumePercent) {
    LOGD("AudioOutput::setVolume device=%s, volume=%d%%", device.c_str(), volumePercent);

    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            return setVolumeLibUsb(volumePercent);
        case OutputMode::MODE_TINYALSA:
            // TODO: Реализовать для TinyALSA
            LOGE("TinyALSA volume control not implemented");
            return false;
        default:
            LOGE("Unsupported output mode for volume control");
            return false;
    }
}

int AudioOutput::getVolume(const std::string& device) {
    LOGD("AudioOutput::getVolume device=%s", device.c_str());

    switch (currentMode_) {
        case OutputMode::MODE_LIBUSB:
            return getVolumeLibUsb();
        case OutputMode::MODE_TINYALSA:
            // TODO: Реализовать для TinyALSA
            return 50;
        default:
            return 50;
    }
}
