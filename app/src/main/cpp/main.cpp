#include <libusb-1.0/libusb.h>
#include <iostream>
#include <vector>
#include <cstring>
#include <thread>
#include <atomic>
#include <cmath>
#include <cstdint>

#define VENDOR_ID 0x2fc6
#define PRODUCT_ID 0xf06a
#define AUDIO_INTERFACE 1
#define HID_INTERFACE 2
#define ENDPOINT_AUDIO_OUT 0x01
#define ENDPOINT_HID_IN 0x86
#define HID_REPORT_SIZE 8
#define NUM_TRANSFERS 4  // Вернем к нормальному значению после исправления

struct AudioFormat {
    int sample_rate;
    int alt_setting;
    int packet_size;     // Реальный размер изохронного пакета в байтах
    int format_type;     // 0 = S16_LE, 1 = S24_3LE, 2 = S32_LE
};

class DawnProDriver {
private:
    libusb_context* ctx = nullptr;
    libusb_device_handle* handle = nullptr;
    std::atomic<bool> running{false};
    std::atomic<bool> stop_requested{false};
    std::vector<libusb_transfer*> transfers;
    std::vector<std::vector<uint8_t>> buffers;
    std::thread event_thread;
    AudioFormat current_format;

    // ПРАВИЛЬНЫЕ параметры для Dawn Pro
    const std::vector<AudioFormat> supported_formats = {
            // S16_LE - Altset 1
            {48000, 1, 24, 0},    // 48kHz: 48000 * 0.000125 * 4 = 24
            {96000, 1, 48, 0},    // 96kHz: 96000 * 0.000125 * 4 = 48
            {192000, 1, 96, 0},   // 192kHz: 192000 * 0.000125 * 4 = 96
            {384000, 1, 192, 0},  // 384kHz: 384000 * 0.000125 * 4 = 192

            // S24_3LE - Altset 2
            {48000, 2, 36, 1},    // 48kHz: 48000 * 0.000125 * 6 = 36
            {96000, 2, 72, 1},    // 96kHz: 96000 * 0.000125 * 6 = 72
            {192000, 2, 144, 1},  // 192kHz: 192000 * 0.000125 * 6 = 144
            {384000, 2, 288, 1},  // 384kHz: 384000 * 0.000125 * 6 = 288

            // S32_LE - Altset 3
            {48000, 3, 48, 2},    // 48kHz: 48000 * 0.000125 * 8 = 48
            {96000, 3, 96, 2},    // 96kHz: 96000 * 0.000125 * 8 = 96
            {192000, 3, 192, 2},  // 192kHz: 192000 * 0.000125 * 8 = 192
            {384000, 3, 384, 2},  // 384kHz: 384000 * 0.000125 * 8 = 384
    };

public:
    DawnProDriver() {
        // По умолчанию 48kHz в формате S16_LE
        current_format = {48000, 1, 24, 0};
    }

    ~DawnProDriver() {
        stop();
        close();
        if (ctx) libusb_exit(ctx);
    }

    bool init() {
        int r = libusb_init(&ctx);
        if (r < 0) {
            std::cerr << "Failed to initialize libusb: " << libusb_error_name(r) << std::endl;
            return false;
        }
        libusb_set_option(ctx, LIBUSB_OPTION_LOG_LEVEL, LIBUSB_LOG_LEVEL_DEBUG);
        return true;
    }

    bool open_and_claim() {
        handle = libusb_open_device_with_vid_pid(ctx, VENDOR_ID, PRODUCT_ID);
        if (!handle) {
            std::cerr << "Device not found" << std::endl;
            return false;
        }

        std::cout << "Device opened successfully" << std::endl;

        // Отключаем драйвер ядра для аудио интерфейса
        if (libusb_kernel_driver_active(handle, AUDIO_INTERFACE) == 1) {
            std::cout << "Detaching audio kernel driver..." << std::endl;
            if (libusb_detach_kernel_driver(handle, AUDIO_INTERFACE) < 0) {
                std::cerr << "Warning: Failed to detach audio kernel driver" << std::endl;
            }
        }

        // СНАЧАЛА захватываем интерфейс
        int r = libusb_claim_interface(handle, AUDIO_INTERFACE);
        if (r < 0) {
            std::cerr << "Failed to claim audio interface: "
                      << libusb_error_name(r) << std::endl;

            // Попробуем альтернативный подход: установим альтернативную настройку 0 и попробуем снова
            libusb_set_interface_alt_setting(handle, AUDIO_INTERFACE, 0);
            std::this_thread::sleep_for(std::chrono::milliseconds(100));

            r = libusb_claim_interface(handle, AUDIO_INTERFACE);
            if (r < 0) {
                std::cerr << "Second attempt failed: " << libusb_error_name(r) << std::endl;
                return false;
            }
        }

        std::cout << "Audio interface claimed successfully" << std::endl;

        return true;
    }

    bool set_audio_format(int sample_rate, int format_type = 0) {
        // Сначала находим подходящий формат
        AudioFormat target_format = {0};
        bool found = false;

        for (const auto& fmt : supported_formats) {
            if (fmt.sample_rate == sample_rate && fmt.format_type == format_type) {
                target_format = fmt;
                found = true;
                break;
            }
        }

        if (!found) {
            std::cerr << "Unsupported format: " << sample_rate << " Hz, type: " << format_type << std::endl;
            return false;
        }

        // Устанавливаем альтернативную настройку
        int r = libusb_set_interface_alt_setting(handle, AUDIO_INTERFACE, target_format.alt_setting);
        if (r < 0) {
            std::cerr << "Failed to set alt setting " << target_format.alt_setting
                      << ": " << libusb_error_name(r) << std::endl;
            return false;
        }

        current_format = target_format;
        std::cout << "Set format: " << sample_rate << " Hz, "
                  << "Altset " << target_format.alt_setting << ", "
                  << "Packet size: " << target_format.packet_size << " bytes, "
                  << "Format: ";

        switch(format_type) {
            case 0: std::cout << "S16_LE"; break;
            case 1: std::cout << "S24_3LE"; break;
            case 2: std::cout << "S32_LE"; break;
        }
        std::cout << std::endl;

        // Пауза для стабилизации
        std::this_thread::sleep_for(std::chrono::milliseconds(100));

        return true;
    }

    void fill_buffer_with_format(uint8_t* buffer, size_t length) {
        static double phase = 0.0;
        const double phase_increment = 2.0 * M_PI * 1000.0 / current_format.sample_rate;

        switch(current_format.format_type) {
            case 0: // S16_LE
                fill_s16_le(buffer, length, phase, phase_increment);
                break;
            case 1: // S24_3LE
                fill_s24_3le(buffer, length, phase, phase_increment);
                break;
            case 2: // S32_LE
                fill_s32_le(buffer, length, phase, phase_increment);
                break;
        }
    }

    void fill_s16_le(uint8_t* buffer, size_t length, double& phase, double phase_increment) {
        size_t num_samples = length / 4; // 4 байта на семпл (2 канала × 2 байта)

        for (size_t i = 0; i < num_samples; i++) {
            float sample = sin(phase) * 0.25f;
            phase += phase_increment;
            if (phase > 2.0 * M_PI) phase -= 2.0 * M_PI;

            int16_t sample_16 = static_cast<int16_t>(sample * 32767.0f);

            // Левый канал
            buffer[i * 4] = sample_16 & 0xFF;
            buffer[i * 4 + 1] = (sample_16 >> 8) & 0xFF;

            // Правый канал
            buffer[i * 4 + 2] = sample_16 & 0xFF;
            buffer[i * 4 + 3] = (sample_16 >> 8) & 0xFF;
        }
    }

    void fill_s24_3le(uint8_t* buffer, size_t length, double& phase, double phase_increment) {
        size_t num_samples = length / 6; // 6 байт на семпл (2 канала × 3 байта)

        for (size_t i = 0; i < num_samples; i++) {
            float sample = sin(phase) * 0.25f;
            phase += phase_increment;
            if (phase > 2.0 * M_PI) phase -= 2.0 * M_PI;

            int32_t sample_24 = static_cast<int32_t>(sample * 8388607.0f);

            // Левый канал (3 байта, little endian)
            buffer[i * 6] = sample_24 & 0xFF;
            buffer[i * 6 + 1] = (sample_24 >> 8) & 0xFF;
            buffer[i * 6 + 2] = (sample_24 >> 16) & 0xFF;

            // Правый канал
            buffer[i * 6 + 3] = sample_24 & 0xFF;
            buffer[i * 6 + 4] = (sample_24 >> 8) & 0xFF;
            buffer[i * 6 + 5] = (sample_24 >> 16) & 0xFF;
        }
    }

    void fill_s32_le(uint8_t* buffer, size_t length, double& phase, double phase_increment) {
        size_t num_samples = length / 8; // 8 байт на семпл (2 канала × 4 байта)

        for (size_t i = 0; i < num_samples; i++) {
            float sample = sin(phase) * 0.25f;
            phase += phase_increment;
            if (phase > 2.0 * M_PI) phase -= 2.0 * M_PI;

            int32_t sample_32 = static_cast<int32_t>(sample * 2147483647.0f);

            // Левый канал
            buffer[i * 8] = sample_32 & 0xFF;
            buffer[i * 8 + 1] = (sample_32 >> 8) & 0xFF;
            buffer[i * 8 + 2] = (sample_32 >> 16) & 0xFF;
            buffer[i * 8 + 3] = (sample_32 >> 24) & 0xFF;

            // Правый канал
            buffer[i * 8 + 4] = sample_32 & 0xFF;
            buffer[i * 8 + 5] = (sample_32 >> 8) & 0xFF;
            buffer[i * 8 + 6] = (sample_32 >> 16) & 0xFF;
            buffer[i * 8 + 7] = (sample_32 >> 24) & 0xFF;
        }
    }

    bool setup_transfers() {
        const int packets_per_transfer = 1;  // Начнем с 1 пакета для упрощения
        const int transfer_size = current_format.packet_size * packets_per_transfer;

        std::cout << "Setting up transfers: " << packets_per_transfer
                  << " packets × " << current_format.packet_size
                  << " bytes = " << transfer_size << " bytes total" << std::endl;

        transfers.resize(NUM_TRANSFERS);
        buffers.resize(NUM_TRANSFERS);

        for (int i = 0; i < NUM_TRANSFERS; i++) {
            buffers[i].resize(transfer_size, 0);
            transfers[i] = libusb_alloc_transfer(packets_per_transfer);

            if (!transfers[i]) {
                std::cerr << "Failed to allocate transfer" << std::endl;
                return false;
            }

            // Заполняем буфер данными перед созданием трансфера
            fill_buffer_with_format(buffers[i].data(), transfer_size);

            libusb_fill_iso_transfer(
                    transfers[i],
                    handle,
                    ENDPOINT_AUDIO_OUT,
                    buffers[i].data(),
                    transfer_size,
                    packets_per_transfer,
                    transfer_callback,
                    this,
                    500 // timeout 500ms
            );

            // Устанавливаем размер каждого пакета
            libusb_set_iso_packet_lengths(transfers[i], current_format.packet_size);
        }

        return true;
    }

    static void transfer_callback(libusb_transfer* transfer) {
        DawnProDriver* driver = static_cast<DawnProDriver*>(transfer->user_data);

        // Если запрошена остановка, игнорируем колбэк
        if (driver->stop_requested.load()) {
            return;


            if (transfer->status != LIBUSB_TRANSFER_COMPLETED) {
                // Игнорируем отмененные передачи при остановке
                if (transfer->status == LIBUSB_TRANSFER_CANCELLED) {
                    return;
                }

                std::cerr << "Transfer failed with status: " << transfer->status
                          << " (" << libusb_error_name(transfer->status) << ")" << std::endl;
                driver->stop_requested = true;
                return;
            }

            // Успешная передача - перезаполняем и отправляем снова
            driver->fill_buffer_with_format(transfer->buffer, transfer->length);

            int r = libusb_submit_transfer(transfer);
            if (r < 0) {
                std::cerr << "Failed to resubmit transfer: " << libusb_error_name(r) << std::endl;
                driver->stop_requested = true;
            }
        }
    }

    void start() {
        if (running) return;

        running = true;
        stop_requested = false;

        std::cout << "Starting audio playback..." << std::endl;

        // Запускаем передачи
        for (auto& transfer : transfers) {
            int r = libusb_submit_transfer(transfer);
            if (r < 0) {
                std::cerr << "Failed to submit transfer: " << libusb_error_name(r) << std::endl;
                running = false;
                return;
            }
        }

        // Запускаем обработку событий
        event_thread = std::thread([this]() {
            timeval tv = {0, 100000}; // 100ms

            while (running && !stop_requested) {
                int r = libusb_handle_events_timeout_completed(ctx, &tv, nullptr);
                if (r < 0 && r != LIBUSB_ERROR_INTERRUPTED) {
                    std::cerr << "Event handling error: " << libusb_error_name(r) << std::endl;
                    break;
                }
            }

            std::cout << "Event thread stopped" << std::endl;
        });
    }

    void stop() {
        if (!running) return;

        // Сначала устанавливаем флаг остановки
        stop_requested = true;
        running = false;

        // Ждем немного, чтобы колбэки увидели флаг
        std::this_thread::sleep_for(std::chrono::milliseconds(50));

        // Затем отменяем передачи
        for (auto& transfer : transfers) {
            if (transfer) {
                libusb_cancel_transfer(transfer);
            }
        }

        // Ждем завершения потока событий
        if (event_thread.joinable()) {
            event_thread.join();
        }

        // Обрабатываем оставшиеся события
        timeval tv = {0, 10000};
        for (int i = 0; i < 10; i++) {
            if (libusb_handle_events_timeout_completed(ctx, &tv, nullptr) != 0) {
                break;
            }
        }
    }

    void close() {
        for (auto& transfer : transfers) {
            if (transfer) {
                libusb_free_transfer(transfer);
            }
        }
        transfers.clear();
        buffers.clear();

        if (handle) {
            libusb_release_interface(handle, AUDIO_INTERFACE);
            libusb_release_interface(handle, HID_INTERFACE);
            libusb_close(handle);
            handle = nullptr;
        }
    }
};

int main() {
    DawnProDriver driver;

    std::cout << "=== Moondrop Dawn Pro Driver Test ===" << std::endl;

    if (!driver.init()) {
        std::cerr << "Failed to initialize libusb" << std::endl;
        return 1;
    }

    if (!driver.open_and_claim()) {
        std::cerr << "Failed to open device" << std::endl;
        return 1;
    }

    // Тестируем S16_LE на 48kHz (самый простой вариант)
    std::cout << "\n--- Testing S16_LE @ 48kHz ---" << std::endl;
    if (!driver.set_audio_format(48000, 0)) {
        std::cerr << "Failed to set format" << std::endl;
        return 1;
    }

    if (!driver.setup_transfers()) {
        std::cerr << "Failed to setup transfers" << std::endl;
        return 1;
    }

    driver.start();

    std::cout << "Playing for 5 seconds... Press Ctrl+C to stop early." << std::endl;
    std::this_thread::sleep_for(std::chrono::seconds(5));

    driver.stop();
    driver.close();

    std::cout << "\nTest completed. Check LED color:" << std::endl;
    std::cout << "- Red: 44.1K-96K (correct for 48kHz S16_LE)" << std::endl;
    std::cout << "- Green: 174K-192K" << std::endl;
    std::cout << "- Blue: 352.8K-384K" << std::endl;

    return 0;
}