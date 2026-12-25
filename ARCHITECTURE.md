# YuaDL Architecture

## 1. Design Principles

1. **Engine-First Quality**: Direct platform CDN downloads with zero re-encoding, zero upscaling, zero frame interpolation, and honest separation of **Probed (實測)** vs **Declared (宣告)** stream metadata.
2. **Clean Multi-Module Isolation**: All extraction, format ranking, ISO BMFF media inspection, streaming downloads, and update verification logic live in pure Kotlin/JVM Gradle modules so they can be unit-tested and live-verified independently of Android UI.
3. **Lightweight Native Android Implementation**: No WebView UI shell, no third-party parsing backend, and no bloated FFmpeg binary bundled in the APK. Stream-copy remuxing uses Android's built-in `MediaExtractor` + `MediaMuxer` (API 31+), and remote/local inspection combines a pure-Kotlin ISO BMFF box parser (`Mp4HeaderParser`) with Android's `MediaExtractor` + `MediaMetadataRetriever`.
4. **Android 12–17 Compliance**: Mandatory Edge-to-Edge (`enableEdgeToEdge` + `WindowInsets.safeDrawing`), unrestricted large-screen resizability (`sw >= 600dp` adaptive `NavigationRail` + two-pane UI for tablets like Galaxy Tab S9), and `dataSync` Foreground Service with `onTimeout` graceful handoff to `WorkManager`.

## 2. Module Graph

```mermaid
flowchart TD
    app[":app (Compose M3 UI, Services, MediaStore/SAF, PackageInstaller)"]
    douyin[":extractor:douyin (DouyinExtractor)"]
    weibo[":extractor:weibo (WeiboExtractor)"]
    selector[":core:selector (MediaFormatSelector)"]
    downloader[":core:downloader (DownloadEngine)"]
    media[":core:media (MediaInspector, Mp4HeaderParser, LosslessStreamMuxer)"]
    updater[":core:updater (UpdateManager, SemVer)"]
    security[":core:security (AndroidKeystoreVault)"]
    database[":core:database (Room DB + Schemas)"]
    network[":core:network (OkHttp, ShareTextUrlExtractor, RedirectResolver)"]
    model[":core:model (MediaItem, MediaFormat, Probed/Declared Metadata)"]

    app --> douyin
    app --> weibo
    app --> selector
    app --> downloader
    app --> media
    app --> updater
    app --> security
    app --> database

    douyin --> media
    douyin --> selector
    douyin --> network
    douyin --> model

    weibo --> media
    weibo --> selector
    weibo --> network
    weibo --> model

    downloader --> media
    downloader --> network
    downloader --> model

    updater --> network
    updater --> model

    media --> network
    media --> model
    selector --> model
    security --> network
    security --> model
    database --> model
    network --> model
```

## 3. Core Engines & Data Flow

### 3.1 `DouyinExtractor` (`:extractor:douyin`)
- Supports full URLs (`douyin.com/video/...`, `iesdouyin.com/share/video/...`, `modal_id=...`), short URLs (`v.douyin.com/...`), and raw share text. Explicitly rejects TikTok URLs in Phase 1.
- **Authenticated path (optional user login)**: Calls `https://www.douyin.com/aweme/v1/web/aweme/detail/` with user's Keystore-encrypted session cookies to extract all `video.bit_rate[]` tiers (including HEVC/H.265, 60fps, HDR, 2K/4K when provided by Douyin), filtering out width=0 audio-only entries.
- **Public share fallback**: Parses `window._ROUTER_DATA` from `iesdouyin.com/share/video/{id}/`, resolves watermark-free `aweme/v1/play/` 302 redirects (`ratio=1080p` and `ratio=720p`), deduplicates identical CDN asset paths, and runs **remote HTTP Range `moov` header probing** via `MediaInspector`. This detects and defeats Douyin's silent `ratio=1080p -> 576p` server-side downgrade by measuring real resolution, codec, FPS, and bitrate before download.

### 3.2 `WeiboExtractor` (`:extractor:weibo`)
- Supports `weibo.com/<uid>/<mblogid>`, `m.weibo.cn/status|detail/<id>`, `weibo.com/tv/show/<oid>`, `video.weibo.com/show?fid=<oid>`, `layerid=...`, `t.cn` short links, and multi-video `mix_media_info` posts.
- Uses user-supplied Weibo cookies when signed in; otherwise obtains standard guest visitor cookies via `passport.weibo.com/visitor/genvisitor` and `visitor?a=incarnate` (with URL-encoded `tid`).
- Resolves `oid` (`1034:...`) -> `mid` via `weibo.com/tv/api/component`, then fetches `weibo.com/ajax/statuses/show`.
- Filters out non-video `playback_list` entries (`type != 1`, `scrubber_hd` JPEG storyboards, SRT subtitles), treats Weibo `bitrate` accurately in **bps** (fixing the 1000x unit bug in `yt-dlp`), detects `watermark == "none"` and `color_transfer` / `origin_video_dr`, and probes the top stream via HTTP Range.

### 3.3 `MediaInspector` (`:core:media` + `AndroidMediaInspector`)
- **Pure-Kotlin `Mp4HeaderParser`**: Walks ISO BMFF boxes (`ftyp`, `moov`, `mvhd`, `trak`, `tkhd`, `mdhd`, `hdlr`, `stsd`, `colr`, `dvcC`/`dvvC`, `btrt`, `esds`, `stts`, `stsz`, `mdat`) over either a partial HTTP `Range` response (128 KB–2 MB) or a completed local file. Computes real resolution (accounting for `tkhd` rotation matrix), FPS, codec, HDR10/HLG/Dolby Vision, video/audio/total bitrates, and container integrity.
- **`AndroidMediaInspector`**: Augments box-level checks with Android `MediaExtractor` (bitstream SPS/VUI color transfer & readable sample verification) and `MediaMetadataRetriever`.

### 3.4 `MediaFormatSelector` (`:core:selector`)
- Scores candidates across watermark-free status, resolution (short-edge tier + pixel count), frame rate, HDR dynamic range, **codec-normalized effective bitrate** (weighting AV1 `1.55x`, HEVC `1.35x`, VP9 `1.25x`, H.264 `1.0x` instead of comparing raw bitrates across codecs), audio bitrate, and probed confidence.
- Honors user target caps (`BEST`, `4K`, `2K`, `1080p`, `720p`, `DATA_SAVER`), codec preference, and manual override.

### 3.5 `DownloadEngine` (`:core:downloader` + `DownloadOrchestrator`)
- Streams chunks (128 KB buffer, 64-bit offsets supporting >4 GB files) to `.yuadl.part` without loading media into RAM.
- Resumes via HTTP `Range: bytes=<offset>-` on HTTP `206 Partial Content` (even when CDNs omit `Accept-Ranges`, as observed on Weibo CDN), and cleanly restarts on HTTP `200 OK` without corruption.
- Enforces configurable concurrency (`1..6`), exponential retry backoff, backup CDN URL failover, disk space buffer (64 MB safety margin), and Wi-Fi-only restriction with `WorkManager` recovery.
- For separate A/V streams, remuxes via `AndroidLosslessMuxer` (`MediaExtractor` + `MediaMuxer` stream copy) and **preserves temporary track files** on mux failure for retry.
- Verifies final file integrity before atomically publishing to `MediaStore` (`IS_PENDING = 1 -> 0`, `Movies/YuaDL`) or user-chosen SAF tree directory.

### 3.6 Security, Persistence & Updates
- **`AndroidKeystoreVault` (`:core:security`)**: Hardware-backed Android Keystore AES-256-GCM key (`yuadl_master_aes_gcm_v1`) with unique 12-byte random IV per entry, protecting optional Douyin/Weibo cookies and optional minimal read-only GitHub PAT.
- **`YuaDatabase` (`:core:database`)**: Room database (`version = 1`, `exportSchema = true`, explicit `ALL_MIGRATIONS` without destructive fallback) preserving active queue and history across app upgrades.
- **`UpdateManager` + `AndroidApkInstaller` (`:core:updater` + `:app`)**: Checks GitHub Releases API, enforces Stable vs Beta channel filtering, strictly compares SemVer + monotonic `versionCode` (no downgrade when switching Beta -> Stable), verifies SHA-256 checksum, Package ID, and signing certificate consistency against the installed APK, then invokes Android `PackageInstaller` for system-confirmed installation.
