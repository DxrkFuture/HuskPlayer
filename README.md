[English](README.md) | [Русский](README.ru.md)

# USB Husk Player

**USB Husk Player** (*Husk Player*) is an Android audio player built around a native C++ audio engine that streams PCM directly to external USB Audio Class (UAC1 / UAC2) DACs via `libusb`, bypassing the Android system audio mixer and OS-level resampling.

When no USB DAC is attached, playback automatically switches to **AAudio** (speakers, Bluetooth, or wired output), while preserving a unified 64-bit floating-point DSP pipeline, network streaming, and local library management.

---

## Features

### Direct USB Audio & Output Engine
- **USB Husk Audio Core (`libusb-1.0`)**: Parses UAC1 and UAC2 USB descriptors (AudioControl, AudioStreaming, Clock Source, Clock Selector, Terminals, Feature Unit) and streams audio over isochronous USB transfers using an Android `UsbDeviceConnection` file descriptor.
- **Bit-Perfect Signal Path**: Matches the DAC's native sample rate and bit depth (`PCM_S16_LE`, `PCM_S24_3LE` via `S32 → S24_3LE` wire packing, `PCM_S24_LE`, `PCM_S32_LE`, `PCM_F32`) and skips `libswresample` when source and device parameters match and DSP/gain are bypassed.
- **Asynchronous USB Feedback**: Reads USB isochronous feedback endpoints to adapt transfer pacing to the DAC clock.
- **Lock-Free Audio Buffering**: Uses a single-producer/single-consumer (`AudioRingBuffer`) ring buffer with configurable playback buffer duration (50–2000 ms).
- **Hardware & Software Gain**: Resets USB Feature Unit mute/unity state on initialization and supports software volume control (0–200%) with smooth fade-in/fade-out on pause and track changes to avoid hardware clicks.
- **Automatic AAudio Fallback**: Falls back to Android's native `AAudio` output (Float32 with PCM16 fallback) when a USB DAC is absent or disconnected, automatically pausing on USB detach and reopening on route changes.
- **Live Signal Path Inspector**: Displays source stream specs, active resampler (`libswresample`) status, `S32 → S24_3LE` packing, DSP chain summary, active output device, supported DAC sample rates, and buffer size.

### Modular DSP & AutoEQ
- **64-bit Floating-Point DSP Pipeline**: Processes audio in `double` precision inside the native decode thread before final wire packing.
- **Per-Route Automatic Profiles**: Maintains separate DSP chains for **USB DAC**, **Speakers**, **Bluetooth**, and **Wired** outputs, switching automatically via `AudioDeviceCallback` and active output detection.
- **10 Reorderable Processing Modules**:
  - **Preamp** (-18 dB to +18 dB with smoothed gain transitions)
  - **Parametric EQ / AutoEQ** (biquad Peaking, Low Shelf, and High Shelf filters)
  - **Subsonic Cut (HPF)** (12 or 24 dB/oct high-pass filter, 30–220 Hz)
  - **Harmonic Bass** (psychoacoustic 2nd/3rd harmonic bass synthesis)
  - **Speaker Clarity** (~950 Hz boxiness reduction + >7.5 kHz high-frequency shelf)
  - **Stereo Stage & Balance** (split-band stereo width, mono bass below cutoff, L/R balance, full mono mode)
  - **Crossfeed** (Meier/Bauer headphone crossfeed with 700 Hz LPF and delay)
  - **Reverb** (Freeverb engine with 8 comb and 4 allpass filters per channel)
  - **Tube Warmth** (asymmetric `tanh` saturation with DC blocker)
  - **Limiter / Soft-Clipper** (peak limiter with configurable threshold, release, and soft-knee clipping)
- **Built-in & Custom Chain Presets**: Includes *Speakers Pro*, *Speakers (Soft)*, *Bit-Perfect (Pure)*, *Headphones (Studio)*, *Warm Analog*, and *Concert Hall*, plus saving, overwriting, editing, and deleting user presets.
- **AutoEQ Integration**: Downloads and caches the AutoEQ headphone database (`INDEX.md`, frequency response CSVs, and `ParametricEQ.txt`), matches headphones to the AutoEQ target curve or another headphone model, plots interactive frequency response graphs (Original, Target, EQ Curve, Predicted), imports `ParametricEQ.txt` from text or clipboard, and provides an interactive multi-band EQ editor.

### Network Streaming
Custom FFmpeg `AVIOContext` bridged via JNI to `OkHttp` and Apache Commons Net `FTPClient`, with HTTP `Range` seeking, `.m3u`/`.pls` playlist resolution, and live ICY stream metadata updates:
- **Radio Browser**: Search and filter stations from `radio-browser.info` mirrors by codec (including FLAC Hi-Res), country, and genre/tag; sort by popularity, rating, bitrate, name, or recent activity.
- **Direct Radio**: Manual Icecast / HTTP / HTTPS audio stream URLs.
- **OpenSubsonic**: Connects to Navidrome, Subsonic, Airsonic, and Gonic servers (API `1.16.1` with salted MD5 token authentication), browsing by Artists, Albums, and Folders with raw audio streaming and cover art loading.
- **WebDAV**: Browse HTTP/HTTPS directories (`PROPFIND`) with optional Basic Auth and stream remote audio files.
- **FTP**: Browse remote directories in UTF-8 passive mode and stream audio in binary mode.

### Local Library & Playback
- **FFmpeg Decoding & TagLib Metadata**: Decodes local PCM formats via FFmpeg (`libavformat`/`libavcodec`) and reads tags and embedded cover art via TagLib and FFmpeg. Background foreground service (`MediaScannerService`) indexes configured folders (`mp3`, `flac`, `wav`, `ogg`, `m4a`, `aac`, `dsf` scanned; remote browser also lists `opus`, `alac`, `ape`, `wv`, `dff`, `tta`, `mpc` — note that native DSD decoding is not yet implemented in `AudioDecoder`).
- **Library Organization**: Separate tabs for **Tracks**, **Favorites**, **Playlists** (create, rename, add/remove tracks), **Folders**, and **Streaming**, with sorting (by name, date, quality), Hi-Res and format filters, and quick scroll to the active track.
- **Search**: Full-text search across tracks, artists, and albums with persistent search history.
- **Player & Background Playback**:
  - Full-screen player with ambient blurred artwork, cover-derived dynamic accents, swipeable cover pager, seekbar, queue sheet, shuffle, repeat (`OFF` / `ALL` / `ONE`), and detailed file info dialog.
  - Persistent mini-player with vertical drag-to-expand and horizontal swipe-to-skip gestures.
  - Foreground `AudioPlaybackService` with `MediaSessionCompat`, lockscreen/Bluetooth media controls, and audio focus handling.

### Backup, Localization & Diagnostics
- **Onboarding Wizard**: 4-step initial setup (Language, Audio Device, Music Folder, Library Scan) with one-tap backup restore.
- **Backup & Restore**: Automatic debounced local backup to `Internal Storage/HuskPlayer` (observed via Room `InvalidationTracker`) and manual export/import of ZIP archives containing settings, track metadata, playlists, favorites, EQ profiles, DSP chains/presets, and cached covers.
- **Localization**: In-app switching between System default, English, and Russian.
- **Debug Tools**: Toggleable file logging (`HuskPlayer-debug.log`), log sharing via `FileProvider`, and bug report email composer in debug/beta builds.

---

## Screenshots

| Library | Now Playing (USB DAC) | Signal Path |
| :---: | :---: | :---: |
| ![Library](screenshots/en/library.png) | ![Now Playing USB DAC](screenshots/en/player-usb-dac.png) | ![Signal Path](screenshots/en/signal-path.png) |

| DSP Processing Chain | AutoEQ & Equalizer | Streaming |
| :---: | :---: | :---: |
| ![DSP Chain](screenshots/en/dsp-chain.png) | ![AutoEQ and Equalizer](screenshots/en/autoeq.png) | ![Streaming](screenshots/en/streaming.png) |

---

## Tech Stack & Architecture

### Languages & Frameworks
- **UI & Application Layer**: Kotlin `2.1.10`, Jetpack Compose (Material 3, Navigation Compose `2.8.5`), Coroutines, AppCompat (`AppCompatDelegate` per-app locales).
- **Persistence**: AndroidX Room `2.7.2` (with KSP), Gson `2.10.1`.
- **Networking**: OkHttp `4.12.0`, Apache Commons Net `3.11.1`.
- **Native Audio Core**: C++14 (`native-audio` shared library via CMake `3.22.1` and Android NDK `27.0.12077973`), JNI.
- **Prebuilt Native Libraries** (`app/src/main/jniLibs/<abi>/`):
  - **FFmpeg** (`libavcodec`, `libavformat`, `libavutil`, `libavfilter`, `libavdevice`, `libswresample`, `libswscale`) — container demuxing, audio decoding, and resampling.
  - **libusb 1.0** (`libusb-1.0`) — direct USB Host isochronous transfers and UAC descriptor parsing.
  - **TagLib** (`libtag`) — audio tag and embedded cover extraction.
  - **AAudio** — native Android low-latency audio output fallback.

### High-Level Architecture

```text
+-------------------------------------------------------------------+
|                        Jetpack Compose UI                         |
|  LibraryScreen · SearchScreen · ProcessingScreens · AutoEqScreen  |
|  PlayerScreen · StreamingTab · SettingsScreen · SetupScreen       |
+---------------------------------+---------------------------------+
                                  |
+---------------------------------v---------------------------------+
|                    Kotlin Controllers & Services                  |
|  PlayerController · GlobalUtils · DspChainManager · DspManager    |
|  AudioPlaybackService (MediaSession) · MediaScannerService        |
|  NetworkStreamBridge (OkHttp / FTP) · BackupManager · Room DB     |
+---------------------------------+---------------------------------+
                                  | JNI (NativeAudioPlayer / StreamBridgeJni)
+---------------------------------v---------------------------------+
|                    Native C++ Audio Core (libnative-audio.so)     |
|  AudioDecoder (FFmpeg + custom AVIOContext + libswresample)       |
|       -> AudioFilter / DspChainEngine (64-bit float DSP)          |
|       -> AudioOutput                                              |
|            ├── UsbAudioEnhancedDriver (libusb-1.0, UAC1/UAC2)     |
|            └── AAudioStream (system speakers / Bluetooth / wired) |
+-------------------------------------------------------------------+
```

---

## Build & Run

### Requirements
- **Android Studio** (supporting AGP `8.7.2` and Gradle `8.9`) or command-line Android SDK tools.
- **JDK 11** (configured via `JavaVersion.VERSION_11`).
- **Android SDK**:
  - Compile SDK: `35`
  - Target SDK: `34`
  - Min SDK: `26` (Android 8.0)
- **Android NDK**: `27.0.12077973`
- **CMake**: `3.22.1`
- **Supported ABIs**: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` (prebuilt `.so` libraries and headers are included in the repository).

### Configuration
1. Make sure `local.properties` exists in the project root and points to your Android SDK installation:
   ```properties
   sdk.dir=/path/to/your/Android/Sdk
   ```
2. Install **NDK 27.0.12077973**, **CMake 3.22.1**, and **Android SDK Platform 35** via Android Studio SDK Manager or `sdkmanager`.
3. No external API keys or signing secrets are required for local builds (`release` and `beta` build types use the standard debug signing config by default).

### Build Commands
Run Gradle from the repository root:

```bash
# Build debug APKs (split by ABI + universal APK)
./gradlew assembleDebug

# Build beta APKs (applicationIdSuffix = ".beta", versionNameSuffix = "-beta")
./gradlew assembleBeta

# Build release APKs (R8 minification and resource shrinking enabled)
./gradlew assembleRelease

# Run local JVM unit tests
./gradlew test

# Install debug build on a connected Android device
./gradlew installDebug
```

Built APKs are placed under `app/build/outputs/apk/<variant>/` and named `usb_husk_audioplayer-<abi>-<versionName>.apk` (including a `universal` APK).

---

## License & Third-Party Libraries

**USB Husk Player** is licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE) for details.

Prebuilt native `.so` libraries (`FFmpeg`, `libusb 1.0`, `TagLib`) are built from unmodified upstream sources. Exact upstream commits, licenses, and reproducible build scripts are documented in [THIRD_PARTY.md](THIRD_PARTY.md).
