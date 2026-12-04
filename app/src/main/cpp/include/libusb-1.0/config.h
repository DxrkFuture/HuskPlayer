#pragma once
#include <string>

struct AudioOutputConfig {
    std::string deviceName;
    int sampleRate;
    int channels;
    int bitsPerSample;

    int bufferMs = 500;
    int prebufferMs = 0;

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
        MODE_LIBUSB,
        MODE_AAUDIO
    } mode;
};

using OutputMode = AudioOutputConfig::Mode;