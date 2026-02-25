#pragma once
#include <string>

struct AudioOutputConfig {
    std::string deviceName;
    int sampleRate;
    int channels;
    int bitsPerSample;

    // Длительность кольцевого буфера в мс (50..2000).
    // 0 = использовать DEFAULT_RING_BUFFER_MS (200 мс).
    // Влияет на задержку изменения громкости:
    //   100 мс → громкость меняется за ~100 мс
    //   200 мс → стандарт (баланс между задержкой и стабильностью)
    //   2000 мс → максимальная стабильность для сложных DAC
    int bufferMs      = 200;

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