# 🎵 Element

<div align="center">

![Platform](https://img.shields.io/badge/Platform-Android%20(API%2028--36)-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0+-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose%20%26%20Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)
![Audio Engine](https://img.shields.io/badge/Audio-Media3%20%2B%20C%2B%2B17%20DSP-FF6F00?style=for-the-badge)
![Built With](https://img.shields.io/badge/Built%20with-Google%20Antigravity-111114?style=for-the-badge&logo=google&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-blue?style=for-the-badge)

<p align="center">
  <b>Element</b> is a modern, high-performance Android music player crafted with <b>Jetpack Compose</b>, <b>AndroidX Media3</b>, and a native <b>C++17 DSP</b> audio engine. Built for locked 120 FPS navigation, instant online streaming &amp; offline playback, algorithm-driven discovery, Spotify-style FIFO queueing, adaptive Dark &amp; Light themes, and 100% ad-free personal listening.
</p>

<p align="center">
  <i>Created by <b>Shahbaz Ashraf</b> — developed with the assistance of <b>Google Antigravity</b>.</i>
</p>

</div>

---

## ✨ Key Features

### 🏠 Home & Dynamic Discovery
- **Algorithm-Driven Speed Dial**: A 3×3 paged grid (3 pages + dedicated Shuffle tile) backed by a 50-track dynamic pool that automatically interleaves fresh algorithm recommendations and hotlist picks with your live listening history, most-played tracks, and favorites. Includes a profile avatar header and a full-screen Speed Dial grid with **Shuffle All**.
- **Quick Picks & Jump Back In**: Instant horizontal radio shelves and personalized track lists powered by an on-device recommendation engine.
- **Explore, Moods & Genres**: Staggered mood and genre boards, trending charts, and personalized taste onboarding filters.

### 📋 Smart Queue & Playback Controls
- **Spotify-Style FIFO "Add to Queue"**: Queue multiple tracks sequentially up next right after the currently playing song — available from 3-dot menus across Home, Search, and Playlists, as well as via **long-press (hold)** on Speed Dial tiles, Quick Picks rows, and Explore cards.
- **Interactive Queue Sheet**: Automatically scrolls to the currently playing track when opened, highlights it with a crisp theme-adaptive 4-sided rounded outline, supports swipe-to-remove, and features smooth continuous multi-row drag-and-drop reordering.
- **Reliable Shuffle & Repeat**: Direct queue shuffling with restore support, plus Repeat Off, Repeat All, and infinite Repeat One modes.

### 🎧 Audio Engine & Studio Lab
- **Media3 + Native C++17 DSP**: Powered by AndroidX Media3 (`ExoPlayer` + FFmpeg decoder) with custom native C++17 audio processors delivering a 10-band ISO equalizer, Studio Master clarity preset, dynamic sub-bass, stereo widener/spatializer, reverb, ReplayGain volume normalization, and Bit-Perfect USB DAC routing.
- **Dual-Deck AutoMix Crossfade**: Seamless equal-power transitions between tracks with configurable blend styles (`SilkBlend`, `BassSwap`, `FilterSweep`, `Dampen`, `EqualPower`) while keeping manual skips crisp and immediate.
- **DualBud & SyncPlay**: Play two independent streams simultaneously (left/right earbud routing) or host/join synchronized multi-device listening rooms over local Wi-Fi via NSD.

### 🎨 Visuals, Offline & Privacy
- **Adaptive Dark & Light Themes + 6 Now Playing Styles**: Full Material 3 dark and light mode support with customizable Now Playing layouts (Radial Dial, Turntable Vinyl, Editorial Poster, Timeline Waveform, Lyrics Stage, and Classic Modern).
- **Offline Downloads & Synced Lyrics**: High-speed offline caching, MP3/M4A export to device storage, offline HD artwork archival, and real-time synced `.lrc` lyrics with multi-script transliteration.
- **Android TV Support**: Dedicated leanback TV interface and QR mobile remote control.
- **Privacy-First & Completely Independent**: Zero ads, zero analytics/tracking, zero telemetry, and no third-party update servers (`com.element.music`).

---

## 🏗️ Architecture & Tech Stack

**Element** follows **Clean Architecture** and **MVVM** with Unidirectional Data Flow (UDF).

| Layer | Technologies / Libraries |
| :--- | :--- |
| **Language** | [Kotlin 2.0+](https://kotlinlang.org/) (Coroutines, StateFlow, Flow) |
| **UI Toolkit** | [Jetpack Compose](https://developer.android.com/jetpack/compose) with Material 3 & Strong Skipping Mode |
| **Performance** | [AndroidX Baseline Profiles](https://developer.android.com/topic/performance/baselineprofiles/overview) (AOT compilation for smooth 120 FPS UI) |
| **Media & Audio Core** | [AndroidX Media3](https://developer.android.com/guide/topics/media/media3) (`ExoPlayer`, `MediaSession`, `MediaController`) + FFmpeg Decoder |
| **DSP Audio Engine** | Native **C++17** via CMake 3.22.1 & Android NDK (`AudioEngine` DSP chain) |
| **Dependency Injection** | [Hilt](https://developer.android.com/training/dependency-injection/hilt-android) with KSP |
| **Local Storage** | [Room Database](https://developer.android.com/training/data-storage/room) & Jetpack DataStore Preferences |
| **Networking & Paging** | [OkHttp3](https://square.github.io/okhttp/), Paging 3 & Progressive Range Streaming |
| **Image Loading** | [Coil Compose](https://coil-kt.github.io/coil/) (Hardware Bitmaps & Disk Caching) |
| **Background Tasks** | [AndroidX WorkManager](https://developer.android.com/topic/libraries/architecture/workmanager) |

---

## 📁 Project Structure

```text
Element/
├── app/
│   ├── src/
│   │   ├── main/
│   │   │   ├── cpp/                 # Native C++17 DSP audio engine & CMakeLists.txt
│   │   │   ├── java/.../
│   │   │   │   ├── data/            # Room DAOs, Entities, Repositories, Lyrics & Online APIs
│   │   │   │   ├── di/              # Hilt Dependency Injection modules
│   │   │   │   ├── dualbud/         # Independent dual-channel earbud playback
│   │   │   │   ├── playback/        # Media3 MusicController, Service, Crossfade & Queue engine
│   │   │   │   ├── sync/            # Local Wi-Fi NSD multi-device SyncPlay
│   │   │   │   ├── tv/              # Android TV leanback experience
│   │   │   │   ├── ui/              # Jetpack Compose screens, Now Playing styles & Audio Lab
│   │   │   │   └── util/            # Artwork, tag helpers & audio utilities
│   │   │   └── res/                 # Adaptive icons, drawables, themes & XML configs
│   │   └── test/                    # Unit test suite
│   └── build.gradle.kts             # Application ID: com.element.music (minSdk 28, targetSdk 36)
├── gradle/                          # Gradle Wrapper & Version Catalog (libs.versions.toml)
├── LICENSE                          # MIT License
└── README.md
```

---

## 🚀 Getting Started

### Prerequisites
- **Android Studio** Ladybug (2024.2.1+) or newer
- **JDK 17** or **JDK 21** (or Android Studio Embedded JBR)
- **Android SDK**:
  - `compileSdk`: **36**
  - `minSdk`: **28** (Android 9.0+)
  - `targetSdk`: **36**
  - **CMake 3.22.1** & **Android NDK** (via SDK Manager)

### Build from Source

1. **Clone the repository:**
   ```bash
   git clone https://github.com/shebi067/Element.git
   cd Element
   ```

2. **Build the Debug APK:**
   ```bash
   ./gradlew assembleDebug
   ```

3. **Build the Optimized Release APK (R8 minified):**
   ```bash
   ./gradlew assembleRelease
   ```
   The release APK is generated under `app/build/outputs/apk/release/`.

4. **Run Unit Tests:**
   ```bash
   ./gradlew testDebugUnitTest
   ```

---

## 👨‍💻 Author & Credits

- **Developer:** **Shahbaz Ashraf**
- **AI Development Assistant:** Built with the assistance of **Google Antigravity** — used throughout development for architecture refinement, Jetpack Compose UI/UX design, Media3 queue & playback engineering, DSP debugging, and release optimization.

---

## 📄 License

This project is licensed under the [MIT License](LICENSE).
