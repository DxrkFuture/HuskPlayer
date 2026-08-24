cmake_minimum_required(VERSION 3.10.2)
project("native-audio")

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Глобально для всех библиотек в проекте
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")


# Пути к библиотекам и заголовкам
set(LIBUSB_INCLUDE_DIR ${CMAKE_SOURCE_DIR}/include/libusb-1.0)
set(TAGLIB_INCLUDE_DIR ${CMAKE_SOURCE_DIR}/include/taglib)
set(FFMPEG_INCLUDE_DIR ${CMAKE_SOURCE_DIR}/include/ffmpeg)

# Путь к prebuilt библиотекам
set(PREBUILT_DIR ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})

# FFmpeg библиотеки
set(AVCODEC_LIB ${PREBUILT_DIR}/libavcodec.so)
set(AVFORMAT_LIB ${PREBUILT_DIR}/libavformat.so)
set(AVUTIL_LIB ${PREBUILT_DIR}/libavutil.so)
set(SWRESAMPLE_LIB ${PREBUILT_DIR}/libswresample.so)
set(AVFILTER_LIB ${PREBUILT_DIR}/libavfilter.so)

# LibUSB (статический)
set(LIBUSB_LIB ${PREBUILT_DIR}/libusb-1.0.so)
set(TAGLIB_LIB ${PREBUILT_DIR}/libtag.so)

# Проверяем существование библиотек
if(NOT EXISTS ${AVCODEC_LIB})
    message(FATAL_ERROR "libavcodec.so not found at: ${AVCODEC_LIB}")
endif()
if(NOT EXISTS ${AVFORMAT_LIB})
    message(FATAL_ERROR "libavformat.so not found at: ${AVFORMAT_LIB}")
endif()
if(NOT EXISTS ${AVUTIL_LIB})
    message(FATAL_ERROR "libavutil.so not found at: ${AVUTIL_LIB}")
endif()
if(NOT EXISTS ${SWRESAMPLE_LIB})
    message(FATAL_ERROR "libswresample.so not found at: ${SWRESAMPLE_LIB}")
endif()
if(NOT EXISTS ${AVFILTER_LIB})
    message(FATAL_ERROR "libavfilter.so not found at: ${AVFILTER_LIB}")
endif()
if(NOT EXISTS ${LIBUSB_LIB})
    message(FATAL_ERROR "libusb-1.0.so not found at: ${LIBUSB_LIB}")
endif()
if(NOT EXISTS ${TAGLIB_LIB})
    message(FATAL_ERROR "libtag.so not found at: ${TAGLIB_LIB}")
endif()

# Наш нативный модуль
add_library(native-audio SHARED
        native-lib.cpp
        AudioDecoder.cpp
        AudioOutput.cpp
        AudioFilter.cpp
        AudioMetadata.cpp
        UsbAudioDriver.cpp)

target_include_directories(native-audio PRIVATE
        ${LIBUSB_INCLUDE_DIR}
        ${FFMPEG_INCLUDE_DIR}
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${TAGLIB_INCLUDE_DIR})

target_link_options(native-audio PRIVATE "-Wl,-z,max-page-size=16384")

find_library(log-lib log)

target_link_libraries(native-audio
        ${AVCODEC_LIB}
        ${AVFORMAT_LIB}
        ${AVUTIL_LIB}
        ${SWRESAMPLE_LIB}
        ${AVFILTER_LIB}
        ${LIBUSB_LIB}
        ${TAGLIB_LIB}
        android
        dl
        ${log-lib})

# Указываем флаги компиляции
target_compile_options(native-audio PRIVATE
#        -Wno-format # скрывает %ld/%d мисматчи (актуально для 32/64-bit PTS)
#        -Wno-switch # скрывает неполные switch по enum
)