# YuaDL Architecture (`v0.1.0-beta.8`)

## 1. Design Principles

1. **Engine-First Quality (Anonymous by Default)**: Direct platform CDN downloads with zero re-encoding, zero bitrate inflation, and honest separation of **Probed (`實測`)**, **Declared (`宣告`)**, **Estimated (`估算`)**, **Unknown (`未知`)**, and **Not Applicable (`不適用`)** metadata. Works anonymously by default while retaining optional local-encrypted user login.
2. **Clean Multi-Module Isolation**: All extraction, format ranking, ISO BMFF & image/motion container inspection, lossless Motion Photo packaging, GIF frame decoding, slideshow planning, streaming/segmented downloading, verified caching, and update verification live in pure Kotlin/JVM Gradle modules so they can be unit-tested and live-verified independently of Android UI.
3. **Lightweight Native Android Implementation**: No WebView UI shell, no third-party parsing backend, and no bloated FFmpeg binary bundled in the APK. Local slideshow synthesis uses Android's built-in `MediaCodec` + `MediaMuxer` + `MediaExtractor` + lightweight `EGL14/GLES2` (`EglSurfaceRenderer`) with direct tiled texture upload, 1:1 `GL_NEAREST`, GPU 16-tap Catmull-Rom bicubic upscaling, and external OES `SurfaceTexture` decoding for Live Photo MP4 frames.
4. **Android 12–17 Compliance**: Mandatory Edge-to-Edge (`enableEdgeToEdge` + `WindowInsets.safeDrawing`), unrestricted large-screen resizability (`sw >= 600dp` adaptive `NavigationRail` + two-pane UI for tablets like Galaxy Tab S9), Per-app Language (`AppCompatDelegate.setApplicationLocales`), and `dataSync` Foreground Service with `onTimeout` graceful handoff to `WorkManager`.

## 2. Module Graph

```mermaid
flowchart TD
    app[":app (Compose M3 UI, EglSurfaceRenderer, AndroidSlideshowComposer, Orchestrator, MediaStore/SAF)"]
    douyin[":extractor:douyin (DouyinExtractor — Videos, Photo-Notes, slidesinfo Live Photos)"]
    weibo[":extractor:weibo (WeiboExtractor — Videos, Multi-Photo, Mixed, GIF & LivePhoto)"]
    selector[":core:selector (MediaFormatSelector — 3 Strategies)"]
    downloader[":core:downloader (DownloadEngine, Segmented Range, VerifiedAssetCache, FilenameFormatter)"]
    media[":core:media (MediaInspector, Mp4/ImageHeaderParser, MotionPhotoPackager, GifFrameDecoder, SlideshowPlanCalculator)"]
    updater[":core:updater (UpdateManager — Public-First No-PAT + Cross-Host Auth Strip)"]
    security[":core:security (AndroidKeystoreVault)"]
    database[":core:database (Room DB v5 + Exported Schemas 1..5)"]
    network[":core:network (Shared OkHttp Pool, HostHealthTracker, TransferMetrics, ShareTextUrlExtractor)"]
    model[":core:model (MediaModels, Motion/Slideshow/Telemetry Contracts, SafeDirectUrlPolicy)"]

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

## 3. Core Engines & Data Flow (`v0.1.0-beta.8`)

### 3.1 `DouyinExtractor` (`:extractor:douyin`)
- Supports full URLs (`douyin.com/video/...`, `douyin.com/note/...`, `iesdouyin.com/share/video|note|slides/...`, `m.douyin.com/...`, `modal_id=...`), short URLs (`v.douyin.com/...`), raw 15–22 digit IDs, and raw share text. Explicitly rejects TikTok URLs.
- **Anonymous Video Masters (`ratio=default` → `/tos-cn-v-`)**:
  - Fetches `window._ROUTER_DATA` from `www.iesdouyin.com` with automatic `m.douyin.com` fallback, resolves watermark-free `/aweme/v1/play/?video_id={uri}&ratio={ratio}&line=0` across `default`, `1080p`, `720p`, `540p`, `4k` via `Range: bytes=0-0` redirects, preserves distinct same-resolution encodes while merging identical CDN mirrors into `backupUrls`, and probes every unique CDN object via `MediaInspector.probeRemoteMp4`.
- **Anonymous Photo-Notes & Live / Motion Photo Slides (`slidesinfo?aid=6383`)**:
  - Detects `/share/slides/<id>/` and calls the official anonymous `https://www.iesdouyin.com/web/api/v2/aweme/slidesinfo/?aweme_ids=[<id>]&request_source=200&aid=6383` endpoint (avoiding `/share/note/` metadata stripping), preserving full item order (`100` items on `7725308479224946662`: `66` Live Photos + `34` static), filtering unshrunk still URLs (`img_bitrate` `~q80` / uncropped originals), and probing companion motion tracks via `/aweme/v1/play/?ratio=default` to unlock **4K (`2160×3840`) 50fps HEVC Master MP4s**.
  - Reports mirror health into `YuaHttpClientFactory.defaultHostHealthTracker` so downstream downloads immediately prefer healthy CDN hosts.
- **Authenticated Path (Optional User Sign-In)**: Calls `/aweme/v1/web/aweme/detail/` with Keystore-encrypted session cookies to parse `video.bit_rate[]` and merges any distinct `ratio=default` master stream.

### 3.2 `WeiboExtractor` (`:extractor:weibo`)
- Supports `weibo.com/<uid>/<mblogid>`, `m.weibo.cn/status|detail/<id>`, `weibo.com/tv/show/<oid>`, `video.weibo.com/show?fid=<oid>`, `layerid=...`, `t.cn` short links (`unwrapPassportVisitorUrl`), multi-photo (`pic_ids`/`pic_infos`), and mixed photo+video (`mix_media_info`) posts, plus full `longText` copy fetching.
- Prioritizes `largest` (`/large/`) unresized originals (up to `6989×5242` / `1909×16378`), preserves animated `.gif` verbatim (`RyiCHklim`), ranks LivePhoto motion tracks `video_hd` > `video` > `video_src` with backup failover URLs, and reports `MOTION_UNAVAILABLE` honestly when no companion motion stream exists.

### 3.3 `MediaInspector`, `ImageHeaderParser`, `MotionPhotoPackager` & `GifFrameDecoder` (`:core:media`)
- **`Mp4HeaderParser`**: Walks ISO BMFF boxes (`ftyp`, `moov`, `trak`, `stsd`, `hvcC`/`avcC`/`av1C`, `colr`, `dvcC`, `stts`, `stsz`, `mdat`) over bounded HTTP `Range` slices (64 KB front + ≤ 2 MB tail-`moov` jump after multi-GB `mdat`, capped by `Semaphore(4)`) or local files, extracting 8/10/12-bit depth and exact video-only vs container bitrate.
- **`ImageHeaderParser`**: Real magic/container/frame inspection for JPEG (SOF + EXIF orientation + embedded Motion Photo 1.0 MP4 trailer detection), WebP (`VP8`/`VP8L`/`VP8X`/`ANIM`/`ANMF`), PNG & APNG (`IHDR`/`acTL`/`IEND`), GIF87a/89a (frame count, delays, loop count, separating 1-frame static vs multi-frame animated), and HEIF (`msf1`/`avis`).
- **`MotionPhotoPackager`**: Pure-Kotlin lossless Android Motion Photo 1.0 packager/inspector/extractor (GCamera XMP + `Container:Directory` + raw appended MP4) preserving original EXIF bytes verbatim and SHA-256 self-verifying the embedded MP4, rejecting non-JPEG/corrupt/>256 MiB cleanly (exposed as opt-in Experimental mode alongside reliable paired default).
- **`GifFrameDecoder`**: Pure-Kotlin multi-frame GIF87a/89a LZW decoder supporting disposal methods, transparency, and per-frame delays for both in-app preview (`PhotoLightboxDialog`) and local slideshow synthesis.

### 3.4 Local Slideshow Pipeline (`SlideshowPlanCalculator`, `EglSurfaceRenderer`, `AndroidSlideshowComposer`)
- **Four Explicit Canvas Fit Modes**:
  1. **`PRESERVE_QUALITY_UNIFIED_DISPLAY`** *(Beta.8 unset default; never overwrites saved Beta.7 preference)*: Computes the same full enclosing canvas (`Cw × Ch`, e.g., `3240×5760` in 9:16), keeps the largest photo strictly 1:1 (`scale >= 1.0`, `inSampleSize = 1`, zero downscaling, zero cropping), and uniformly upscales smaller photos via a **GPU 16-tap Catmull-Rom bicubic shader** (2px tile apron + texel-center UV clamp, software bicubic fallback) so same-aspect photos display at identical visual size.
  2. **`PRESERVE_ORIGINAL_PIXELS`** *(Beta.7 strict 1:1)*: Direct tiled EGL/GLES2 `GL_NEAREST` rendering without scaling any photo.
  3. **`FIT_CANVAS`** & **`FILL_CANVAS_CROP`**: Fixed presets (`720p`/`1080p`/`2K`/`4K`) with letterbox or explicit centered crop, enforcing mutual consistency against 1:1 modes.
- **Hardware Pre-flight & Zero Silent Downgrade**: Queries `VideoCapabilities` + offscreen EGL `GL_MAX_TEXTURE_SIZE`/`GL_MAX_VIEWPORT_DIMS`, validates via real `MediaCodec.configure` + `createInputSurface` + `start`, and blocks unsupported canvases with explicit 1:1 alternatives and capability-verified downscale candidates requiring user consent.
- **Real Frame-by-Frame Motion Photos & Frame-Exact Timing**: Decodes Live Photo MP4 frames via `MediaCodec` → `SurfaceTexture` external OES shader and animated GIFs via `GifFrameDecoder` in album order (loop/trim to slide duration, `MotionAudioPolicy` defaulting to `MUTE_MOTION_KEEP_BGM`, explicit `MOTION_CONTAINER_UNSUPPORTED` on unsupported animated containers). Uses cumulative integer frame counts + rational PTS `(frameIndex * 1_000_000L) / fps` and post-mux `MediaExtractor`/`MediaMetadataRetriever` verification + `DurationRounding.msToDisplaySeconds` for final exported filenames.

### 3.5 High-Speed Transport, Cache & Orchestration (`:core:network`, `:core:downloader`, `:app`)
- **Shared Network Pool (`YuaHttpClientFactory`)**: Shared `ConnectionPool(16, 5m)` & `Dispatcher(32/8)` with HTTP/2 multiplexing, `10s/25s` connect/read timeouts, `HostHealthTracker` mirror-first failover, and `TransferMetricsCollector` (`EventListener.Factory`) measuring DNS/connect/TLS/TTFB/body phases on monotonic clocks.
- **`DownloadEngine` & `VerifiedAssetCache`**:
  - Adaptive `429`/`503` `Retry-After` + jitter backoff, bounded concurrency (`1..8`, default `4`), and download-time `QualityMismatchDetected` guard.
  - **Safe Bounded 2–4 Segment Ranged Downloader**: Uses `probeRangeOrStreamDirect` (0 wasted requests when server replies HTTP 200), requires HTTP 206 + `Content-Range` + strong `ETag`/`Last-Modified` + `If-Range`, persists `.segmeta.json` for segment resume, and falls back cleanly to single-stream on mismatch or throttling.
  - **Shared `VerifiedAssetCache`**: Atomic temp-to-final commit with SHA-256 verification, 7-day TTL, and 1.5 GiB LRU cap strictly inside `cacheDir`, shared across gallery downloads, slideshow pre-fetch, and retries.
- **`DownloadOrchestrator`**: Throttles Room progress writes (400ms), persists staged status (`RESOLVING` / `PROBING` / `DOWNLOADING` / `PACKAGING` / `SAVING`) & `TransferTelemetrySummary`, executes paired still+MP4 or experimental Motion Photo 1.0 tasks (with automatic paired fallback), and exports atomically (`IS_PENDING = 1 -> 0`) to `MediaStore` (`Movies/Pictures/Music/YuaDL`) or SAF with collision-safe `DISPLAY_NAME` readback.

### 3.6 Security, Persistence & Public-First Auto-Updater
- **`AndroidKeystoreVault` (`:core:security`)**: Hardware-backed AES-256-GCM encryption for optional Douyin/Weibo cookies and optional minimal read-only GitHub PAT; `DiagnosticsSanitizer` redacts all secrets/tokens/signed query parameters/private paths from diagnostics.
- **`YuaDatabase` (`:core:database`)**: Room schema **v5** with explicit non-destructive migrations (`MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4`, `MIGRATION_4_5`, exported schemas `1.json`–`5.json`, verified in real `sqlite3`).
- **`UpdateManager` + `AndroidApkInstaller` (`:core:updater` + `:app`)**: Public GitHub Releases API by default (no PAT needed, 6h cooldown + ETag HTTP 304 cache, optional PAT strictly fallback-only on 401/403/404/429 with cross-origin `Authorization` header stripping), verifying SemVer + monotonic `versionCode`, mandatory SHA-256, Package ID, and signing certificate match before invoking `PackageInstaller`.
