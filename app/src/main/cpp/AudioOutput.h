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

    bool open(const AudioOutputConfig& config);
    void close();
    ssize_t write(const uint8_t* data, size_t size);
    bool isOpen() const;

    // Статические методы для управления громкостью
    static bool setVolume(const std::string& device, int volumePercent);
    static int getVolume(const std::string& device);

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
};