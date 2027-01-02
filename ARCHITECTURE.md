# YuaDL Architecture (`v0.1.0-beta.9`)

## 1. Design Principles

1. **Engine-First Quality (Anonymous by Default)**: Direct platform CDN downloads with zero re-encoding, zero bitrate inflation, and honest separation of **Probed (`實測`)**, **Declared (`宣告`)**, **Estimated (`估算`)**, **Unknown (`未知`)**, and **Not Applicable (`不適用`)** metadata. Works anonymously by default while retaining optional local-encrypted user login.
2. **Clean Multi-Module Isolation**: All extraction, format ranking, ISO BMFF & image/motion container inspection, lossless Motion Photo packaging, GIF frame decoding, slideshow planning, streaming/segmented downloading, verified caching, and update verification live in pure Kotlin/JVM Gradle modules so they can be unit-tested and live-verified independently of Android UI.
3. **Lightweight Native Android Implementation**: No WebView UI shell, no third-party parsing backend, and no bloated FFmpeg binary bundled in the APK. Local slideshow synthesis uses Android's built-in `MediaCodec` + `MediaMuxer` + `MediaExtractor` + lightweight `EGL14/GLES2` (`EglSurfaceRenderer`) with direct tiled texture upload, 1:1 `GL_NEAREST`, GPU 16-tap Catmull-Rom bicubic upscaling, and external OES `SurfaceTexture` decoding for Live Photo MP4 frames.
4. **Android 12–17 Compliance**: Mandatory Edge-to-Edge (`enableEdgeToEdge` + `WindowInsets.safeDrawing`), unrestricted large-screen resizability (`sw >= 600dp` adaptive `NavigationRail` + two-pane UI for tablets like Galaxy Tab S9), Per-app Language (`AppCompatDelegate.setApplicationLocales`), `dataSync|mediaProcessing` Foreground Service with bounded `PARTIAL_WAKE_LOCK` and ANR-safe `onTimeout` handoff, API 34+ User-Initiated Data Transfer `JobService`, and real awaiting `WorkManager` recovery.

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
    database[":core:database (Room DB v6 + Exported Schemas 1..6)"]
    network[":core:network (Shared OkHttp Pool, RFC 8305 InterleavedDualStackDns, HostHealthTracker, TransferMetrics)"]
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

## 3. Core Engines & Data Flow (`v0.1.0-beta.9`)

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
- **Smart Auto Aspect (`SlideshowAutoAspectStrategy`) & Four Explicit Canvas Fit Modes**:
  1. **`PRESERVE_QUALITY_UNIFIED_DISPLAY`** *(Unset default; never overwrites saved preference)*: When `AUTO_MATCH_PHOTOS` is active, Beta.9 defaults to **`SMART_DOMINANT_RATIO`** (1 slot = 1 vote clustering with 3.5% tolerance and deterministic tie-break: count → avg visible area ratio → first appearance) computing Long-safe $k \ge \max(\lceil W_{\max}/a \rceil, \lceil H_{\max}/b \rceil)$ aligned to encoder boundaries so matching portrait/landscape photos & Live Photos fill edge-to-edge without unnecessary side black bars while preserving 100% original resolution (no downscaling, no cropping, no stretching). **`LEGACY_MIN_ENCLOSING`** (`Wmax × Hmax`) remains selectable as backup.
  2. **`PRESERVE_ORIGINAL_PIXELS`** *(Beta.7 strict 1:1)*: Preserves legacy min-enclosing (`Wmax × Hmax`) and direct tiled EGL/GLES2 `GL_NEAREST` rendering without scaling any photo.
  3. **`FIT_CANVAS`** & **`FILL_CANVAS_CROP`**: Fixed presets (`720p`/`1080p`/`2K`/`4K`) with Smart Auto orientation support, enforcing mutual consistency against 1:1 modes.
- **Hardware Pre-flight & Zero Silent Downgrade**: Queries `VideoCapabilities` + offscreen EGL `GL_MAX_TEXTURE_SIZE`/`GL_MAX_VIEWPORT_DIMS`, validates via real `MediaCodec.configure` + `createInputSurface` + `start`, and when blocking an unsupported canvas surfaces **quality-preserving hardware-supported ratio/strategy alternatives FIRST** (`qualityPreservingRatioAlternatives`) ahead of explicit-consent downscale candidates.
- **Unified Static/GIF/Live Photo OES Rendering & Frame-Exact Timing**: `PhotoDimension.fromVideoTrack(...)` parses video track coded dims, `crop-left/top/right/bottom`, SAR/PAR, and `KEY_ROTATION`; `SlideshowPlanCalculator.computeUnifiedRenderGeometry(...)` shares identical NDC/UV placement across tiled static bitmaps, `GifFrameDecoder` frames, and `EglSurfaceRenderer.renderExternalOesFrame(...)` (`GL_NEAREST` for 1:1 OES + optional GPU 16-tap Catmull-Rom bicubic OES shader with safe `GL_LINEAR` fallback). Uses cumulative integer frame counts + rational PTS `(frameIndex * 1_000_000L) / fps` and post-mux `MediaExtractor`/`MediaMetadataRetriever` verification + `DurationRounding.msToDisplaySeconds`.

### 3.5 High-Speed Transport, Screen-Off Stability & Orchestration (`:core:network`, `:core:downloader`, `:app`)
- **Shared Network Pool & RFC 8305 Dual-Stack DNS (`YuaHttpClientFactory`)**: Shared `ConnectionPool(16, 5m)` & `Dispatcher(32/8)` with HTTP/2 multiplexing, `InterleavedDualStackDns` wrapping `Dns.SYSTEM` (IPv6-first interleaving + 120s per-IP connect-failure cooldown & 3-min healthy-IP promotion; never disables IPv6 or hardcodes external DNS), `HostHealthTracker` mirror-first failover, and `TransferMetricsCollector`.
- **`DownloadEngine` & `VerifiedAssetCache`**:
  - Adaptive `429`/`503` `Retry-After` + jitter backoff, bounded concurrency (`1..8`, default `4`), download-time `QualityMismatchDetected` guard, and structured recoverability/expired-URL (`403`/`410`) classification.
  - **Version-Safe Resume (Single-Stream & Bounded 2–4 Segment)**: Single-stream `.partmeta.json` and segmented `.segmeta.json` both enforce `If-Range` + strong `ETag`/`Last-Modified` + `Content-Range` bounds verification so post-sleep server version changes cleanly restart rather than stitching corrupt bytes.
  - **Shared `VerifiedAssetCache`**: Atomic temp-to-final commit with SHA-256 verification, 7-day TTL, and 1.5 GiB LRU cap strictly inside `cacheDir`.
- **Background & Screen-Off Stability (`DownloadForegroundService`, `DownloadTransferJobService`, `DownloadRecoveryWorker`, `DownloadOrchestrator`, `BackgroundHealthDiagnostics`)**:
  - `DownloadForegroundService` (`dataSync|mediaProcessing`) guards against startup `(0,0)` premature self-stop, deduplicates summary collectors, holds a strictly bounded 10-min `PARTIAL_WAKE_LOCK` released immediately on idle/waiting/pause/cancel/`onTimeout`/`onDestroy`, and hands off cleanly to `DownloadRecoveryWorker` (which awaits `runBackgroundRecoveryUntilSettled`).
  - API 34+ `DownloadTransferJobService` registers a User-Initiated Data Transfer job (`setUserInitiated(true)`, `setNotification`) delegating to the single-owner `DownloadOrchestrator`.
  - Recoverable failures transition into `WAITING_FOR_NETWORK` / `WAITING_FOR_SYSTEM` / `RECOVERING` (strictly distinct from user `PAUSED` and terminal `FAILED`), auto-resuming on `ConnectivityManager.NetworkCallback`, WorkManager backoff, or `onAppForegrounded()`, with one-shot legal `403`/`410` same-asset URL refresh and sanitized monotonic lifecycle diagnostics.

### 3.6 Security, Persistence & Public-First Auto-Updater
- **`AndroidKeystoreVault` (`:core:security`)**: Hardware-backed AES-256-GCM encryption for optional Douyin/Weibo cookies and optional minimal read-only GitHub PAT; `DiagnosticsSanitizer` redacts all secrets/tokens/signed query parameters/private paths from diagnostics.
- **`YuaDatabase` (`:core:database`)**: Room schema **v6** with explicit non-destructive migrations (`MIGRATION_1_2` through `MIGRATION_5_6`, exported schemas `1.json`–`6.json`, verified in real `sqlite3`).
- **`UpdateManager` + `AndroidApkInstaller` (`:core:updater` + `:app`)**: Public GitHub Releases API by default (no PAT needed, 6h cooldown + ETag HTTP 304 cache, optional PAT strictly fallback-only on 401/403/404/429 with cross-origin `Authorization` header stripping), verifying SemVer + monotonic `versionCode`, mandatory SHA-256, Package ID, and signing certificate match before invoking `PackageInstaller`.
