<div align="center">
  <h1>RecorderX</h1>
  <p>A resilient, open-source Android screen recorder featuring a Liquid-Glass UI, hardware-accelerated encoding, zero telemetry, and automated fallback protection.</p>
  <img src=".github/assets/iconz.png" width="256" height="256" />
  <br>

  [![Latest Version](https://img.shields.io/badge/Version-v3.2.1-FBBF24?style=flat&logo=github&logoColor=white)](https://github.com/snap24/RecorderX/releases)
  ![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat&logo=openjdk&logoColor=white)
  ![Android](https://img.shields.io/badge/API-29%2B-3DDC84?style=flat&logo=android&logoColor=white)
  [![License](https://img.shields.io/badge/License-Apache_2.0-blue?style=flat&logo=apache&logoColor=white)](LICENSE)
  <img alt="GitHub Downloads (all assets, all releases)" src="https://img.shields.io/github/downloads/snap24/RecorderX/total">

</div>

---
<h3>RecorderX is an Android application built for high-fidelity, privacy-first screen capture.</h3>

## Core Features

- **Flexible Resolution & Aspect Scaling:** Supports Native screen capture alongside `4K (UHD)`, `2K (QHD)`, `1080p`, `720p`, and `480p` presets with cross-device aspect-ratio preservation and orientation locking (`Auto`, `Portrait`, `Landscape`).
- **High Refresh Rate & Dynamic FPS:** Captures at `24`, `30`, `60`, `90`, or `120 FPS`, plus `DYN` mode that targets your display's maximum supported refresh rate (such as `144` / `165 FPS`, up to `240 Hz`).
- **Advanced Codecs & Dynamic Bitrate:** Encodes in `H.264 (AVC)`, `H.265 (HEVC)`, or `AV1` with manual bitrates from `4–32 Mbps`, `DYN` bitrate (auto-scaled up to `48 Mbps` by resolution, FPS, and codec), and `VBR`/`CBR` rate control.
- **Audio Capture & Tight A/V Sync:** Records Silence (`OFF`), Microphone (`MIC`), System internal loopback (`SYS`), or mixed (`SYS+MIC`) with audio-video synchronization drift correction and self-healing audio recovery.
- **Complete Offline Privacy:** Declares zero `INTERNET` permission, zero telemetry, and zero ads; external repository/support links only open your browser when tapped.
- **Liquid-Glass UI & Gesture Customizer:** Frosted translucent glass surfaces across cards, dialogs, and floating controls with **Android 12+ cross-window blur**, Day & AMOLED Dark modes, and **12 accent colors** switched by swiping the title bar.
- **Standby Bubble & Facecam Overlay:** Compact `40dp` circular floating bubble with always-on standby support when toggled on, plus a resizable circular/rectangular Facecam overlay (long-press the camera button to switch front/back lenses or lock position).
- **Interactive Screen Brush Tool:** Annotate live on screen during capture with undo/clear and dedicated **Move** and **Cursor** modes that auto-dock the toolbar and keep underlying apps scrollable.
- **Native Notification Controls & Widgets:** Uses standard Android notification action buttons (`Pause`/`Resume`, `Stop`, `Hide`/`Show` while keeping `Hide` state across app opens, plus post-capture thumbnail & `Delete`), alongside a Quick Settings tile and `1x1 Quick Record` / `1x2 Control Center` home screen widgets.
- **Custom Save Location & Naming Templates:** Defaults to `/Movies/RecorderX` with an in-app Storage Access Framework (SAF) folder picker displayed live in the header, plus customizable filename templates (`RecorderX_{timestamp}` default).
- **80-Language Localization:** Full in-app searchable language selector covering System Default and 79 localized language packs.

## Advanced Capabilities

- **Live-Reboot Watchdog:** Self-healing encoder loop catches unexpected MediaCodec/surface failures and restarts encoding seamlessly internally so Android 14+ `MediaProjection` sessions remain valid.
- **Cross-Device Compatibility & SoC Fallback:** Automatically probes device encoder capabilities and alignment constraints, gracefully downgrading codec mode/tier or falling back to compatible profiles (or software AV1 when hardware AV1 is unavailable) without crashing.
- **Display Keep-Awake & RAM Cleanup:** Prevents unexpected screen dimming during capture while automatically cleaning up background resources when cleared safely after recording.

<details>
<summary><h3><b>Interface Gallery</b></h3></summary>
<br>
<div align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.jpeg" width="200" />
  <br><br>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.jpeg" width="200" />
</div>
</details>

## Technical Configuration

- **Video Bitrate:** Manual steps `4, 8, 12, 18, 24, 32 Mbps` plus `DYN` (up to `48 Mbps` auto-scaled), with `VBR` and `CBR` support.
- **Frame Rate:** `24, 30, 60, 90, 120 FPS` plus `DYN` (up to display max Hz, capped at `240 Hz`).
- **Audio Fidelity:** Three AAC encoding tiers (`LOW`: `32 kHz / 64 kbps`, `MID`: `44.1 kHz / 128 kbps`, `MAX`: `48 kHz / 320 kbps`).
- **Storage Path:** Video recordings default to `/Movies/RecorderX` and support any custom folder via Android SAF; screenshots save to `Pictures/RecorderX`.
- **Naming Conventions:** Customizable filename templates using date/timestamp variables (defaults to `RecorderX_{timestamp}`).

## Build Requirements

1. Clone: `git clone https://github.com/snap24/RecorderX.git`
2. Environment: Android Studio Koala+, JDK 21.
3. SDK: `minSdk 29` (Android 10), `compileSdk` & `targetSdk 34` (Android 14).
4. Execution: Run `./gradlew assembleRelease` (built with `dependenciesInfo` disabled for clean, reproducible APKs).

## Acknowledgements & Credits

Special thanks to [@Xnick417x](https://github.com/Xnick417x) for their valuable performance optimizations, MediaCodec hardware fixes, and audio buffer stability improvements merged in [#8](https://github.com/snap24/RecorderX/pull/8).

## Available On

<a href="https://f-droid.org/packages/com.zygisk_enc.RecorderX"><img src=".github/assets/badge_fdroid.png" height="60" alt="Get it on F-Droid" /></a>
<a href="https://github.com/snap24/RecorderX/releases"><img src=".github/assets/badge_github.png" height="60" alt="Get it on GitHub" /></a>

## Support

RecorderX stays free, open source, offline, and ad-free. If you find it useful, consider supporting future updates:

[![Buy Me a Coffee](https://img.shields.io/badge/Buy%20Me%20a%20Coffee-FFDD00?style=for-the-badge&logo=buy-me-a-coffee&logoColor=black)](https://buymeacoffee.com/snap24)

## License
<a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue.svg?style=for-the-badge&logo=apache" height="40" alt="Apache 2.0"></a>

This project is licensed under the Apache License 2.0. See [LICENSE](LICENSE) for details.

---
<div align="center">
  Maintained by Chinmai H B
</div>
