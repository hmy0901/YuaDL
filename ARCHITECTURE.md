# YuaDL Architecture

## 1. Design Principles

1. **Engine-First Quality (Anonymous by Default)**: Direct platform CDN downloads with zero re-encoding, zero upscaling, zero frame interpolation, and honest separation of **Probed (`實測`)**, **Declared (`宣告`)**, **Estimated (`估算`)**, and **Unknown (`未知`)** metadata. Works anonymously by default while retaining optional local-encrypted user login.
2. **Clean Multi-Module Isolation**: All extraction, format ranking, ISO BMFF media inspection, streaming downloads, and update verification logic live in pure Kotlin/JVM Gradle modules so they can be unit-tested and live-verified independently of Android UI.
3. **Lightweight Native Android Implementation**: No WebView UI shell, no third-party parsing backend, and no bloated FFmpeg binary bundled in the APK. Stream-copy remuxing uses Android's built-in `MediaExtractor` + `MediaMuxer` (API 31+), and remote/local inspection combines a pure-Kotlin ISO BMFF box parser (`Mp4HeaderParser`) with Android's `MediaExtractor` + `MediaMetadataRetriever`.
4. **Android 12–17 Compliance**: Mandatory Edge-to-Edge (`enableEdgeToEdge` + `WindowInsets.safeDrawing`), unrestricted large-screen resizability (`sw >= 600dp` adaptive `NavigationRail` + two-pane UI for tablets like Galaxy Tab S9), and `dataSync` Foreground Service with `onTimeout` graceful handoff to `WorkManager`.

## 2. Module Graph

```mermaid
flowchart TD
    app[":app (Compose M3 UI, Services, MediaStore/SAF, Cover Export, PackageInstaller)"]
    douyin[":extractor:douyin (DouyinExtractor)"]
    weibo[":extractor:weibo (WeiboExtractor)"]
    selector[":core:selector (MediaFormatSelector — 3 Strategies)"]
    downloader[":core:downloader (DownloadEngine + QualityMismatch Guard)"]
    media[":core:media (MediaInspector, Mp4HeaderParser, LosslessStreamMuxer)"]
    updater[":core:updater (UpdateManager, SemVer, Cross-Host Auth Strip)"]
    security[":core:security (AndroidKeystoreVault)"]
    database[":core:database (Room DB v1 + Exported Schemas)"]
    network[":core:network (OkHttp, ShareTextUrlExtractor, RedirectResolver)"]
    model[":core:model (MediaItem, MediaFormat, SafeDirectUrlPolicy)"]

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

## 3. Core Engines & Data Flow (`v0.1.0-beta.2`)

### 3.1 `DouyinExtractor` (`:extractor:douyin`)
- Supports full URLs (`douyin.com/video/...`, `iesdouyin.com/share/video/...`, `m.douyin.com/share/video/...`, `modal_id=...`), short URLs (`v.douyin.com/...`), raw 15–22 digit IDs, and raw share text. Explicitly rejects TikTok URLs.
- **Anonymous High-Quality Discovery (Default, `AuthContext.ANONYMOUS`)**:
  - Fetches `window._ROUTER_DATA` from `www.iesdouyin.com/share/video/{id}/` with automatic fallback to `m.douyin.com/share/video/{id}/` whenever `iesdouyin.com` returns an empty shell without `_ROUTER_DATA`.
  - Resolves all public watermark-free `/aweme/v1/play/?video_id={uri}&ratio={ratio}&line=0` candidates in parallel across `default`, `1080p`, `720p`, `540p`, and `4k` using lightweight `Range: bytes=0-0` redirect resolution (discarding HTTP 4xx/5xx ratios without triggering full-stream downloads).
  - **`ratio=default` Master Bucket (`/tos-cn-v-`)**: Unlocks Douyin's unauthenticated high-quality master streams — verified live up to **4K UHD (`3840×2160` / `2160×3840`) 10-bit HEVC**, **2K QHD (`1440×2560`) 60fps 10-bit HEVC (32.64 Mbps)**, and **1080p 60fps HEVC/H.264** — marked `isMasterSource = true`.
  - Deduplicates strictly by verified CDN object path (`normalizeAssetKey`), merging identical mirrors into `backupUrls` while **preserving distinct same-resolution encodes** (e.g., 1080p60 HEVC vs 1080p30 H.264).
  - Probes every unique CDN object via `MediaInspector.probeRemoteMp4`, defeating Douyin's silent `ratio=1080p -> 576p` downgrade.
- **Authenticated Path (Optional User Sign-In, `AuthContext.AUTHENTICATED`)**:
  - Calls `/aweme/v1/web/aweme/detail/` with Keystore-encrypted session cookies to parse `video.bit_rate[]` (incl. `video_extra`, `HDR_type`, `HDR_bit`, filtering `width=0` audio-only tracks) and merges any distinct `ratio=default` master stream not already listed.

### 3.2 `WeiboExtractor` (`:extractor:weibo`)
- Supports `weibo.com/<uid>/<mblogid>`, `m.weibo.cn/status|detail/<id>`, `weibo.com/tv/show/<oid>`, `video.weibo.com/show?fid=<oid>`, `layerid=...`, `t.cn` short links, and multi-video `mix_media_info` posts.
- Uses user cookies if signed in (`AuthContext.AUTHENTICATED`), or bootstraps standard guest visitor cookies via `passport.weibo.com/visitor/genvisitor` + `visitor?a=incarnate` (`AuthContext.ANONYMOUS`).
- Queries `weibo.com/ajax/statuses/show?id=<id>&locale=zh-CN&isGetLongText=true`, merges `playback_list`, top-level `media_info` extra keys (`mp4_4k_mp4`, `hevc_mp4_hd`, etc.), `media_info.urls`, and falls back to `/tv/api/component` (`Component_Play_Playinfo.urls`) on legacy posts without `playback_list`.
- Filters out non-video tracks (`type != 1`, `scrubber_hd`, SRT subtitles), parses bitrate strictly in **bps**, records creator upload `origin_total_bitrate` separately as non-downloadable reference metadata, upgrades cover URLs to `/large/`, parses CDN `?Expires=` timestamps, deduplicates only identical CDN object paths/templates, and probes top streams via bounded HTTP Range.

### 3.3 `MediaInspector` (`:core:media` + `AndroidMediaInspector`)
- **Pure-Kotlin `Mp4HeaderParser`**:
  - Walks ISO BMFF boxes (`ftyp`, `moov`, `mvhd`, `trak`, `tkhd`, `mdhd`, `hdlr`, `stsd`, `hvcC`, `avcC`, `av1C`, `colr`, `dvcC`/`dvvC`, `btrt`, `esds`, `stts`, `stsz`, `mdat`) over either bounded HTTP `Range` slices or completed local files.
  - **Front & Tail `moov` Support**: Starts with a low-bandwidth **64 KB** Range request; if `moov` sits after a multi-gigabyte `mdat` (standard for Douyin `/tos-cn-v-` masters, including >3 GB 4K files), jumps directly to `mdat.offset + mdat.size` and fetches up to 2 MB with ETag/size consistency verification and concurrency capped at `Semaphore(4)`.
  - Gracefully descends into truncated container boxes (`moov`/`trak`/`mdia`/`minf`/`stbl`) when a `moov` atom exceeds the bounded window, marking `isPartialHeaderProbe = true` and `totalBitrateIsEstimated = true` without ever confusing container bitrate with video-only bitrate.
  - Extracts 8/10/12-bit video depth from ISO/IEC 14496-15 `hvcC` (`bitDepthLumaMinus8`), `avcC`, and `av1C`.
- **`AndroidMediaInspector`**: Augments box-level inspection on Android with `MediaExtractor` and `MediaMetadataRetriever`.

### 3.4 `MediaFormatSelector` (`:core:selector`)
Supports three explicit strategies across both Douyin and Weibo:
1. **`HIGHEST_OVERALL`** *(default)*: Multi-factor score combining watermark-free priority, resolution tier + pixels, FPS, HDR dynamic range, 10-bit depth bonus, **codec-normalized effective bitrate** (AV1 `1.55x`, HEVC `1.35x`, VP9 `1.25x`, H.264 `1.0x`), audio bitrate, and probed confidence.
2. **`HIGHEST_VIDEO_BITRATE`**: Prioritizes verified probed video-only bitrate (`videoBitrateBps`), degrading gracefully when only total/declared/unknown bitrate exists.
3. **`HIGHEST_COMPATIBILITY`**: Selects the highest-quality existing 8-bit SDR H.264 + AAC MP4 stream without transcoding.

### 3.5 `DownloadEngine`, `StorageExporter` & Safety Policies
- **Streaming & Resume**: 128 KB streaming buffer with 64-bit offsets (>4 GB safe), HTTP 206 resume even when `Accept-Ranges` is absent, backup CDN failover, concurrency `1..6`, disk-space guard (64 MB buffer), Wi-Fi-only guard, and Android 12–17 compliant `dataSync` Foreground Service + `WorkManager` handoff.
- **Download-Time Quality Mismatch Guard**: After downloading and verifying container integrity, `DownloadEngine.detectQualityMismatch` compares verified resolution against the selected format; if the CDN served a downgraded resolution, returns `DownloadResult.QualityMismatchDetected` (preserving the file for user inspection instead of silently passing).
- **Video & Original Cover Export**: Exports verified videos atomically (`IS_PENDING = 1 -> 0`) to `MediaStore` (`Movies/YuaDL`) or SAF, and original cover images to `Pictures/YuaDL` or SAF.
- **`SafeDirectUrlPolicy`**: Audits URLs and request headers before allowing "Copy Direct Link", blocking any URL carrying cookies, auth headers, tokens, PATs, or user identifiers, and warning users that CDN links are short-lived.

### 3.6 Security, Persistence & Private GitHub Updates
- **`AndroidKeystoreVault` (`:core:security`)**: Hardware-backed Android Keystore AES-256-GCM encryption for optional Douyin/Weibo cookies and optional minimal read-only GitHub PAT.
- **`YuaDatabase` (`:core:database`)**: Room schema **v1** preserved unchanged from `v0.1.0-beta.1` (`exportSchema = true`, no destructive fallback) so Beta.1 → Beta.2 in-place upgrades retain all history and tasks seamlessly.
- **`UpdateManager` + `AndroidApkInstaller` (`:core:updater` + `:app`)**: Uses a dedicated `noRedirectClient` on authenticated GitHub Releases asset requests (`executeAssetRequestSafely`) to **strip `Authorization` before following any cross-origin redirect** (`api.github.com` → `release-assets.githubusercontent.com`), verifies mandatory SHA-256, Package ID, monotonic `versionCode`, and APK signing certificate consistency, and invokes Android `PackageInstaller`.
