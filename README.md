<div align="center">

<img src="art/launcher_icon-web.png" width="92" height="92" alt="Files app icon" />

# Files

**A clean, fast, open-source file manager, PDF reader, and text editor for Android.**  
Maintained by MasticShell

[![GitHub release](https://img.shields.io/github/v/release/MasticShell/Files?style=flat-square&color=1A73E8&label=Release)](https://github.com/MasticShell/Files/releases/latest)
[![License](https://img.shields.io/github/license/MasticShell/Files?style=flat-square&color=2E7D32&label=License)](LICENSE)
[![Android](https://img.shields.io/badge/Android-6.0%2B-3DDC84?style=flat-square)](https://github.com/MasticShell/Files/releases/latest)
[![Privacy](https://img.shields.io/badge/Telemetry-None-455A64?style=flat-square)](PRIVACY.md)

<p>
  <a href="https://github.com/MasticShell/Files/releases/latest">
    <img src="art/get-it-on-github.png" width="210" alt="Get it on GitHub" />
  </a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/MasticShell/Files">
    <img src="art/get-it-on-obtainium.png" width="210" alt="Get it on Obtainium" />
  </a>
</p>

<p>
  <a href="#screenshots">Screenshots</a>
  &nbsp;&middot;&nbsp;
  <a href="#for-everyday-use">Everyday Features</a>
  &nbsp;&middot;&nbsp;
  <a href="#for-power-users">Power Users</a>
  &nbsp;&middot;&nbsp;
  <a href="#privacy">Privacy</a>
  &nbsp;&middot;&nbsp;
  <a href="#credits--license">Credits</a>
  &nbsp;&middot;&nbsp;
  <a href="README_zh-CN.md">中文</a>
</p>

</div>

---

## Screenshots

<p align="center">
  <sub>Adapts automatically to your wallpaper with Material You, 20 built-in color palettes, dark mode, and pure black AMOLED.</sub>
</p>

### File Manager

<table align="center">
  <tr>
    <td align="center" width="33%">
      <img src="art/screenshots/01_home.jpg" width="230" alt="Home dashboard showing recent files, Favorites, Trash, folders, and storage" />
      <br />
      <sub><strong>Home Dashboard</strong><br />Recents, Favorites, Trash &amp; storage</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/02_drawer.jpg" width="230" alt="Material Design 3 navigation drawer with fixed Home pill" />
      <br />
      <sub><strong>Navigation Drawer</strong><br />Quick access to Home, drives &amp; tools</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/03_storage_analyzer.jpg" width="230" alt="Circular Storage Analyzer chart with category breakdown and largest files" />
      <br />
      <sub><strong>Storage Analyzer</strong><br />See what uses space &amp; largest files</sub>
    </td>
  </tr>
</table>

### Built-in PDF Viewer

<table align="center">
  <tr>
    <td align="center" width="33%">
      <img src="art/screenshots/04_pdf_reader.jpg" width="230" alt="Built-in PDF reader displaying crisp continuous pages and floating toolbar" />
      <br />
      <sub><strong>Clean Reading View</strong><br />Distraction-free reading &amp; smooth zoom</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/05_pdf_tools.jpg" width="230" alt="PDF reader floating speed-dial menu with quick actions" />
      <br />
      <sub><strong>Quick Tools</strong><br />Rotate, page layout, search &amp; jump</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/06_pdf_thumbnails.jpg" width="230" alt="PDF page thumbnails bottom sheet showing page previews" />
      <br />
      <sub><strong>Page Thumbnails</strong><br />Jump straight to any page visually</sub>
    </td>
  </tr>
</table>

---

## For Everyday Use

Everything you need to browse, clean up, and read your files comfortably, with no ads or tracking.

- **Clear Home Screen** &mdash; Open straight to your recent files, Favorites, Trash, pinned folders, and storage drives. You can reorder standard folders or switch back to opening a folder directly in Settings.
- **Safe Trash &amp; Instant Undo** &mdash; Deleted files move to a local Trash bin instead of disappearing immediately, with an Undo button right after deletion and automatic cleanup rules (7, 15, 30, 60 days, or keep forever).
- **Storage Analyzer** &mdash; A simple chart shows how much space photos, videos, audio, documents, and apps use, along with a list of your 50 largest files so you can free up space in seconds.
- **Fast Search &amp; Tabs** &mdash; Find files quickly sorted by newest first, star important items in Favorites, and keep multiple folders open side by side with tabs.
- **Built-in PDF Reader** &mdash; Open PDFs without needing a separate app. Enjoy smooth zooming, vertical or page-by-page reading, double-page view, visual page thumbnails, text search and copy, reading position resume, and support for password-protected PDFs.
- **Built-in Text Editor** &mdash; Read and edit notes or text files directly, or create new ones right away and choose where to save when you are done.
- **Optional App Shortcuts** &mdash; Want dedicated **PDF** or **Editor** icons on your home screen? Turn them on anytime in *Settings* or *About* (off by default).
- **Your Style, Your Language** &mdash; Material Design 3 with Material You wallpaper colors, 20 accent palettes, dark mode, pure black AMOLED mode, USB/SD drive support, Android TV support, and 34 languages.

### Simple Installation

1. Tap **Get it on GitHub** above to open the [Latest Release](https://github.com/MasticShell/Files/releases/latest).
2. Download `Files-x.y.z.apk` and open it on your Android device (Android 6.0 or newer).
3. All releases share the same signature, so updates install directly over your existing app without losing your data.

---

## For Power Users

Under the clean interface lies a complete toolkit for technical users:

- **Root &amp; Shizuku** &mdash; Browse and modify protected system paths using Root or Shizuku.
- **Network &amp; NAS Clients + FTP Server** &mdash; Connect to FTP, SFTP, SMB, and WebDAV servers, or turn your phone into a local FTP server to transfer files over Wi-Fi.
- **Archives** &mdash; Browse, extract, and create compressed archives (ZIP, 7z, tar, rar, and more), including AES-256 password-protected ZIPs.
- **Linux-Aware Core** &mdash; Built on native Linux system calls and Java NIO2, properly handling symbolic links, Unix permissions, and SELinux contexts.
- **Granular Default Apps** &mdash; Set built-in viewer, external app, or always-ask rules per file category or per exact file extension (including custom extensions).
- **Encrypted Backup &amp; Restore** &mdash; Export and import all settings, favorites, bookmarks, folder order, default app rules, volume labels, and server configurations in JSON, optionally encrypted with `PBKDF2` + `AES-256-GCM`.
- **Isolated Zero-Dependency PDF Engine** &mdash; Runs in a separate `:pdf_viewer` process powered by Android's native `PdfRenderer` with 800x800 spatial tiling (0.5x to 25x zoom), so normal file browsing never loads the PDF stack and the universal APK stays around 10.9 MB.
- **Local Diagnostics** &mdash; Rolling activity and error logs in *About* with configurable retention (6 hours / 6 months by default), one-tap `.txt` export, and automatic wipe on app updates.

---

## Privacy

- **100% Free and Open Source** &mdash; All proprietary trackers (Firebase Analytics, Firebase Crashlytics) have been removed.
- **Zero telemetry, zero ads** &mdash; Network permissions are only used when you connect to remote servers or start the local FTP server.
- **Everything stays on your device** &mdash; Diagnostic logs never leave your phone unless you explicitly export or share them.

Read [PRIVACY.md](PRIVACY.md) for the full privacy policy.

---

## Building from Source

**Requirements:** JDK 21, Android SDK (`compileSdk 37.2`, `buildTools 37.0.0`), NDK `30.0.16248370`, and CMake.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

For signed release builds, copy `signing.properties.example` to `signing.properties` (ignored by Git) and configure your keystore credentials.

---

## Credits & License

> **Special thanks to [Hai Zhang](https://github.com/zhanghai)**  
> This project is a fork of [**Material Files**](https://github.com/zhanghai/MaterialFiles) (`1.7.5`). Without Hai Zhang's extraordinary engineering and generosity in releasing Material Files as free software, **MasticShell Files** could not exist.

- **Original project:** Copyright (C) 2018&ndash;2026 **Hai Zhang** &mdash; [zhanghai/MaterialFiles](https://github.com/zhanghai/MaterialFiles) (GNU GPL v3)
- **Fork &amp; enhancements:** Copyright (C) 2026 **MasticShell** &mdash; [MasticShell/Files](https://github.com/MasticShell/Files) (GNU GPL v3)
- **Additional inspiration:** Selected productivity concepts inspired by [Victor-root/VFiles](https://github.com/Victor-root/VFiles) (GNU GPL v3)

Distributed under the **GNU General Public License v3.0**. See [LICENSE](LICENSE) for full details.
