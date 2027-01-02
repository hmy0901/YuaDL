# Changelog

All notable changes to **YuaDL** are documented in this file.
Versioning follows Semantic Versioning (`SemVer 2.0.0`) with strictly monotonic Android `versionCode` (`MAJOR*1000000 + MINOR*10000 + PATCH*100 + STAGE`).

## [0.1.0-beta.9] - 2027-01-02 (`versionCode: 10009`)

### Added & Fixed (P0-A — Smart Auto Canvas, Natural Full-Bleed & Unified Static/GIF/Live Photo OES Rendering)
- **Root-Cause Fix for Unnatural Beta.8 Auto Min-Enclosing Canvas (`3240×3840`) & Side Black Bars on Portrait/Live Photos**:
  - Identified why Beta.8 `AUTO_MATCH_PHOTOS + PRESERVE_QUALITY_UNIFIED_DISPLAY` produced `3240×3840` (`0.84375`) with left/right black bars on portrait photos & Live Photos: `SlideshowPlanCalculator` applied `Wmax × Hmax` min-enclosing even in Unified Display mode (e.g., on live 100-item Douyin Live Photo post `7725308479224946662`, `Hmax = 3840` from `2160×3840` plus `Wmax = 3240` from a single `3240×2160` landscape photo yielded `3240×3840` with **`0/100`** natural full-bleed items).
  - Introduced **`SlideshowAutoAspectStrategy`** (`SMART_DOMINANT_RATIO` default; `LEGACY_MIN_ENCLOSING` preserved as selectable backup; strict 1:1 `PRESERVE_ORIGINAL_PIXELS` untouched): clusters slots with **1 slot = 1 vote** (3.5% tolerance, deterministic tie-break: count → avg visible area ratio → first appearance), computes Long-safe preserve-quality canvas $k \ge \max(\lceil W_{\max}/a \rceil, \lceil H_{\max}/b \rceil)$ aligned to hardware encoder rules — **never silently downscaling, cropping, or stretching**.
  - Live verification on `7725308479224946662` (`100` items): Smart Auto selects **`3:4` (`3240×4320`)** with **`72/100` natural full-bleed** and **`93.5%` avg visible area** (vs Legacy `3240×3840`, `0/100`, `84.2%`), retaining `100.0%` original resolution.
- **Unified Static/GIF/Live Photo OES Rendering & Complete Video Track Geometry**:
  - Added `PhotoDimension.fromVideoTrack(...)` inspecting coded size, active track `crop-left/top/right/bottom`, SAR/PAR, and `KEY_ROTATION`, and propagated `KEY_ROTATION` + `INFO_OUTPUT_FORMAT_CHANGED` handling in `AndroidSlideshowComposer` (plus recomputing still-fallback placement so fallback never stretches into video bounds).
  - Unified `EglSurfaceRenderer.renderExternalOesFrame(...)` onto `SlideshowPlanCalculator.computeUnifiedRenderGeometry(...)` (bit-identical NDC/UV placement across static tiles, animated GIFs, and Live Photo OES frames), adding `GL_NEAREST` for 1:1 OES and optional GPU 16-tap Catmull-Rom bicubic OES upscaling with safe fallback to `GL_LINEAR`.
  - Upgraded `SlideshowComposerSheetContent` to use effective per-slot Live Photo motion dimensions in preview, display Auto ratio/clusters/black-bar breakdown + one-tap tie override chips, and prioritize **`qualityPreservingRatioAlternatives` FIRST** when hardware blocks a super-4K canvas before offering user-consented downscale candidates.

### Added & Fixed (P0-B — Screen-Off / Lock-Screen / Doze Background Download Stability & Safe Recovery)
- **Root-Cause Fixes Across FGS, WakeLock, UIDT, WorkManager, Resume & Wait States**:
  - Fixed `DownloadForegroundService` premature self-stop on initial empty `(0,0)` summary before Room emitted (added 2.5s startup grace + `hasInFlightOrQueuedWorkNow()`) and eliminated duplicate collector leaks on repeated `startOrUpdate`.
  - Upgraded `DownloadForegroundService` to official Android 14–16 (`targetSdk 36`) `dataSync|mediaProcessing` FGS types, strictly bounded 10-min `PARTIAL_WAKE_LOCK` released immediately on idle/waiting/pause/cancel/`onTimeout`/`onDestroy`, interactive Pause/Cancel notification actions, ANR-safe `onTimeout` handoff, and real awaiting `DownloadRecoveryWorker`.
  - Added API 34+ **`DownloadTransferJobService`** (`RUN_USER_INITIATED_JOBS`, `setUserInitiated(true)`, `setNotification(...)`, single-owner handoff via `DownloadOrchestrator.runBackgroundRecoveryUntilSettled("UIDT_JOB")`).
  - Added explicit non-error recoverable states **`RECOVERING`**, **`WAITING_FOR_NETWORK`**, and **`WAITING_FOR_SYSTEM`** strictly separated from user `PAUSED` and terminal `FAILED` (never overriding user pause/cancel; auto-resuming via `ConnectivityManager.NetworkCallback`, WorkManager exponential backoff + jitter, or foreground `onResume`; deferring screen-off hardware codec failures to `WAITING_FOR_SYSTEM` with staging preserved).
  - Hardened single-stream `DownloadEngine` resume with `.partmeta.json` + **`If-Range` / strong `ETag`** validator checks (clean restart on server version rotation, zero corrupt byte stitching) and added one-shot legal expired-URL (`HTTP 403/410`) re-resolution of the exact same asset via `assetRefresher`.
  - Added **`BackgroundHealthDiagnostics`** (monotonic-clock lifecycle trail + sanitized power/Doze/network/notification snapshot) and an optional **「背景與熄屏下載穩定性（選用）」** card in Settings (including Samsung One UI guidance, honest battery disclosure, and optional Android Battery / App Info launchers — never forcing exemption).

### Improved (P1 — Cold Extraction Latency, Room v6 & 4-Locale Parity)
- **RFC 8305 Interleaved Dual-Stack DNS & Single-Fetch Audio Probe**:
  - Added `InterleavedDualStackDns` wrapping `Dns.SYSTEM` (IPv6-first RFC 8305 interleaving with 120s per-IP connect-failure cooldown & 3-min healthy-IP promotion recorded via `EventListener`; never disables IPv6 or hardcodes external DNS) and fixed `MediaInspector.probeRemoteAudio` double semaphore acquisition / duplicate HTTP range fetch.
  - Measured live on `7725127792552019593` (3-run median): cold extraction dropped from Beta.8 `82,839 ms` to **`3,359 ms`** (`3,144–4,148 ms`), warm extraction from `3,915 ms` to **`2,425 ms`** (`2,006–2,658 ms`), while honestly noting live CDN IPv6/IPv4 edge variance.
- **Non-Destructive Room Migration (`v5 → v6`) & Localization**:
  - Added `MIGRATION_5_6` (`autoRetryCount`, `waitReason`, `nextRetryAtEpochMs`, `lastHttpStatus`, `expectedValidator`, `backgroundEventsJson`; exported schema `6.json`; verified in real `sqlite3` across `v1→v6`, `v2→v6`, `v3→v6`, `v4→v6`, `v5→v6`) and expanded 4-locale parity to **`472 keys × 4`** with zero Simplified Chinese leakage in `zh-TW`.
- **Honest Verification Status (`Pending Real Device`)**: Real-device hardware `MediaCodec`/GLES OES rendering, super-4K, Samsung Gallery Motion Photo 1.0, and physical screen-off/Doze/Samsung One UI stability tests remain **Pending Real Device (Galaxy S25 Ultra / Tab S9)**.

---

## [0.1.0-beta.8] - 2026-12-31 (`versionCode: 10008`)

### Added & Fixed (P0-A — Douyin Live / Motion Photos: `7725308479224946662`)
- **Root-Cause Fix for Douyin `/share/slides/<id>/` Live Photos**:
  - Identified why Beta.7 missed Live Photo video tracks on `https://www.iesdouyin.com/share/slides/7725308479224946662/`: `/share/slides/` serves a client-side SPA shell and Beta.7 fell back to `/share/note/`, which strips `images[i].video`, `clip_type`, and `live_photo_type` while shrinking still photos.
  - Added anonymous official `slidesinfo?aid=6383` endpoint extraction (`DouyinExtractor.fetchSlidesInfoDetail`) with unshrunk still URL filtering and `/aweme/v1/play/?video_id=<uri>&ratio=default&line=0` probing, verified live on `7725308479224946662` (`@en王翊恩工作室`): all **100 items (`66` Live Photos + `34` static)** extracted cleanly with **4K (`2160×3840`) 50fps HEVC Master MP4s** (`7.77 MB` on Slot #1, `18.01 MB` on Slot #2, `frameDiffMAE = 20.16`, audio present) vs 720p H.264 default `play_addr`.
- **Real Container/Frame Header Inspection, In-App Playback & Download Modes**:
  - Upgraded `ImageHeaderParser` with real magic/container/frame parsing for GIF (frame count/delays/loop, distinguishing 1-frame vs animated), APNG (`acTL`), WebP (`VP8X`/`ANIM`/`ANMF`), HEIF (`msf1`/`avis`), and single-file JPEG Motion Photo detection.
  - Added pure-Kotlin `GifFrameDecoder` (GIF87a/89a multi-frame LZW decoder) and upgraded `PhotoLightboxDialog` to play Live Photo MP4 (`VideoView` with audio toggle) and animated GIF frames directly inside the app.
  - Added 4 explicit motion download modes (`COMPLETE_MOTION_PHOTO` default, `STATIC_IMAGE_ONLY`, `MOTION_VIDEO_ONLY`, `ORIGINAL_ANIMATED_FILE`), reliable default **paired output** (still + companion MP4 linked via `pairId`), and opt-in **Lossless Android Motion Photo 1.0 single-file packager (`MotionPhotoPackager`, Experimental / Pending Real Device Samsung Gallery Verification)** preserving original EXIF verbatim and SHA-256 self-verifying the embedded MP4 (`mp4ShaExact = true` on all 4 tested live slots `#1/#2/#30/#100`), with automatic paired fallback and strict guard never reporting static-only fallback as motion success.

### Added & Fixed (P0-B — Local Slideshow Unified Photo Display Size & Motion Photo Composition; Independent of `7725308479224946662`)
- **Unified Visual Photo Size Mode (`PRESERVE_QUALITY_UNIFIED_DISPLAY`, New Unset Default)**:
  - Preserved Beta.7 strict 1:1 (`PRESERVE_ORIGINAL_PIXELS`), `FIT_CANVAS`, and `FILL_CANVAS_CROP` while adding `PRESERVE_QUALITY_UNIFIED_DISPLAY` as the new unset default without overwriting any explicitly saved Beta.7 preference on upgrade.
  - Uses the exact same full enclosing canvas (`Cw × Ch`, e.g., `3240×5760` in 9:16), never downscales (`scale >= 1.0`, `inSampleSize = 1`), never crops, upscales smaller photos uniformly via a GPU **16-tap Catmull-Rom bicubic shader** (`EglSurfaceRenderer`, 2px tile apron + texel-center UV clamp + software bicubic fallback) so same-aspect photos render at identical size, and honestly reports `100.0%` pixel retention (never `>100%`) plus upscaled count and scale range.
- **Real Frame-by-Frame Motion Photos in Local Slideshow Composition (`AndroidSlideshowComposer`)**:
  - Upgraded `AndroidSlideshowComposer` (`composeAssets`) to decode Live Photo MP4s frame-by-frame via `MediaCodec` → `SurfaceTexture` external OES shader and animated GIFs via `GifFrameDecoder` in exact original album order, looping/trimming to slide duration with exact rational PTS and `MotionAudioPolicy` (default `MUTE_MOTION_KEEP_BGM`).
  - Unsupported animated containers (WebP/APNG/HEIF) explicitly fail with `MOTION_CONTAINER_UNSUPPORTED` rather than silently exporting static frame 0.

### Added & Improved (P0-C — High-Speed Download Pipeline, Shared Cache, Staged Progress & Observability)
- **Transport & Concurrency Upgrades**:
  - Unified shared OkHttp `ConnectionPool(16, 5m)` & `Dispatcher(32/8)` with HTTP/2 multiplexing, tuned `10s/25s` timeouts, `HostHealthTracker` mirror-first failover, bounded gallery & slideshow pre-fetch concurrency (default `4`, configurable `1–8` in Settings), and adaptive `429`/`503` `Retry-After` + jitter backoff.
  - Added **Safe Bounded 2–4 Segment Ranged Downloader** (`DownloadEngine`) using `probeRangeOrStreamDirect` (zero wasted request on HTTP 200 servers), strict HTTP 206 + `Content-Range` + strong `ETag`/`Last-Modified` + `If-Range` guards, `.segmeta.json` segment resume, and clean single-stream fallback.
  - Added shared **`VerifiedAssetCache`** (atomic SHA-256 verification, 7-day TTL, 1.5 GiB LRU cap inside `cacheDir`) shared across gallery downloads, slideshow pre-fetch, and retries.
  - Added monotonic-clock **`TransferTelemetrySummary`**, 400ms throttled Room progress writes, and staged UI progress (`RESOLVING` / `PROBING` / `DOWNLOADING` / `PACKAGING` / `SAVING`).
- **Measured Real-Network Performance (3-Run Median, 100% SHA-256 Parity)**:
  - **58-Photo + BGM (`7725127792552019593`, `28.08 MB`)**: Cold cache (`conc=4`) median **`4,521 ms` (`5.92 MiB/s`)** — **19.1× faster** than Beta.7 sequential slideshow fetch (`86,380 ms`) and **2.34× faster** than Beta.7 batch (`10,578 ms`); warm shared cache median **`185 ms` (`59/59` hits, `0` network requests — 467× faster)**.
  - **Single-File 16.5 MiB Douyin HEVC (`6961737553342991651`, exact SHA-256 `3d3de669d118442a...`)**: Safe 3-segment median **`2,534 ms` (`6.52 MiB/s`)** — **1.92× faster** than same-window 1-stream (`4,857 ms`) and **1.61× faster** than Beta.7 baseline (`4,068 ms`).

### Improved (P1 — Weibo Motion/GIF, Room v5 & 4-Locale Parity)
- Upgraded `WeiboExtractor` (`video_hd` > `video` > `video_src` with backup failover URLs, original `.gif` preserved verbatim, honest `MOTION_UNAVAILABLE`), live-verified on Weibo GIF `RyiCHklim` (`5381747434848422`, `540×960`, `6.37 MB` `.gif`) and MockWebServer-verified for Weibo LivePhoto (real Weibo LivePhoto remains `Pending Real User Sample`).
- Added non-destructive **Room migration `v4 → v5`** (`pairId`, `motionType`, `motionOutputMode`, `motionVideoUrl`, `motionBackupUrlsJson`, `telemetrySummary`, `progressStage`, `companionUri`, `companionFileName`; exported schema `5.json`; verified in real `sqlite3` across `v1→v5`, `v2→v5`, `v3→v5`, `v4→v5`), companion file cleanup on history deletion, and **433 keys × 4** 100% localization parity with zero Simplified Chinese leakage in `zh-TW`.
- **Honest Verification Status (`Pending Real Device`)**: Real-device hardware `MediaCodec` (GPU bicubic unified slideshow, OES Live Photo slideshow decoding, super-4K) and Samsung Gallery single-file Motion Photo 1.0 compatibility remain **Pending Real Device (Galaxy S25 Ultra / Tab S9)**.

---

## [0.1.0-beta.7] - 2026-12-31 (`versionCode: 10007`)

### Fixed & Upgraded (P0 — Original 1:1 Pixel Preservation, Extended Canvas & Hardware Pre-flight)
- **Root-Cause Fixes for Beta.6 Galaxy S25 Ultra Reports (`3240×2058` Auto / `1822×3240` 9:16)**:
  - Identified why Beta.6 shrank `3240×2160` originals down to `1822×1215` (31.6% pixel retention) in 9:16 and `3087×2058` in Auto: `SlideshowPlanCalculator` hardcoded a `2160×3840` 4K cap even for `ORIGINAL_MAX` and clamped the canvas long edge to `maxPhotoLong = 3240` regardless of aspect ratio.
  - Added three explicit **Canvas Fit Modes** (`SlideshowCanvasFitMode`): **Preserve Original Pixels (`PRESERVE_ORIGINAL_PIXELS`, default on `ORIGINAL_MAX`)**, **Fit Output Canvas (`FIT_CANVAS`)**, and **Fill Canvas Crop (`FILL_CANVAS_CROP`)**, with explicit mutual-consistency rules so fixed presets (`720p`/`1080p`/`2K`/`4K`) can never simultaneously promise 1:1 original pixels.
  - Implemented **Long-safe exact ratio & alignment canvas math** in `SlideshowPlanCalculator`: reads true EXIF-applied decoded dimensions (`Wmax`, `Hmax`), reduces `a:b`, computes `k >= max(ceil(Wmax/a), ceil(Hmax/b))` stepped up by `lcm(alignW/gcd(a,alignW), alignH/gcd(b,alignH))` so `a*k × b*k` preserves 1:1 pixels and encoder alignment simultaneously (`3240×2160 → 9:16 = 3240×5760`; `1920×1080 → 9:16 = 1926×3424`; stricter 16×16 alignment adjusts upward cleanly to `3312×5888`). Auto aspect in 1:1 mode uses the smallest aligned enclosing canvas `ceil_align(Wmax) × ceil_align(Hmax)` (`3240×2160` for the 58-photo Douyin sample) with clear decision disclosure.
  - **Direct Tiled EGL/GLES2 1:1 Rendering (`EglSurfaceRenderer` + `AndroidSlideshowComposer`)**: eliminated full-canvas software `Bitmap` allocation (saving ~75 MB heap at `3240×5760`), uploading photos directly into `<= GL_MAX_TEXTURE_SIZE` GL tiles with `highp float` fragment coordinates, pixel-exact NDC quads, `GL_NEAREST` in 1:1 mode (`GL_LINEAR` only when scaling), `inSampleSize = 1` / `inScaled = false`, and filter-free exact EXIF 90°/180°/270°/flip permutations — accurately handling odd sizes, mixed orientations, and small photos (never upscaled). Honest disclosure maintained: direct downloads remain un-transcoded while local slideshow synthesis is still lossy video encoding.
  - **Dynamic `VideoCapabilities` + EGL/GL Limit Query + Real `MediaCodec.configure/start` Pre-flight & Zero Silent Downgrade**: queries `VideoCapabilities` (`supportedWidths/Heights`, alignment, `isSizeSupported`, `areSizeAndRateSupported`, `bitrateRange`) and `GL_MAX_TEXTURE_SIZE`/`GL_MAX_VIEWPORT_DIMS` via offscreen EGL Pbuffer probe, validates via real `MediaCodec.configure` + `createInputSurface` + `start` (both live in the Composer Sheet and at runtime), prefers hardware encoders without substituting high-power software encoders or FFmpeg, and blocks unsupported 1:1 canvases cleanly with exact reason, 1:1 alternatives (Auto aspect / lower FPS / alternate codec), and capability-verified downscale candidates showing effective scale ratio & pixel retention % requiring explicit user consent.

### Fixed (P0 — Filename & Duration Consistency: `slideshow_58p_174s` vs `56s`)
- **Root-Cause Fixes for Beta.6 Duration Drift & Stale Filename**:
  - Identified two compounding bugs: (1) `DownloadOrchestrator.enqueueLocalSlideshow` computed filename duration from default `58 × 3.0s = 174s`, ignoring `MATCH_MUSIC_DURATION` (`57.0s`) and exporting with the stale pre-encode filename; (2) integer truncation (`57000 / 58 = 982ms`) combined with per-segment frame rounding (`round(982 * 30 / 1000) = 29 frames`) emitted `58 × 29 = 1,682` frames (`56.07s` instead of `57.00s`), causing ~0.9s A/V mismatch and Gallery showing `56s`.
  - Switched `SlideshowPlanCalculator` & `AndroidSlideshowComposer` to **frame-exact cumulative segment boundaries** (guaranteeing all 58 photos appear in exact order with `sum(frameCount) == totalVideoFrames = 1,710` for 57.00s @ 30fps) and **exact rational PTS** `(frameIndex * 1_000_000L) / fps` with normalized audio loop/trim alignment across all policies (`MATCH_PHOTOS_TRIM_OR_LOOP`, `MATCH_MUSIC_DURATION`, `NO_AUDIO`).
  - Upgraded `AndroidMediaInspector` to cross-check `MediaMetadataRetriever` + `MediaExtractor` (per-track video/audio durations) + `Mp4HeaderParser`, introduced unified `DurationRounding.msToDisplaySeconds` (round half-up, min `1s`) across filenames, UI, history, and detail sheets, regenerated the final export filename AFTER post-mux verification (preserving trailing `_slideshow_<N>p_<S>s_<W>x<H>.mp4`), and upgraded `StorageExporter` with collision-safe MediaStore uniqueness checks and `DISPLAY_NAME` readback to prevent overwriting existing files.

### Added & Improved (P1 — Diagnostics, Composer Sheet, Room v4 & 4-Locale Parity)
- Upgraded `SlideshowComposerSheetContent` to display planned canvas, max source photo size, rendered size/range, scale/crop/pixel-retention status, encoder HW/SW tag + GL limits + live `configure/start` pre-flight status, duration, bitrate, and estimated size, plus full blocked-canvas candidate workflow.
- Enriched privacy-sanitized diagnostic reports with per-photo input sizes & EXIF histogram, requested vs actual canvas, per-photo rendered rects/scale/retention, encoder capabilities + GL limits + pre-flight status, emitted vs muxed frame counts, first/last video & audio PTS, per-track measured durations, and final exported filename.
- Added non-destructive **Room migration `v3 → v4`** (`DownloadTaskEntity.verifiedDurationMs`, exported schema `4.json`, verified in real `sqlite3` for `v1 → v2 → v3 → v4`, `v2 → v3 → v4`, and `v3 → v4`), fixed completed slideshow task file size display, and maintained 100% 4-locale key parity (**389 keys × 4**, zero Simplified Chinese leakage in `zh-TW`).
- **Honest Verification Status (`Pending Real Device`)**: Host lacks connected ADB device and `/dev/kvm` ACL; all unit, tiled 1:1 rasterization, Room migration, live 18/18 Douyin/Weibo regressions, and Host FFmpeg 58-photo AUTO (`3240×2160`) + 9:16 (`3240×5760`) auxiliary checks passed, while real Android hardware super-4K `MediaCodec` encoding remains **Pending Real Device (Galaxy S25 Ultra / Tab S9)**.

---

## [0.1.0-beta.6] - 2026-12-31 (`versionCode: 10006`)

### Fixed & Rebuilt (P0 — Local Slideshow `IllegalArgumentException` Diagnostic Candidate — Pending Real Device Acceptance)
- **Deep Audit & Architecture Rebuild of `AndroidSlideshowComposer` + `EglSurfaceRenderer`**:
  - Audited Beta.5's `AndroidSlideshowComposer` and identified concrete `IllegalArgumentException` failure paths on Snapdragon/Samsung `MediaCodec`: unvalidated encoder selection (including `.secure` risk and unchecked `VideoCapabilities.areSizeAndRateSupported`/alignment/bitrateRange), `COLOR_FormatYUV420Flexible` `getInputImage()`/`queueInputBuffer()` stride/size mismatch on vendor hardware buffers, raw `BufferInfo` flags/B-frame PTS ordering in `MediaMuxer`, and fixed 512 KB `MediaExtractor` read buffer.
  - Rebuilt primary encoding path onto **`COLOR_FormatSurface` + lightweight EGL14/GLES2 (`EGLExt.eglPresentationTimeANDROID`)** with bounded-stride `ByteBuffer` fallback, single-pass MP4 muxing (video + lossless AAC copy or MediaCodec AAC transcode), dynamic audio buffer sizing, explicit SDR BT.709 signaling (`KEY_MAX_B_FRAMES = 0` with minimal-format configure retry), strict monotonic PTS, and sanitized muxer flags.
  - **Honest Verification Status (`BLOCKED / Pending Real Device`)**: Host environment has no connected ADB device and `/dev/kvm` lacks user ACL for Android 15 x86_64 emulator launch. Therefore `v0.1.0-beta.6` is shipped as a signed diagnostic candidate with compiling `androidTest` instrumentation suite (`SlideshowComposerReproTest`); final bug-fix acceptance awaits real-device verification on **Galaxy S25 Ultra / Tab S9**.
- **In-App Privacy-Sanitized Diagnostic Reports (Zero Root / ADB)**:
  - Added `DiagnosticsSanitizer` redacting Cookies, Bearer/Authorization headers, GitHub PATs (`github_pat_`/`ghp_`), signed CDN query parameters, and private filesystem paths.
  - Every failed slideshow or download task records its failure stage, localized guidance, and raw exception/stack trace; users can one-tap **Copy Diagnostics** or **Export Diagnostics (.txt)** via Android SAF `CreateDocument`.
- **Verified Staging Asset Preservation & Badge Fix**:
  - Fixed misleading `本機合成（已編碼）` badge on queued/encoding/failed tasks: Downloads UI now displays **`本機合成（需編碼）`** until encoding and output integrity verification complete (`status == COMPLETED`).
  - Preserved verified slideshow staging assets (`staging/synth_<taskId>/` + `manifest.json` with SHA-256) on failure so retries skip re-downloading all 58 photos; added **Clear Staging Cache** in Settings + startup 7-day TTL / 1.5 GB hygiene (never touching exported MediaStore/SAF media).

### Added (P0 — Highest-Quality Local Slideshow Options)
- Upgraded `SlideshowPlanCalculator` & `SlideshowComposerSheetContent` with:
  - Output resolution presets: **Max Original Photo Size (`ORIGINAL_MAX`, default, zero meaningless upscaling)**, **4K**, **2K**, **1080p**, **720p**.
  - Selectable canvas aspect ratios (`AUTO_MATCH_PHOTOS`, `9:16`, `3:4`, `16:9`, `3:2`, `1:1`) with centered aspect-preserving letterboxing (zero cropping).
  - Dynamic hardware `MediaCodec` capability query for **HEVC (H.265, default when supported)** and **H.264 (AVC)**, **24 / 30 / 60 FPS (default 30)**, **Auto High** or **Manual bitrate (`5–100 Mbps`, clamped to encoder range)**, live aligned-dimension preview, estimated MP4 size, honest SDR BT.709 disclosure, and explicit `PlanAdjustment` notices (zero silent downgrade).
  - Non-degrading `computeInSampleSize` guaranteeing decoded photos are never smaller than their target draw rectangle.
- Downloaded & FFprobe-verified **all 58/58 photos + 57.0s M4A BGM** from `https://v.douyin.com/VydVa8AHacg/` (`7725127792552019593`) and verified the full 58-photo `ORIGINAL_MAX` (`3232×2048`, 30fps, 116.01s, AAC stream-copy) pipeline on Host FFmpeg/FFprobe (0 decode errors; explicitly distinguished from on-device MediaCodec verification).

### Added (P0 — Download & History Detail Sheets, Full Original Copy & Safe Delete)
- **Complete Original Copy (`ExpandableCopySection`)**:
  - Home (`MediaItemCard` & `PhotoNoteCard`), Download Detail Sheet, and History Detail Sheet now render full original post copy inside `SelectionContainer` (native partial selection & copy) with expand/collapse and one-tap **Copy All**, preserving raw line breaks, Emoji, Hashtags, punctuation, and original language.
  - Upgraded `WeiboExtractor` to read `longText.longTextContent` (with safe `/ajax/statuses/longtext` fallback) so long Weibo posts are never truncated.
- **Download & History Detail Sheets (`MediaDetailSheets.kt`)**:
  - Tap any Download or History card to inspect full copy, author, post ID, canonical/source URL, media type, status, probed resolution/codec/FPS/bitrate/size/timestamp/file path, and failure diagnostics (strictly separating **N/A** vs **Unknown**).
  - Supports Open/Play & Share with file-existence checks, Open Original Post, **Re-parse & Download** (resolves expired CDN links & automatically backfills missing copy on legacy Beta.1–Beta.5 rows), and batch photo inspection/retry.
- **Safe Single/Batch Delete, Clear Failed & Legacy Misclassified Video Guard**:
  - Added long-press multi-select & batch removal in Downloads and History, plus **Clear Failed** in Downloads.
  - Deleting active tasks requires cancel confirmation first and cleans up all internal staging/temp files atomically without touching exported media.
  - History delete defaults to **record-only**; opting into physical file deletion checks shared `contentUri`/`filePath` reference counts so shared files are protected.
  - Added `isLegacyMisclassifiedPhotoNoteVideo()` guard preventing Beta.4 misclassified Douyin photo-note audio records from being retried as broken videos, routing directly to Re-parse instead.
- **Non-Destructive Room Migration (`v2 → v3`)**:
  - Added `MIGRATION_2_3` preserving 100% of Beta.1–Beta.5 history & queue rows, verified in real `sqlite3` for both `v1 → v2 → v3` and `v2 → v3` against exported Room schemas `1.json`, `2.json`, and `3.json`.

---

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
