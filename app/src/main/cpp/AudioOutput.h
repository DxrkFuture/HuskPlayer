#pragma once
#include <cstdint>
#include <vector>
#include <string>
#include "config.h"

// libusb для USB-устройств
#include "libusb.h"

class AudioOutput {
public:
    AudioOutput();
    ~AudioOutput();

    // Получение USB дескриптора
    libusb_device_handle* getUsbHandle() const { return usbHandle_; }

    // Управление громкостью
    bool setVolume(const std::string& device, int volumePercent);  // Изменено
    int getVolume(const std::string& device);                      // Изменено

    bool open(const AudioOutputConfig& config);
    void close();
    ssize_t write(const uint8_t* data, size_t size);
    bool isOpen() const;

private:
    // libusb
    libusb_device_handle* usbHandle_ = nullptr;
    libusb_context* usbContext_ = nullptr;
    int usbIsochronousEndpoint_ = 0;
    int usbInterfaceNumber_ = 0;
    int usbAltSetting_ = 0;

    AudioOutputConfig config_;
    bool isOpen_ = false;
    OutputMode currentMode_;

    // Методы для libusb
    bool openLibUsb();
    void closeLibUsb();
    ssize_t writeLibUsb(const uint8_t* data, size_t size);

    // Вспомогательные методы
    bool findUsbAudioEndpoints();
    bool setupUsbAudioStream();

    // Заглушки для методов, которые могут отсутствовать в Android
    libusb_device_handle* wrapSysDevice(intptr_t fd);

    // Текущая громкость
    int currentVolume_ = 50;

    // Методы для работы с USB Audio Class
    bool sendUsbControlTransfer(uint8_t requestType, uint8_t request,
                                uint16_t value, uint16_t index,
                                uint8_t* data, uint16_t length);
    bool parseUsbAudioDescriptors();

    // Приватные методы управления USB громкостью
    bool setVolumeLibUsb(int volumePercent);
    int getVolumeLibUsb();
};