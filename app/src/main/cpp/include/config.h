#pragma once
#include <string>

struct AudioOutputConfig {
    std::string deviceName;
    int sampleRate;
    int channels;
    int bitsPerSample;

    struct {
        int vid;
        int pid;
        int fd;
        int busNumber;
        int deviceAddress;
        bool useAndroidFd;
    } usbParams;

    enum Mode {
        MODE_TINYALSA,
        MODE_LIBUSB
    } mode;
};

using OutputMode = AudioOutputConfig::Mode;