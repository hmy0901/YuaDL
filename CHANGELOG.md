# Changelog

All notable changes to **YuaDL** are documented in this file.
Versioning follows Semantic Versioning (`SemVer 2.0.0`) with strictly monotonic Android `versionCode` (`MAJOR*1000000 + MINOR*10000 + PATCH*100 + STAGE`).

## [0.1.0-beta.5] - 2026-12-31 (`versionCode: 10005`)

### Added & Fixed (P0 — Douyin Photo-Notes)
- **Root-Cause Fix for Douyin Photo-Notes (`https://v.douyin.com/VydVa8AHacg/` → `7725127792552019593`)**:
  - Identified why Beta.4 showed all-unknown video specs on Douyin photo posts: Douyin's `_ROUTER_DATA` stores the background music M4A/MP3 URL inside `video.play_addr.uri` while `images[]` holds all photos.
  - Introduced explicit `MediaType` (`VIDEO`, `PHOTO_NOTE`, `MIXED`, `AUDIO`), `PhotoAsset`, `ImageVariant`, and `AudioAsset` models in `:core:model`, strictly distinguishing unknown vs not-applicable metadata fields.
  - Upgraded `DouyinExtractor` to extract all photos in original order (preserving duplicate photo slots while collapsing CDN mirror hosts into `backupUrls`), discover unresized watermark-free original URLs (`~q80.jpeg`/`~q80.webp`) inside `img_bitrate` (empirically verified `3238×2160` / `3240×2160` vs `images[]` declared `2158×1440`!), extract background music (`music.play_url` / HTTP `video.play_addr.uri`) with bounded header probing, and explicitly report when no platform-rendered video exists.
  - Added pure-Kotlin `ImageHeaderParser` (JPEG SOF + EXIF orientation, WebP VP8/VP8L/VP8X, PNG IHDR + IEND, GIF87a/89a, audio magic detection) and bounded remote image/audio probing in `:core:media`.
- **Photo Gallery UI, Multi-Select, Lightbox, Batch Downloads & MediaStore Routing**:
  - Added dedicated `PhotoNoteCard`, full-screen `HorizontalPager` swipe lightbox (`PhotoLightboxDialog`), variant picker, single/multi-select/download-all actions, independent background music download, and safe direct link copy.
  - Added batch task grouping (`batchId`) in `DownloadOrchestrator` & `DownloadsScreen` with live batch progress, partial-success reporting, batch cancel, and one-tap failed-item retry.
  - Routed exported assets cleanly: images → `Pictures/YuaDL` (`MediaStore.Images`), videos → `Movies/YuaDL` (`MediaStore.Video`), audio → `Music/YuaDL` (`MediaStore.Audio`), or user SAF directory, with zero-padded sortable non-colliding filenames (`FilenameFormatter`).
- **Optional Lightweight Local Slideshow Video Composer (`AndroidSlideshowComposer`)**:
  - Implemented optional local photo+music slideshow synthesis using 100% native Android `MediaCodec` + `MediaMuxer` + `MediaExtractor` + `BitmapFactory` (zero FFmpeg APK bloat), with `SlideshowPlanCalculator` preserving original aspect ratios without cropping, EXIF orientation support, `inSampleSize` OOM guard, configurable hold duration (`1.5s`/`2s`/`3s`/`5s`), and music length policies (trim/loop, fit-to-music, silent).
  - Explicitly labeled as **「本機合成影片（需編碼）」** (NOT an original platform stream) with clear disclaimer and graceful encoder-unsupported fallback.
- **Non-Destructive Room Database Migration (`v1 → v2`)**:
  - Added explicit `MIGRATION_1_2` preserving 100% of legacy download tasks & history rows (defaulting legacy rows to `mediaType = 'VIDEO'`, `isLocallySynthesized = 0`), verified with an automated real SQLite migration test against exported schemas `1.json` and `2.json`.

### Added (P1 — Weibo Multi-Photo & Mixed Photo+Video Posts)
- Upgraded `WeiboExtractor` to parse pure multi-photo/single-photo posts (`pic_ids` / `pic_infos`, preserving exact order, GIFs, and LivePhoto metadata) and mixed photo+video posts (`mix_media_info`, emitting separate Video and Photo cards for independent downloading).
- Empirically verified official JSON variants (`largest` `/large/` > `mw2000` > `original` `/orj1080/` > `large` `/orj960/`), proving `largest` serves true unresized originals up to `4805×6407` / `6989×5242` / `1909×16378` without fabricating URLs.

### Verified Regressions
- Re-verified live anonymous Douyin 4K HEVC, 2K60 10-bit HEVC, 4K 10-bit HEVC, Weibo 4K60/4K30/2K60/9-video mix/`t.cn`, 3 selection strategies, 4-locale parity & zero Simplified Chinese leakage in `zh-TW`, and public no-PAT GitHub Releases auto-update.

---

## [0.1.0-beta.4] - 2026-12-25 (`versionCode: 10004`)

### Research & Improvements (P0)
- **Weibo Highest-Quality Deep Research (140 Live Posts + 4 Public Endpoints)**:
  - Audited `weibo.com/ajax/statuses/show`, `m.weibo.cn/statuses/show`, `weibo.com/tv/api/component`, and `h5.video.weibo.com/api/component` across 140 live video posts from 9 high-production creators (incl. `origin_total_bitrate` up to `80.91 Mbps`).
  - Empirically confirmed that unlike Douyin's anonymous `/tos-cn-v-` master bucket, Weibo serves only server-transcoded signed CDN MP4s (`/o0/<id>.mp4` protected by `ssig`); `origin_total_bitrate` is upload telemetry with no legally downloadable anonymous raw-upload URL, and all 140 scanned anonymous posts exposed H.264 (`avc1`) SDR streams up to **4K 60fps (`10.24–10.60 Mbps`)** and **4K 30fps (`15.11 Mbps`)** (`0` anonymous HEVC/AV1/HDR streams found; signed-in VIP/HDR/HEVC differences remain pending real-device user-account testing).
  - Hardened `WeiboExtractor` to inspect `hevc_mp4_2160p`, `hevc_mp4_1080p`, `h265_mp4_ld`, `av1_mp4_2160p`, `av1_mp4_1080p`, and `meta.quality_label`, while preserving distinct same-resolution encodes (`mp4_hd` vs `mp4_hd_mini` / future HEVC+HDR vs H.264).
  - Re-verified new Weibo 4K60 (`5309402815136304`, `5359738250595157`), same-res multi-bitrate (`5338655200907501`), and Douyin anonymous 4K HEVC (`7371419627584326947`) downloads via FFprobe, FFmpeg 0-error decode, SHA-256 bit-exact match, and `streamhash`.

### Added & Improved (P1)
- **Native Per-App Language Switching (`minSdk 31`–Android 17)**:
  - Added **介面語言** (`Follow System` default, `繁體中文`, `简体中文`, `English`) powered by Android's native Per-app Language API (`AppCompatDelegate.setApplicationLocales` + `android:localeConfig` + `AppLocalesMetadataHolderService` with `autoStoreLocales=true`).
  - Synchronizes bidirectionally with Android System Settings → App Languages (`onResume`), applies automatically without manual restart, preserves `MainViewModel` parsed results (guarding `savedInstanceState == null` on Share Intent), keeps background downloads uninterrupted, and uses `ContextCompat.getContextForLanguage` across ViewModel, `DownloadOrchestrator`, `DownloadForegroundService`, and `AndroidApkInstaller`.
  - Added automated unit test enforcing **zero Simplified Chinese wording leakage** in `values/strings.xml` and `values-zh-rTW/strings.xml`.

---

## [0.1.0-beta.3] - 2026-12-25 (`versionCode: 10003`)

### Changed & Improved
- **Public GitHub Repository & Public-First Auto-Updater (`UpdateManager`)**:
  - Completed full Git history, branch, tag, and Release asset security/license audit (zero secrets or unauthorized artifacts) and transitioned `hmy0901/YuaDL` from Private to **Public**, preserving all commits, tags, and releases.
  - Updated `UpdateManager` to default to the **Public GitHub Releases API (no PAT required)** and prioritize public `browser_download_url` APK/checksum downloads.
  - Added startup auto-check cooldown (**6 hours**, persisted in DataStore) plus in-memory TTL & ETag (`If-None-Match` / HTTP 304) caching, while keeping manual "Check for Updates" immediate (`forceRefresh = true`).
  - Configured optional read-only GitHub PAT as **fallback-only** on HTTP 401/403/404/429 (permission or rate-limit responses); transient network errors and GitHub 5xx responses retry cleanly without switching to PAT.
  - Moved optional PAT configuration into a collapsed **Advanced Settings** section (empty by default; never blocks normal app usage; zero hardcoded tokens).
  - Preserved cross-origin redirect `Authorization` header stripping, Stable/Beta channels, anti-downgrade SemVer + `versionCode` checks, mandatory SHA-256, Package ID & signing certificate verification, `PackageInstaller` user-confirmed installation, and Room DB v1 data retention.
  - **Zero modifications to Douyin and Weibo extraction cores.**

---

## [0.1.0-beta.2] - 2026-12-25 (`versionCode: 10002`)

### Highlights (P0)
- **Douyin Anonymous High-Quality Master Discovery (`ratio=default` → `/tos-cn-v-`)**:
  - Unlocked Douyin's anonymous high-quality master stream bucket without requiring login, verified live end-to-end with `FFprobe` / `FFmpeg` up to **4K UHD (`2160×3840` / `3840×2160`) 10-bit HEVC**, **2K QHD (`1440×2560`) 60fps 10-bit HEVC (32.64 Mbps)**, and **1080p60 HEVC (9.70 Mbps)**.
  - Added multi-ratio discovery (`default`, `1080p`, `720p`, `540p`, `4k`) using lightweight `Range: bytes=0-0` redirect resolution, preserving distinct same-resolution encodes (e.g. 1080p60 HEVC vs 1080p30 H.264) while merging identical CDN mirrors into `backupUrls`.
  - Added automatic `www.iesdouyin.com` → `m.douyin.com` share-page fallback when `iesdouyin.com` serves an empty shell without `_ROUTER_DATA`.
- **Upgraded ISO BMFF Header Probing (`Mp4HeaderParser` & `DefaultMediaInspector`)**:
  - Added bounded HTTP `206` Range tail-`moov` probing (64 KB initial probe + ≤ 2 MB jump after `mdat`, concurrency capped via `Semaphore(4)`, ETag/size consistency check) supporting multi-gigabyte Douyin masters (verified on 3.20 GB 4K 10-bit HEVC).
  - Added ISO/IEC 14496-15 `hvcC` / `avcC` / `av1C` bit-depth extraction (detecting 10-bit HEVC Main 10) and graceful truncated container box descent (`isPartialHeaderProbe`).
  - Strictly separated verified video-only bitrate from container-estimated total bitrate (`ValueSource.PROBED`, `DECLARED`, `ESTIMATED`, `UNKNOWN`).
- **Weibo Hardening & Zero-Regression 4K Verification**:
  - Added `locale=zh-CN&isGetLongText=true`, legacy `/tv/api/component` fallback when `playback_list` is empty, top-level `media_info` extra key & `urls` map merging, `/large/` original cover upgrade, `?Expires=` parsing, and transparent non-downloadable `origin_total_bitrate` display.
  - Added `unwrapPassportVisitorUrl()` fixing `t.cn` short links that redirect through `passport.weibo.com/visitor/visitor?...&url=` when no visitor cookie is present yet.
  - Re-verified full end-to-end 4K60, 4K30 (15.0 Mbps), 2K60, 1080p, 480p, 9-video `mix_media_info`, and `t.cn` with zero regression.
- **Three Selection Strategies & Download Quality-Mismatch Guard**:
  - Added `HIGHEST_OVERALL`, `HIGHEST_VIDEO_BITRATE`, and `HIGHEST_COMPATIBILITY` (H.264/AAC MP4 without transcoding) across both Douyin and Weibo, available in Settings and directly on Home.
  - Added `DownloadResult.QualityMismatchDetected` in `DownloadEngine` to alert the user and preserve the file instead of silently accepting a CDN resolution downgrade.

### Added & Improved (P1)
- **Full Traditional Chinese Localization (`values` + explicit `values-zh-rTW`)**:
  - Added explicit `values-zh-rTW/strings.xml` and automated 100% key-parity verification across `values`, `values-zh-rTW`, `values-zh-rCN`, and `values-en`.
  - Eliminated hardcoded English strings across extraction notices, error messages, download status/ETA, foreground notification, About card, and updater errors; added `免登入` / `已登入` and `原流 Master` badges.
- **Original Cover Download & Safe Direct URL Copy**:
  - Added one-tap original cover image export to `MediaStore` (`Pictures/YuaDL`) or user SAF directory.
  - Added "Copy Direct Link" guarded by `SafeDirectUrlPolicy` (strictly blocking links with session headers, cookies, tokens, PATs, or user identifiers; displaying short-lived CDN expiry reminder when copied).
- **Private GitHub Release Updater Hardening**:
  - Updated `UpdateManager` to follow asset redirects via a dedicated `noRedirectClient`, explicitly stripping `Authorization` headers before any cross-origin redirect (`api.github.com` → `release-assets.githubusercontent.com`).
  - Signed with the **exact same release keystore** as `v0.1.0-beta.1` (Room schema v1 unchanged) for seamless in-place upgrade.

---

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
