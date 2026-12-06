# Privacy Policy

**Files** (`com.masticshell.android.files`), maintained by **MasticShell**, is a 100% free and open source (FOSS) application distributed under the GNU General Public License v3.0.

## Data Collection

**Files does not collect, store, track, or share any personal data or usage analytics.**

- Firebase Analytics and Firebase Crashlytics (present in upstream non-free builds of Material Files) have been completely removed.
- No third-party tracking SDKs, advertising SDKs, or telemetry services are included.
- Local diagnostic logs (activity log and error log, accessible in *About*) are stored strictly in app-private storage on your device, automatically purged after your chosen retention period (6 hours for activity and 6 months for errors by default), automatically cleared on every app update, and never transmitted unless you explicitly choose to share or export them.

## Network Access & Permissions

Network permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`) are used exclusively when you explicitly connect to remote storage servers (FTP, SFTP, SMB, WebDAV) or start the built-in local FTP server. Storage and package permissions are used solely to browse, manage, inspect, and install files on your device at your request.

## Contact

If you have any questions about this Privacy Policy, please open an issue at https://github.com/MasticShell/Files.
