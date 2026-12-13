# Third-Party Libraries & Native Build Configuration

This document lists the third-party libraries bundled or used in **USB Husk Player**, their licenses, exact upstream versions/commits, and the build configurations used to compile the prebuilt native shared libraries in `app/src/main/jniLibs/<abi>/`.

---

## Prebuilt Native Libraries Summary

All prebuilt `.so` binaries in `app/src/main/jniLibs/` (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) are built from **unmodified upstream sources** using **Android NDK `27.0.12077973`** (LLVM/Clang 18.0.1) with **16 KB ELF page-size alignment** (`-Wl,-z,max-page-size=16384`).

| Library | Version / Commit | License | Upstream Source | Local Patches | Bundled Binaries (`app/src/main/jniLibs/<abi>/`) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **FFmpeg** | `N-122481-g7379539685` (`7379539685`) | LGPL-2.1-or-later | [FFmpeg/FFmpeg](https://github.com/FFmpeg/FFmpeg) | None | `libavcodec.so`, `libavdevice.so`, `libavfilter.so`, `libavformat.so`, `libavutil.so`, `libswresample.so`, `libswscale.so` |
| **libusb** | `1.0.30` (`c4742e57`) | LGPL-2.1-or-later | [libusb/libusb](https://github.com/libusb/libusb) | None | `libusb-1.0.so` |
| **TagLib** | `2.2.0` (`c43d2b3`) | LGPL-2.1-or-later OR MPL-1.1 | [taglib/taglib](https://github.com/taglib/taglib) | None | `libtag.so` |

> **Note on FFmpeg licensing:** FFmpeg is built as shared libraries (`--enable-shared`) **without** `--enable-gpl` or `--enable-nonfree`, making the bundled FFmpeg binaries **LGPL-2.1-or-later**.

---

## 1. FFmpeg (`N-122481-g7379539685`)

- **Upstream commit:** `7379539685`
- **Target API level:** `21`
- **ABIs:** `arm64-v8a`, `armeabi-v7a`, `x86` (`--disable-asm`), `x86_64`
- **Key configure options:**
  - Shared libraries only (`--enable-shared --disable-static --enable-pic --enable-cross-compile`)
  - Minimal footprint (`--disable-everything --disable-doc --disable-symver`)
  - Enabled modules: `avcodec`, `avformat`, `avfilter`, `swresample`, `avdevice`
  - Protocols: `file`, `pipe`
  - Filters: `aresample`, `volume`, `aformat`
  - Decoders: `mp3`, `flac`, `aac`, `pcm_s16le`, `pcm_s24le`, `pcm_s32le`, `vorbis`, `opus`, `alac`, `ape`
  - Demuxers: `mp3`, `flac`, `aac`, `wav`, `ogg`, `opus`, `dsf`, `dts`, `ac3`, `eac3`, `m4a`, `ape`, `mpc`, `tta`, `wv`, `avi`, `matroska`, `mov`, `image2`
  - Parsers: `mpegaudio`, `aac`, `flac`, `opus`, `vorbis`

### Reproducible Build Script

```bash
#!/bin/bash
set -e

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK 27.0.12077973}"
API_LEVEL=21
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64"
SYSROOT="$TOOLCHAIN/sysroot"
OUT_ROOT="$(pwd)/ffmpeg_android_out"

for ARCH in arm64 armv7a x86 x86_64; do
    EXTRA_CONF=""
    case "$ARCH" in
        arm64)  TARGET="aarch64-linux-android";    FF_ARCH="aarch64"; FF_CPU="armv8-a"; ABI="arm64-v8a" ;;
        armv7a) TARGET="armv7a-linux-androideabi"; FF_ARCH="arm";     FF_CPU="armv7-a"; ABI="armeabi-v7a" ;;
        x86)    TARGET="i686-linux-android";       FF_ARCH="x86";     FF_CPU="i686";    ABI="x86"; EXTRA_CONF="--disable-asm" ;;
        x86_64) TARGET="x86_64-linux-android";     FF_ARCH="x86_64";  FF_CPU="x86-64";  ABI="x86_64" ;;
    esac

    make clean || true

    ./configure \
        --prefix="$OUT_ROOT/$ABI" \
        --target-os=android \
        --arch="$FF_ARCH" \
        --cpu="$FF_CPU" \
        --cc="$TOOLCHAIN/bin/${TARGET}${API_LEVEL}-clang" \
        --cxx="$TOOLCHAIN/bin/${TARGET}${API_LEVEL}-clang++" \
        --ar="$TOOLCHAIN/bin/llvm-ar" \
        --strip="$TOOLCHAIN/bin/llvm-strip" \
        --sysroot="$SYSROOT" \
        --extra-cflags="-O3 -fPIC -DANDROID" \
        --extra-ldflags="-Wl,-z,max-page-size=16384" \
        --enable-shared \
        --disable-static \
        --enable-pic \
        --enable-cross-compile \
        --disable-everything \
        --disable-doc \
        --disable-symver \
        $EXTRA_CONF \
        --enable-avcodec \
        --enable-avformat \
        --enable-avfilter \
        --enable-swresample \
        --enable-avdevice \
        --enable-protocol=file,pipe \
        --enable-filter=aresample,volume,aformat \
        --enable-decoder=mp3,flac,aac,pcm_s16le,pcm_s24le,pcm_s32le,vorbis,opus,alac,ape \
        --enable-demuxer=mp3,flac,aac,wav,ogg,opus,dsf,dts,ac3,eac3,m4a,ape,mpc,tta,wv,avi,matroska,mov,image2 \
        --enable-parser=mpegaudio,aac,flac,opus,vorbis

    make -j"$(nproc)"
    make install
done
```

---

## 2. libusb (`1.0.30`)

- **Upstream commit:** `c4742e57` (`LIBUSB_API_VERSION = 0x0100010C`, `LIBUSB_NANO = 12008`)
- **Target API level:** `21`
- **ABIs:** `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`
- **Key configure & link options:**
  - `--enable-shared --disable-static --disable-udev`
  - `CFLAGS="-O3 -fPIC -DANDROID --sysroot=$SYSROOT"`
  - `LDFLAGS="-Wl,-z,max-page-size=16384 --sysroot=$SYSROOT"`
  - `make AM_LDFLAGS="-avoid-version"` (produces unversioned `libusb-1.0.so` required by Android)
  - Stripped with `llvm-strip --strip-unneeded`

### Reproducible Build Script

```bash
#!/bin/bash
set -e

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK 27.0.12077973}"
API_LEVEL=21
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64"
SYSROOT="$TOOLCHAIN/sysroot"
SRC_DIR="$(pwd)"
OUT_ROOT="$(pwd)/libusb_android_out"

# If building from a git checkout, run ./autogen.sh (or ./bootstrap.sh) first.
for ABI in arm64-v8a armeabi-v7a x86 x86_64; do
    case "$ABI" in
        arm64-v8a)   TARGET="aarch64-linux-android" ;;
        armeabi-v7a) TARGET="armv7a-linux-androideabi" ;;
        x86)         TARGET="i686-linux-android" ;;
        x86_64)      TARGET="x86_64-linux-android" ;;
    esac

    BUILD_DIR="$SRC_DIR/build_$ABI"
    rm -rf "$BUILD_DIR"
    mkdir -p "$BUILD_DIR"
    cd "$BUILD_DIR"

    "$SRC_DIR/configure" \
        --host="$TARGET" \
        --prefix="$OUT_ROOT/$ABI" \
        --enable-shared \
        --disable-static \
        --disable-udev \
        CC="$TOOLCHAIN/bin/${TARGET}${API_LEVEL}-clang" \
        CXX="$TOOLCHAIN/bin/${TARGET}${API_LEVEL}-clang++" \
        NM="$TOOLCHAIN/bin/llvm-nm" \
        AR="$TOOLCHAIN/bin/llvm-ar" \
        RANLIB="$TOOLCHAIN/bin/llvm-ranlib" \
        CFLAGS="-O3 -fPIC -DANDROID --sysroot=$SYSROOT" \
        LDFLAGS="-Wl,-z,max-page-size=16384 --sysroot=$SYSROOT" \
        --with-sysroot="$SYSROOT"

    make AM_LDFLAGS="-avoid-version" -j"$(nproc)"
    make install
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT_ROOT/$ABI/lib/libusb-1.0.so"
    cd "$SRC_DIR"
done
```

---

## 3. TagLib (`2.2.0`)

- **Upstream commit:** `c43d2b3` (cloned with `--recurse-submodules` for bundled `utfcpp`)
- **Target API level:** `31`
- **STL:** `c++_shared`
- **ABIs:** `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`
- **Key CMake options:**
  - `-DBUILD_SHARED_LIBS=ON -DBUILD_TESTING=OFF -DENABLE_STATIC_RUNTIME=OFF`
  - `-DCMAKE_BUILD_TYPE=Release`
  - `-DCMAKE_CXX_FLAGS="-O3 -fPIC -DNDEBUG -ffunction-sections -fdata-sections -std=c++17"`
  - `-DCMAKE_SHARED_LINKER_FLAGS="-Wl,-O3 -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--sort-section=alignment"`
  - `-DWITH_ZLIB=ON -DWITH_MP4=ON -DWITH_MP3=ON -DWITH_FLAC=ON -DWITH_OGG=ON -DWITH_WAV=ON -DWITH_COVER_ART=ON`
  - Stripped with `llvm-strip --strip-unneeded`

### Reproducible Build Script

```bash
#!/bin/bash
set -e

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK 27.0.12077973}"
ANDROID_API=31
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64"
SRC_DIR="$(pwd)/taglib_src"
BUILD_ROOT="$(pwd)/taglib_build_root"
OUT_ROOT="$(pwd)/taglib_android_out"

# Clone once:
# git clone --depth 1 --branch master --recurse-submodules https://github.com/taglib/taglib.git "$SRC_DIR"

CFLAGS="-O3 -fPIC -DNDEBUG -ffunction-sections -fdata-sections"
LDFLAGS="-Wl,-O3 -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--sort-section=alignment"

for ABI in arm64-v8a armeabi-v7a x86 x86_64; do
    BUILD_DIR="$BUILD_ROOT/$ABI"
    INSTALL_DIR="$BUILD_ROOT/install_$ABI"
    mkdir -p "$BUILD_DIR"

    cmake -S "$SRC_DIR" -B "$BUILD_DIR" \
        -G "Unix Makefiles" \
        -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$ABI" \
        -DANDROID_PLATFORM="android-$ANDROID_API" \
        -DANDROID_STL=c++_shared \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_INSTALL_PREFIX="$INSTALL_DIR" \
        -DBUILD_SHARED_LIBS=ON \
        -DBUILD_TESTING=OFF \
        -DENABLE_STATIC_RUNTIME=OFF \
        -DCMAKE_CXX_FLAGS="$CFLAGS -std=c++17" \
        -DCMAKE_C_FLAGS="$CFLAGS" \
        -DCMAKE_SHARED_LINKER_FLAGS="$LDFLAGS" \
        -DWITH_ZLIB=ON \
        -DWITH_MP4=ON -DWITH_MP3=ON -DWITH_FLAC=ON -DWITH_OGG=ON -DWITH_WAV=ON -DWITH_COVER_ART=ON

    cmake --build "$BUILD_DIR" -j"$(nproc)"
    cmake --install "$BUILD_DIR"

    mkdir -p "$OUT_ROOT/$ABI"
    cp "$INSTALL_DIR/lib/libtag.so" "$OUT_ROOT/$ABI/"
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT_ROOT/$ABI/libtag.so"
done
```

---

## Kotlin / JVM Dependencies

Declared in `gradle/libs.versions.toml` and `app/build.gradle.kts`:

| Library | Version | License |
| :--- | :--- | :--- |
| AndroidX Core KTX / AppCompat / Activity / Lifecycle / DocumentFile / Media | See `gradle/libs.versions.toml` | Apache-2.0 |
| Jetpack Compose BOM (`ui`, `graphics`, `material3`, `material-icons-extended`) | `2024.10.00` | Apache-2.0 |
| AndroidX Navigation Compose | `2.8.5` | Apache-2.0 |
| AndroidX Room (`room-runtime`, `room-compiler`) | `2.7.2` | Apache-2.0 |
| Gson | `2.10.1` | Apache-2.0 |
| OkHttp | `4.12.0` | Apache-2.0 |
| Apache Commons Net | `3.11.1` | Apache-2.0 |
| JUnit 4 | `4.13.2` | EPL-1.0 |
