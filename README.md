<div align="center">

<img src="art/launcher_icon-web.png" width="92" height="92" alt="Files app icon" />

# Files

**A fast, 100% FOSS Material Design 3 file manager and isolated PDF reader for Android 6.0+.**  
Maintained by **MasticShell**

[![GitHub release](https://img.shields.io/github/v/release/MasticShell/Files?style=flat-square&color=1A73E8&label=Release)](https://github.com/MasticShell/Files/releases/latest)
[![License](https://img.shields.io/github/license/MasticShell/Files?style=flat-square&color=2E7D32&label=License)](LICENSE)
[![Android](https://img.shields.io/badge/Android-6.0%2B-3DDC84?style=flat-square&logoColor=white)](https://github.com/MasticShell/Files/releases/latest)
[![FOSS](https://img.shields.io/badge/Telemetry-None-455A64?style=flat-square)](PRIVACY.md)
[![Android CI](https://img.shields.io/github/actions/workflow/status/MasticShell/Files/android.yml?style=flat-square&label=CI)](https://github.com/MasticShell/Files/actions)

<p>
  <a href="https://github.com/MasticShell/Files/releases/latest"><strong>Download APK</strong></a>
  &nbsp;&middot;&nbsp;
  <a href="#screenshots">Screenshots</a>
  &nbsp;&middot;&nbsp;
  <a href="#features">Features</a>
  &nbsp;&middot;&nbsp;
  <a href="#privacy-by-design">Privacy</a>
  &nbsp;&middot;&nbsp;
  <a href="#building-from-source">Build</a>
  &nbsp;&middot;&nbsp;
  <a href="#acknowledgments--license">Credits</a>
  &nbsp;&middot;&nbsp;
  <a href="README_zh-CN.md">中文</a>
</p>

</div>

---

## Screenshots

<p align="center">
  <sub>Shown with Android Material You dynamic colors. Adapts automatically to your wallpaper, 20 built-in accent palettes, dark mode, and pure black AMOLED.</sub>
</p>

### File Manager

<table align="center">
  <tr>
    <td align="center" width="33%">
      <img src="art/screenshots/01_home.jpg" width="230" alt="Home dashboard showing recent files, Favorites, Trash, folders, and storage" />
      <br />
      <sub><strong>Home Dashboard</strong><br />Recents, collections, folders &amp; storage</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/02_drawer.jpg" width="230" alt="Material Design 3 navigation drawer with fixed Home pill" />
      <br />
      <sub><strong>Navigation Drawer</strong><br />Fixed Home button, roots &amp; extra tools</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/03_storage_analyzer.jpg" width="230" alt="Circular Storage Analyzer chart with category breakdown and largest files" />
      <br />
      <sub><strong>Storage Analyzer</strong><br />Category donut chart &amp; top 50 large files</sub>
    </td>
  </tr>
</table>

### Built-in Isolated PDF Viewer

<table align="center">
  <tr>
    <td align="center" width="33%">
      <img src="art/screenshots/04_pdf_reader.jpg" width="230" alt="Built-in PDF reader displaying crisp continuous pages and floating toolbar" />
      <br />
      <sub><strong>Clean Reading Canvas</strong><br />Floating pill toolbar &amp; HD tile zoom</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/05_pdf_tools.jpg" width="230" alt="PDF reader floating speed-dial menu with quick actions" />
      <br />
      <sub><strong>Quick Reading Tools</strong><br />Rotate, display modes, search &amp; jump</sub>
    </td>
    <td align="center" width="33%">
      <img src="art/screenshots/06_pdf_thumbnails.jpg" width="230" alt="PDF page thumbnails bottom sheet showing page previews" />
      <br />
      <sub><strong>Page Thumbnails</strong><br />Instant visual navigation across pages</sub>
    </td>
  </tr>
</table>

---

## Features

<table>
  <tr>
    <td valign="top" width="50%">
      <h3>Everyday Productivity</h3>
      <ul>
        <li><strong>Home dashboard</strong> &mdash; Default visual start screen with recent files, Favorites and Trash shortcuts, drag-reorderable standard folders, bookmarks, and storage cards (can be toggled off in Settings).</li>
        <li><strong>Instant local Trash &amp; Undo</strong> &mdash; Zero-copy local Trash with immediate removal and restore, a 3-second floating Undo pill, and configurable retention (7, 15, 30, 60 days, or never).</li>
        <li><strong>Favorites &amp; multi-tab browsing</strong> &mdash; Star files and folders separately from bookmarks. Browse with up to 10 tabs automatically on tablets/large screens and optionally on phones.</li>
        <li><strong>Fast hybrid search</strong> &mdash; Two-pass MediaStore index + filesystem search sorted newest first, with smart 2-step Back navigation.</li>
        <li><strong>Circular Storage Analyzer</strong> &mdash; Native category chart, interactive filter chips, top 50 largest files, and open-containing-folder with animated highlight.</li>
        <li><strong>Live transfer monitor</strong> &mdash; Top-bar pill and clickable notification opening a centered dialog with Pause / Resume and Cancel controls.</li>
      </ul>
    </td>
    <td valign="top" width="50%">
      <h3>Built-in Isolated PDF Viewer</h3>
      <ul>
        <li><strong>Process-isolated &amp; lazy-loaded</strong> &mdash; Runs in a dedicated <code>:pdf_viewer</code> process. Regular file browsing never starts the PDF engine.</li>
        <li><strong>Zero external PDF dependencies</strong> &mdash; Powered directly by Android's native AOSP <code>PdfRenderer</code> stack, keeping the entire APK around 10.8 MB.</li>
        <li><strong>Three reading modes</strong> &mdash; Continuous vertical, horizontal page-by-page, and double-page (with optional cover page), remembered per document.</li>
        <li><strong>Crisp zoom &amp; navigation</strong> &mdash; 0.5x to 25x zoom with spatial HD tile rendering, zero-jump immersive reading, thumbnails sheet, theme-matched fast scroller, and automatic reading resume pill.</li>
        <li><strong>Modern PDF tools (Android 15+)</strong> &mdash; Password-protected PDFs (passwords never stored), text search, text selection, annotations, and anti-phishing link prompts.</li>
        <li><strong>Optional sub-app icons (PDF &amp; Editor)</strong> &mdash; Disabled by default; toggle standalone <strong>PDF</strong> and <strong>Editor</strong> launcher shortcuts from Settings or <em>About</em> with fast two-pass file discovery.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td valign="top" width="50%">
      <h3>Design &amp; Customization</h3>
      <ul>
        <li><strong>Material Design 3 &amp; Material You</strong> &mdash; Floating pill toolbars, centered popup menus, dynamic wallpaper colors on Android 12+, 20 accent palettes, dark mode, and enhanced pure black AMOLED.</li>
        <li><strong>Material Design 2 fallback</strong> &mdash; Classic theme preserved in Settings.</li>
        <li><strong>Default apps &amp; extensions</strong> &mdash; Set built-in viewer, external app, or always-ask rules per category (Images, Audio, Videos, PDF, Text) plus custom per-extension overrides.</li>
        <li><strong>Encrypted backup &amp; restore</strong> &mdash; Export and import all settings, favorites, bookmarks, folder order, default apps, volume labels, and server configs in JSON with optional <code>PBKDF2</code> + <code>AES-256-GCM</code> encryption.</li>
        <li><strong>USB / SD &amp; Android TV</strong> &mdash; Auto USB/SD icon detection, custom rename, quick eject, and full D-pad focus support.</li>
        <li><strong>34 languages</strong> &mdash; App name and interface localized worldwide.</li>
      </ul>
    </td>
    <td valign="top" width="50%">
      <h3>Power-User Core</h3>
      <ul>
        <li><strong>Breadcrumbs &amp; built-in picker</strong> &mdash; Clean path navigation and native file picking straight from Home.</li>
        <li><strong>Root &amp; Shizuku support</strong> &mdash; View and manage system files with Root or Shizuku.</li>
        <li><strong>Archives</strong> &mdash; Browse, extract, and create common compressed formats, including AES-256 encrypted ZIP archives.</li>
        <li><strong>Network &amp; NAS</strong> &mdash; Built-in clients for FTP, SFTP, SMB, and WebDAV, plus an integrated local FTP server.</li>
        <li><strong>Linux-aware architecture</strong> &mdash; Understands symbolic links, file permissions, and SELinux contexts via JNI syscalls and Java NIO2.</li>
        <li><strong>Built-in text editor</strong> &mdash; Opens blank drafts directly with Save-As on save, displays a discreet format badge (<code>TXT</code>, <code>JSON</code>, <code>MD</code>, <code>XML</code>, etc.) with encoding switcher, and automatically scrolls back to the active cursor while typing.</li>
        <li><strong>Rolling local diagnostics</strong> &mdash; Activity and Error logs in <em>About</em> with configurable retention (6 hours / 6 months by default), one-tap <code>.txt</code> sharing, and automatic reset on updates.</li>
      </ul>
    </td>
  </tr>
</table>

---

## Privacy by Design

- **100% Free and Open Source** &mdash; All non-free dependencies (Firebase Analytics, Firebase Crashlytics) have been removed.
- **Zero telemetry, zero tracking, zero ads** &mdash; Network permissions are used strictly when you connect to remote servers or start the local FTP server.
- **Strictly local diagnostics** &mdash; Activity and error logs never leave your device unless you explicitly share or export a `.txt` file, and are wiped automatically on every app update.

See [PRIVACY.md](PRIVACY.md) for the full policy.

---

## Installation

1. Open the [**Latest Release**](https://github.com/MasticShell/Files/releases/latest) page.
2. Download the universal signed APK (`Files-x.y.z.apk` &mdash; supports `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`).
3. Verify the SHA-256 checksum listed in the release notes if desired, then install.

All official releases are signed with the same release key, so future updates install cleanly in place without uninstalling.

---

## Building from Source

**Requirements:** **JDK 21**, **Android SDK** (`compileSdk 37.2`, `buildTools 37.0.0`), **NDK `30.0.16248370`**, and **CMake**.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

For signed release builds, copy `signing.properties.example` to `signing.properties` (ignored by Git) and configure your keystore credentials.

---

## Acknowledgments & License

> **Special thanks to [Hai Zhang](https://github.com/zhanghai)**  
> This project is a fork of [**Material Files**](https://github.com/zhanghai/MaterialFiles) (`1.7.5`). Without Hai Zhang's extraordinary engineering, clean architecture, and generosity in releasing Material Files as free software, **MasticShell Files** could never have existed.

- **Original project:** Copyright (C) 2018&ndash;2026 **Hai Zhang** &mdash; [zhanghai/MaterialFiles](https://github.com/zhanghai/MaterialFiles) (GNU GPL v3)
- **Fork &amp; enhancements:** Copyright (C) 2026 **MasticShell** &mdash; [MasticShell/Files](https://github.com/MasticShell/Files) (GNU GPL v3)
- **Additional inspiration:** Selected productivity concepts inspired by [Victor-root/VFiles](https://github.com/Victor-root/VFiles) (GNU GPL v3)

Distributed under the **GNU General Public License v3.0**. See [LICENSE](LICENSE) for full details.
