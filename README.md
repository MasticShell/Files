# Files (MasticShell)

[本文中文版](README_zh-CN.md)

[![Android CI status](https://github.com/MasticShell/Files/workflows/Android%20CI/badge.svg)](https://github.com/MasticShell/Files/actions) [![GitHub release](https://img.shields.io/github/v/release/MasticShell/Files)](https://github.com/MasticShell/Files/releases) [![License](https://img.shields.io/github/license/MasticShell/Files?color=blue)](LICENSE)

An open source, 100% FOSS Material Design 3 file manager for Android 6.0+, maintained by **MasticShell**.

> Based on [Material Files](https://github.com/zhanghai/MaterialFiles) `1.7.5` by Hai Zhang (GNU GPL v3).

## Features

- **100% FOSS & private**: No Firebase Analytics, no Crashlytics, no telemetry, and no tracking SDKs. Optional local diagnostic logs (activity and errors) live strictly on-device with configurable retention, one-tap `.txt` sharing/export, and automatic reset on every app update.
- **Material Design 3 & Material You**: Floating pill top bars, centered MD3 popup menus, dynamic wallpaper colors on Android 12+, 20 accent color themes, light/dark/pure black AMOLED themes, and a Material Design 2 fallback option.
- **Home dashboard**: Default visual start screen with a recent files carousel, Favorites and Trash shortcuts, drag-reorderable standard folders and bookmarks, and storage overview cards (can be toggled off to launch straight into a folder).
- **Instant local Trash & Undo**: Zero-copy local Trash with immediate deletion/undo feedback, a 3-second floating Undo pill, and configurable retention (7, 15, 30, 60 days, or never). Direct delete confirmation is preserved for remote servers, archives, and read-only volumes.
- **Favorites & multi-tab browsing**: Star files and folders separately from bookmarks; browse with up to 10 tabs automatically on tablets/large screens (and optionally on phones).
- **Fast hybrid search & Storage Analyzer**: Instant two-pass search (MediaStore index plus filesystem walk, sorted newest first) and a native circular storage analyzer showing usage by category and the 50 largest files, with open-in-folder highlighting.
- **Built-in isolated PDF viewer**: Strictly lazy-loaded inside a separate `:pdf_viewer` process using the native AOSP engine (zero external PDF dependencies). Supports continuous vertical, horizontal, and double-page modes, HD tile zoom, thumbnails sheet, reading resume pill, and full API 35+ features (passwords, text search/selection, annotations, links). Includes an optional standalone **PDF** launcher icon (disabled by default in Settings).
- **Live transfer controls**: Compact top-bar pill and clickable notification opening a centered transfer monitor with Pause / Resume and Cancel actions.
- **Local settings backup & restore**: Export and import settings, favorites, bookmarks, folder order, default apps, removable volume labels, and server configs in JSON format, with optional local `PBKDF2` + `AES-256-GCM` password encryption via the built-in file picker.
- **Default apps per category & extension**: Choose built-in viewer, external app, or always-ask rules for Images, Audio, Videos, PDF, and Text, plus custom per-extension overrides.
- **Enhanced USB / SD cards**: Automatic USB vs SD icon detection, long-press rename/icon customization, and quick eject.
- **Android TV / D-pad navigation**: Visible focus outlines, Menu key support, and left-edge drawer access.
- **Localized**: App name and interface localized across 34 languages (`Files`, `Fichiers`, `Archivos`, `Dateien`, `ファイル`, `文件`, ...).
- **Power-user core**: Breadcrumbs, Root & Shizuku access, archive viewing/extraction/creation (including AES-256 encrypted ZIP), NAS clients (FTP, SFTP, SMB, WebDAV) plus built-in FTP server, Linux awareness (symlinks, permissions, SELinux), JNI syscalls, and Java NIO2.

## Building

Requires **JDK 21**, **Android SDK** (`compileSdk 37.2`, `buildTools 37.0.0`), **NDK `30.0.16248370`** and **CMake**.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

For signed release builds, copy `signing.properties.example` to `signing.properties` (excluded from Git) and point it to your keystore.

## License & Credits

- Copyright (C) 2018-2026 Hai Zhang (original [Material Files](https://github.com/zhanghai/MaterialFiles), GPL-3.0)
- Copyright (C) 2026 MasticShell (fork, rebranding & enhancements, GPL-3.0)
- Selected productivity concepts inspired by [VFiles](https://github.com/Victor-root/VFiles) (GPL-3.0)

This project is licensed under the **GNU General Public License v3.0** -- see [LICENSE](LICENSE) for full details.
