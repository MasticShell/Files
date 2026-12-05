# 文件 (MasticShell Files)

<!-- TODO: Update GitHub repository URLs once the MasticShell/Files repository is created. -->
[![Android CI 状态](https://github.com/MasticShell/Files/workflows/Android%20CI/badge.svg)](https://github.com/MasticShell/Files/actions) [![GitHub 发行版](https://img.shields.io/github/v/release/MasticShell/Files)](https://github.com/MasticShell/Files/releases) [![许可证](https://img.shields.io/github/license/MasticShell/Files?color=blue)](LICENSE)

一个由 **MasticShell** 维护的 100% 开源（FOSS）Material Design 3 文件管理器，适用于 Android 6.0+。

> 基于 Hai Zhang 开发的 [Material Files](https://github.com/zhanghai/MaterialFiles) `1.7.5`（GNU GPL v3）。

## 特性

- **100% 自由开源与隐私友好**：完全移除 Firebase Analytics 与 Crashlytics，无任何遥测数据收集。
- **Material Design 3 与 Material You**：默认启用 Material 3，支持 Android 12+ 动态取色、可自定义主题强调色，以及增强版纯黑 AMOLED 夜间模式。
- **多语言支持**：支持 34 种语言及本地化应用名称。
- **面包屑导航栏**：轻松在文件系统中跳转。
- **Root 与 Shizuku 支持**：查看和管理需要高权限的文件。
- **压缩文件支持**：查看、提取和创建常见压缩格式（支持 AES-256 加密 ZIP）。
- **NAS 与网络支持**：支持 FTP、SFTP、SMB 与 WebDAV 服务器，并内置 FTP 服务器。
- **Linux 友好**：支持符号链接、文件权限和 SELinux 上下文。
- **稳健架构**：基于 JNI Linux 系统调用、Java NIO2 File API 与 AndroidX LiveData 构建。

## 许可证与致谢

Copyright (C) 2018–2026 Hai Zhang（原项目 [Material Files](https://github.com/zhanghai/MaterialFiles)）  
Copyright (C) 2026 MasticShell

本项目采用 **GNU General Public License v3.0** 许可证开源，详见 [LICENSE](LICENSE)。
