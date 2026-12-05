# Files (MasticShell)

[本文中文版](README_zh-CN.md)

<!-- TODO: Update GitHub repository URLs once the MasticShell/Files repository is created. -->
[![Android CI status](https://github.com/MasticShell/Files/workflows/Android%20CI/badge.svg)](https://github.com/MasticShell/Files/actions) [![GitHub release](https://img.shields.io/github/v/release/MasticShell/Files)](https://github.com/MasticShell/Files/releases) [![License](https://img.shields.io/github/license/MasticShell/Files?color=blue)](LICENSE)

An open source, 100% FOSS Material Design 3 file manager for Android 6.0+, maintained by **MasticShell**.

> Based on [Material Files](https://github.com/zhanghai/MaterialFiles) `1.7.5` by Hai Zhang (GNU GPL v3).

## Features

- **100% FOSS & private**: No Firebase Analytics, no Crashlytics, no telemetry.
- **Material Design 3 & Material You**: Dynamic wallpaper colors on Android 12+, selectable accent color palette, and night mode with enhanced pure black AMOLED option.
- **Localized**: App name and interface localized across 34 languages (`Files`, `Fichiers`, `Archivos`, `Dateien`, `ファイル`, `文件`, …).
- **Breadcrumbs**: Navigate in the filesystem with ease.
- **Root & Shizuku support**: View and manage files with root or Shizuku access.
- **Archive support**: View, extract and create common compressed files (including AES-256 encrypted ZIP).
- **NAS support**: View and manage files on FTP, SFTP, SMB and WebDAV servers, plus a built-in FTP server.
- **Linux-aware**: Understands symbolic links, file permissions and SELinux context.
- **Robust architecture**: Built on Linux syscalls via JNI, Java NIO2 File API and AndroidX LiveData.

## Building

Requires **JDK 21**, **Android SDK** (`compileSdk 37.2`, `buildTools 37.0.0`), **NDK `30.0.16248370`** and **CMake**.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

For signed release builds, copy `signing.properties.example` to `signing.properties` (excluded from Git) and point it to your keystore.

## License & Credits

Copyright (C) 2018–2026 Hai Zhang (original [Material Files](https://github.com/zhanghai/MaterialFiles))  
Copyright (C) 2026 MasticShell (fork, rebranding & enhancements)

This project is licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE) for full details.
