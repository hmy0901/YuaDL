# YuaDL Implementation Plan & Roadmap

## Phase 1: v0.1.0-beta.1 (Implemented & Delivered)

| Workstream | Status | Key Deliverables |
| :--- | :--- | :--- |
| 1. Environment & Compliance Research | Completed | Verified Debian 13 + JDK 17 + Android SDK 36 + Gradle 8.11.1 toolchain; documented HiViTool compliance limits; verified AGPL-3.0 compatibility with all Apache-2.0 dependencies. |
| 2. Live Platform Extraction Research | Completed | Live-tested `yt-dlp 2026.12.12` and direct HTTP flows on 5 Douyin + 6 Weibo videos; discovered and solved Douyin's silent `ratio=1080p -> 576p` downgrade and Weibo's bps bitrate & missing `Accept-Ranges` quirks. |
| 3. Core Multi-Module Engines | Completed | Built pure-JVM `:core:model`, `:core:network`, `:core:media` (`Mp4HeaderParser`, `MediaInspector`, `LosslessStreamMuxer`), `:core:selector` (`MediaFormatSelector`), `:extractor:douyin`, `:extractor:weibo`, `:core:downloader` (`DownloadEngine`), `:core:updater` (`UpdateManager`, `SemVer`). |
| 4. Android Platform Layer | Completed | Built `:core:security` (`AndroidKeystoreVault` AES-256-GCM), `:core:database` (Room DB + schema export), `AndroidMediaInspector`, `AndroidLosslessMuxer` (`MediaExtractor`+`MediaMuxer`), `StorageExporter` (MediaStore + SAF), `DownloadForegroundService` (`dataSync` + `onTimeout` WorkManager handoff), `PlatformLoginActivity`, `AndroidApkInstaller` (`PackageInstaller` + Package ID & signer verification). |
| 5. Adaptive Compose M3 UI & i18n | Completed | Built Home (batch/share/format picker), Downloads, History (search/play/share/dual-delete), Settings screens; Edge-to-Edge + adaptive Phone (`NavigationBar`) / Tablet (`NavigationRail` + two-pane); zh-TW default + zh-CN + en; system Light/Dark + Dynamic Color. |
| 6. CI/CD, Signed ARM64 APK & Docs | Completed | Built signed ARM64-v8a release APK + SHA-256, GitHub Actions CI & Release workflows, and all 11 documentation files. |

## Phase 2: Real-Device Validation & Quality Parity Hardening (Next)

1. **Physical Device & Android 17 Testing**:
   - Install and verify on Galaxy S25 Ultra (Android 16/17), Galaxy Tab S9 (landscape/split-screen/DeX resizing), testing MediaStore gallery indexing, SAF custom folders, Share Intent from official Douyin/Weibo apps, background download stability under Doze/App Standby, network switch/drop recovery, and in-app update via `PackageInstaller` preserving Room DB & Keystore credentials.
2. **Authenticated High-Tier Extraction Verification**:
   - Test `DouyinExtractor`'s authenticated `/aweme/v1/web/aweme/detail/` path with a user's logged-in Douyin session across 1080p60, 2K, 4K, HEVC, and HDR10/HLG videos.
   - Test `WeiboExtractor` with a logged-in Weibo session on HEVC / HDR / VIP-gated posts.
3. **HiViTool Same-Account Benchmark**:
   - Once official HiViTool-downloaded samples are provided by the user under identical account & video URLs, run `ffprobe` packet/stream hash and visual quality comparison in [QUALITY_BENCHMARK.md](QUALITY_BENCHMARK.md).
4. **Expanded Format & Migration Coverage**:
   - Add automated Room `MigrationTestHelper` instrumented tests when advancing from DB schema v1 -> v2.
   - Add HLS (`.m3u8`) segment downloader + lossless remuxing if Douyin/Weibo introduces HLS-only streams on future content types.
   - Evaluate optional Phase 2 platforms only after Douyin & Weibo pass full real-device quality acceptance.
