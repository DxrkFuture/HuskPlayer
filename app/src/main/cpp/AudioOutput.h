#pragma once
#include <cstdint>
#include <vector>
#include <string>
#include <memory>
#include "config.h"
#include "libusb.h"
#include "UsbAudioDriver.h"

class AudioOutput {
public:
    AudioOutput();
    ~AudioOutput();

    // Returns the underlying libusb device handle (used by JNI volume/format
    // control code in native-lib.cpp).
    libusb_device_handle* getUsbHandle() const;

    // Direct access to the USB driver (used by nativeDecodeAndPlay for seek flush).
    UsbAudioEnhancedDriver* getUsbDriver() const { return usbDriver_.get(); }

    // Volume control (device parameter is kept for API compatibility).
    bool setVolume(const std::string& device, int volumePercent);
    int  getVolume(const std::string& device);

    bool   open(const AudioOutputConfig& config);
    void   close();
    // Останавливает ISO трансферы, но НЕ закрывает libusb context и handle.
    // Используется при паузе/смене трека — fd остаётся валидным для повторного open().
    void   stopTransfers();
    ssize_t write(const uint8_t* data, size_t size);
    bool   isOpen() const;

    // Expose parsed format list so callers can query what the device supports.
    const std::vector<UsbAudioFormat>* getAvailableFormats() const;

    // Returns the format that was actually selected and configured on the device,
    // or nullptr if the output is not open.  Used by native-lib.cpp to detect
    // when the device sample rate differs from the file rate and SWR is needed.
    const UsbAudioFormat* getActualFormat() const;

private:
    // ── libusb context (owned here; passed into the driver) ───────────────────
    libusb_context* usbContext_ = nullptr;

    // ── Enhanced USB Audio driver (replaces raw endpoint + bulk transfer) ─────
    std::unique_ptr<UsbAudioEnhancedDriver> usbDriver_;

    // ── Saved config and state ────────────────────────────────────────────────
    AudioOutputConfig config_;
    bool              isOpen_      = false;
    OutputMode        currentMode_ = OutputMode::MODE_LIBUSB;

    // ── libusb path ───────────────────────────────────────────────────────────
    bool    openLibUsb();
    void    closeLibUsb();
    ssize_t writeLibUsb(const uint8_t* data, size_t size);

    // Helper: wrap an Android file descriptor into a libusb_device_handle.
    // Returns nullptr if libusb_wrap_sys_device is unavailable or fails.
    libusb_device_handle* wrapSysDevice(intptr_t fd);
};