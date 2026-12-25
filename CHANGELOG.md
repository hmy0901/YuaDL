# Changelog

All notable changes to **YuaDL** are documented in this file.
Versioning follows Semantic Versioning (`SemVer 2.0.0`) with strictly monotonic Android `versionCode` (`MAJOR*1000000 + MINOR*10000 + PATCH*100 + STAGE`).

## [0.1.0-beta.1] - 2026-12-25 (`versionCode: 10001`)

### Added
- **Multi-Module Architecture**: Pure-JVM core engines (`:core:model`, `:core:network`, `:core:media`, `:core:selector`, `:core:downloader`, `:core:updater`, `:extractor:douyin`, `:extractor:weibo`) + Android modules (`:core:security`, `:core:database`, `:app`).
- **Douyin Extractor (`DouyinExtractor`)**:
  - Full URL, `v.douyin.com` short links, `modal_id`, share text extraction, and explicit rejection of TikTok URLs in Phase 1.
  - Authenticated `/aweme/v1/web/aweme/detail/` `bit_rate[]` parser (supporting HEVC/60fps/HDR/2K/4K when provided to signed-in sessions, filtering audio-only tracks).
  - Public `iesdouyin.com` `_ROUTER_DATA` extraction + watermark-free `aweme/v1/play/` resolution + remote HTTP Range MP4 `moov` probing to prevent Douyin's silent `ratio=1080p -> 576p` downgrade.
- **Weibo Extractor (`WeiboExtractor`)**:
  - Full URLs, `m.weibo.cn`, `tv/show/<oid>`, `video.weibo.com?fid=<oid>`, `layerid`, `t.cn` short links, and multi-video `mix_media_info` posts.
  - Guest visitor cookie bootstrap (`genvisitor` + `incarnate`) and authenticated cookie support.
  - Accurate bps bitrate parsing, storyboard/subtitle filtering, watermark & dynamic range detection, up to 4K 60fps verified live.
- **Media Inspector & Format Selector**:
  - Pure-Kotlin ISO BMFF box parser (`Mp4HeaderParser`) for remote HTTP Range probing and local container integrity verification, paired with Android `MediaExtractor` + `MediaMetadataRetriever`.
  - Multi-factor quality ranker (`MediaFormatSelector`) combining watermark status, resolution, FPS, codec efficiency (AV1/HEVC/VP9/H.264), HDR, and codec-normalized bitrate.
- **Download Engine & Android Platform Integration**:
  - Streaming >4GB downloads, HTTP 206 resume (even when `Accept-Ranges` is absent), pause/resume/retry/cancel, backup CDN failover, concurrency limit, Wi-Fi-only guard, disk space check, and Room-backed app-restart recovery.
  - Native `MediaExtractor` + `MediaMuxer` lossless stream-copy remuxing with recoverable temp preservation on failure.
  - MediaStore (`Movies/YuaDL`) & SAF custom directory export, customizable filename templates, duplicate detection, and Android 12–17 compliant `dataSync` Foreground Service with `onTimeout` handoff to WorkManager.
- **Security & Privacy**:
  - Hardware-backed Android Keystore AES-256-GCM vault (`AndroidKeystoreVault`) for optional user Douyin/Weibo cookies and optional minimal read-only GitHub PAT, plus opt-in login helper and full sign-out/wipe.
- **Native Adaptive Compose Material 3 UI**:
  - Edge-to-Edge layout, Phone (`NavigationBar`) & Tablet (`NavigationRail` + two-pane) adaptive UI, Android Share Intent (`SEND` / `SEND_MULTIPLE`), Home / Downloads / History / Settings screens.
  - Localization: Traditional Chinese (default), Simplified Chinese, English; System Light/Dark + Dynamic Color.
- **In-App Updater & CI/CD**:
  - GitHub Releases `UpdateManager` (Stable/Beta channels, SemVer + `versionCode` anti-downgrade, mandatory SHA-256, Package ID & APK signing certificate verification, `PackageInstaller` user-confirmed install).
  - GitHub Actions CI (`ci.yml`) and tagged signed ARM64 release (`release.yml`) workflows.
