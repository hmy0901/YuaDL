# YuaDL Quality Benchmark Report (`v0.1.0-beta.9`)

**Date**: 2027-01-02  
**Version Tested**: `v0.1.0-beta.9` (`versionCode = 10009`, building on verified `v0.1.0-beta.2`–`beta.8` baselines)  
**Verification Toolchain**: `FFprobe` & `FFmpeg` (BtbN static LGPL build `2026-12-24`), YuaDL `MediaInspector` (`Mp4HeaderParser`, `ImageHeaderParser`, `MotionPhotoPackager`), `SlideshowPlanCalculator`, `DownloadPerformanceBenchmarkTest`

---

## 1. Methodology & Honesty Policy

- All 10 files below were extracted, ranked, and downloaded end-to-end by YuaDL's production Kotlin engines (`DouyinExtractor`, `WeiboExtractor`, `MediaFormatSelector`, `DownloadEngine`, `DefaultMediaInspector`) in `EndToEndBenchmarkTest` (`AuthContext.ANONYMOUS` — **no login required**).
- Every downloaded file was independently inspected by `FFprobe`, decoded end-to-end by `FFmpeg -v error -f null -` (0 decode errors on all 10 files), and hashed via `FFmpeg -c copy -f streamhash -hash sha256`.
- Direct-CDN bit-exact `SHA-256` comparisons on all files ≤ 35 MB (7/7 exact matches) plus streamhash & 0.000% bitrate parity on 148–165.5 MB masters confirm **zero re-encoding, zero upscaling, and zero bitrate inflation**.
- **HiViTool Specific-Video Disclaimer**: Because the user has **not** provided the exact share link of the `@en王翊恩` vlog (`845 MB 3840×2160 UHD HEVC AAC 30fps 超高清HD.mp4`) or HiViTool's output files / official APK, **exact same-video parity on that specific video remains `Pending User Sample`**. All claims below are strictly backed by independently verified public Douyin and Weibo videos.

---

## 2. Douyin Live End-to-End Quality Results (`AuthContext.ANONYMOUS` — No Login!)

### 2.1 Full End-to-End Downloads (FFprobe + FFmpeg Verified)

| Douyin Video ID | Beta.1 Best (Anon) | **Beta.2 Selected Stream (Anon)** | FFprobe Resolution | FPS | Video Codec / Profile / Depth | FFprobe Video Bitrate | Audio Codec / Bitrate | File Size | Watermark | Clean Decode | Bit-Exact / Streamhash |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **`7371419627584326947`** | 1080×1920 H.264 540 kbps (0.49 MB) | `dy_play_default` *(Master)* | **2160×3840 (4K UHD)** | **30.0** | **HEVC Main (`yuv420p`, bt709)** | **6,588 kbps** | AAC 125 kbps / 44.1 kHz | 5.40 MB | No Watermark | **Pass (0 err)** | **Exact Match** (`d1850e36...`) |
| **`7691883287798762787`** | 1080×1920 H.264 1,020 kbps (5.46 MB) | `dy_play_default` *(Master, `m.douyin` fallback)* | **1440×2560 (2K QHD)** | **60.0** | **HEVC Main 10 (`yuv420p10le`, 10-bit, bt709)** | **32,643 kbps** | AAC 166 kbps / 44.1 kHz | 165.49 MB | No Watermark | **Pass (0 err)** | **Streamhash Verified** (`f89e29f7...`) |
| **`6961737553342991651`** | 1080×1920 H.264 2,409 kbps (6.28 MB) | `dy_play_default` *(Master)* | **1080×1920** | 30.0 | **HEVC Main (`yuv420p`, bt709)** | **6,888 kbps** | AAC 127 kbps / 44.1 kHz | 16.52 MB | No Watermark | **Pass (0 err)** | **Exact Match** (`3d3de669...`) |
| **`6953975910773099811`** | 720×886 H.264 1,140 kbps (2.62 MB) | `dy_play_default` *(Master)* | **1080×1330** | 30.0 | **HEVC Main (`yuv420p`, bt709)** | **5,636 kbps** | AAC 127 kbps / 44.1 kHz | 11.83 MB | No Watermark | **Pass (0 err)** | **Exact Match** (`d5a1cdf6...`) |
| **`6963263655114722595`** | 720×1280 H.264 1,715 kbps (3.49 MB) | `dy_play_default` *(Master)* | **1080×1920** | 30.0 | **H.264 High (`yuv420p`, bt709)** | **7,341 kbps** | AAC 111 kbps / 44.1 kHz | 13.40 MB | No Watermark | **Pass (0 err)** | **Exact Match** (`da796b7c...`) |

### 2.2 Additional Live-Probed Anonymous Douyin Masters (Tail-`moov` Range Probing & Multi-Strategy Selection)

| Douyin Video ID | Beta.1 Best (Anon) | **Beta.2 `HIGHEST_OVERALL` (Probed Live)** | **Beta.2 `HIGHEST_COMPATIBILITY` (Probed Live)** | Distinct Formats | Notes |
| :--- | :--- | :--- | :--- | :---: | :--- |
| **`7717210418007002408`** | 1920×1080 H.264 2.56 Mbps (544.8 MB) | **3840×2160 (4K UHD) 29.97fps HEVC 10-bit, 15.06 Mbps, AAC 320 kbps, 3.20 GB** (`range=true`) | 1920×1080 H.264 (544.8 MB) | 4 | Tail `moov` probed cleanly across 3.35 GB `mdat` via HTTP 206 Range! |
| **`7336481666707229992`** | 1080×1920 30fps H.264 1.56 Mbps (44.6 MB) | **1080×1920 60fps HEVC, 9.70 Mbps (268.1 MB)** | 1080×1920 30fps H.264, 1.56 Mbps (44.6 MB) | 5 | Preserves **both** same-resolution 1080p streams without dropping either! |

> **Douyin Anonymous Gate Verdict**: **PASS** — Both a real anonymous **4K UHD HEVC** stream (`7371419627584326947`) AND a real anonymous **2K QHD 60fps 10-bit HEVC** stream (`7691883287798762787`) were completely downloaded end-to-end and verified clean by `FFprobe` and `FFmpeg`, alongside a 3.20 GB 4K 10-bit HEVC tail-`moov` live probe (`7717210418007002408`). Note: `yt-dlp 2026.12.12` fails with HTTP 403 without cookies on all of these Douyin URLs.

---

## 3. Weibo Live End-to-End Quality & Regression Results (`AuthContext.ANONYMOUS` — Zero Regression!)

| Weibo Post / OID / Short URL | Selected Stream | FFprobe Resolution | FPS | Video Codec / Profile | FFprobe Video Bitrate | Audio Codec / Bitrate | File Size | Watermark | Clean Decode | Bit-Exact / Streamhash |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **`5359738250595157`** | `mp4_2160p60` | **3840×2160 (4K)** | **60.0** | H.264 High (`bt709`) | **10,494 kbps** *(origin upload ref: 41.9 Mbps)* | AAC 128 kbps / 44.1 kHz | 26.68 MiB (`27.98 MB`) | No Watermark | **Pass (0 err)** | **Exact Match** (`7f32f351...`) |
| **`1034:4967272104787984`** *(OID & `http://t.cn/A6WTpbEu`)* | `mp4_2160p` | **3840×2160 (4K)** | **30.0** | H.264 High (`bt709`) | **15,003 kbps** *(origin upload ref: 42.8 Mbps)* | AAC 128 kbps / 44.1 kHz | 154.04 MiB (`161.53 MB`) | No Watermark | **Pass (0 err)** | **Streamhash Verified** (`19bda85c...`) |
| **`5379295662049668`** | `mp4_1440p60` | **2560×1440 (2K)** | **60.0** | H.264 High (`bt709`) | **5,945 kbps** *(origin upload ref: 25.7 Mbps)* | AAC 128 kbps / 44.1 kHz | 141.21 MiB (`148.07 MB`) | No Watermark | **Pass (0 err)** | **Streamhash Verified** (`2b66c40a...`) |
| **`1034:4797699866951785`** *(TV OID)* | `mp4_1080p` | **1920×1080** | 30.0 | H.264 High (`bt709`) | **1,143 kbps** | AAC 128 kbps / 44.1 kHz | 11.57 MiB (`12.13 MB`) | Has Watermark *(declared)* | **Pass (0 err)** | **Exact Match** (`fd2a79a6...`) |
| **`4189191225395228`** *(m.weibo.cn)* | `mp4_hd` | **480×480** | 30.0 | H.264 High | **215 kbps** *(declared 0 → probed!)* | AAC 48 kbps / 44.1 kHz | 1.73 MiB (`1.81 MB`) | Unknown | **Pass (0 err)** | **Exact Match** (`17f407a0...`) |

**Additional Live Weibo Regression & Beta.4 Deep Research Verified**:
- **140-Post / 4-Endpoint Empirical Audit (`v0.1.0-beta.4`)**: Compared `weibo.com/ajax/statuses/show`, `m.weibo.cn/statuses/show`, `weibo.com/tv/api/component`, and `h5.video.weibo.com/api/component` across 140 live video posts from 9 high-production creators.
  - `m.weibo.cn/statuses/show` returned lower quality (`playback_list` empty, only legacy `stream_url`/`stream_url_hd`); `ajax/statuses/show`, `tv/api/component`, and `h5.video.weibo.com/api/component` all served identical `/o0/<id>.mp4` CDN objects.
  - All 140 anonymous posts exposed `avc1` (H.264 High) SDR streams (`0` anonymous HEVC/AV1/HDR10/HLG/10-bit streams observed; `h265_mp4_hd`/`h265_mp4_ld`/`hevc_mp4_720p` keys were empty `""`).
  - **`origin_total_bitrate` Proven Non-Downloadable Anonymously**: Even on `5309402815136304` (`origin_total_bitrate = 80.91 Mbps`), Weibo serves up to `mp4_2160p60` (`3840×2160` 60fps H.264 High, `10,223 kbps`, `7.09 MiB`, FFmpeg decode **0 errors**, CDN **bit-exact SHA-256** `3ed67b1fc4ad...`, streamhash `38e6a709...`). Modifying `template=origin` on the `ssig`-signed CDN URL still serves the exact same `/o0/<id>.mp4` object; no legal anonymous raw-upload URL exists.
  - **Same-Resolution Multi-Bitrate Preservation**: Confirmed on `5338655200907501` (`640×288` 24fps `mp4_hd` `203 kbps` vs `mp4_hd_mini` `175 kbps`, FFmpeg decode **0 errors**, CDN **bit-exact SHA-256** `6e77c3ab9ce2...`).
- **`5379056023372977`**: Extracted & probed **3840×2160 50fps**, H.264, `7,313 kbps` video bitrate, `/large/` cover upgraded.
- **`5120561132606436` (`mix_media_info`)**: All **9 videos** extracted cleanly with probed metadata and `/large/` covers.
- **`http://t.cn/A6WTpbEu`**: Short link redirect → `passport.weibo.com/visitor/visitor?...&url=` unwrap → **3840×2160 30fps 15.0 Mbps** extracted cleanly!

---

## 4. YuaDL `Mp4HeaderParser` Accuracy vs `FFprobe` Reference (`v0.1.0-beta.2`)

| File | Metric | YuaDL `Mp4HeaderParser` | `FFprobe` Reference | Delta |
| :--- | :--- | :---: | :---: | :---: |
| `douyin_4k_hevc_7371419627584326947.mp4` | Video Bitrate / Resolution / Codec | `6,588,283 bps` / `2160x3840` / `HEVC 8-bit` | `6,587,957 bps` / `2160x3840` / `hevc Main` | **0.005%** |
| `douyin_2k60_10bit_hevc_7691883287798762787.mp4` | Video Bitrate / FPS / Bit Depth | `32,643,125 bps` / `60.0` / **`10-bit`** | `32,643,125 bps` / `60/1` / **`Main 10 (yuv420p10le)`** | **0.000% (Exact)** |
| `douyin_1080p_hevc_6961737553342991651.mp4` | Video Bitrate | `6,888,458 bps` | `6,888,341 bps` | **0.002%** |
| `weibo_4k60_5359738250595157.mp4` | Video / Audio Bitrate | `10,494,410` / `128,012 bps` | `10,494,410` / `128,008 bps` | **0.000% / 0.003%** |
| `weibo_4k30_15mbps_4967273022359838.mp4` | Video / Audio Bitrate | `15,002,652` / `128,003 bps` | `15,002,535` / `128,002 bps` | **0.0008% / 0.0008%** |
| `weibo_2k60_5379295662049668.mp4` | Video / Audio Bitrate | `5,944,823` / `128,016 bps` | `5,944,812` / `128,016 bps` | **0.0002% / 0.000%** |

---

## 5. Beta.5 Live Photo-Note, Weibo Multi-Photo & Mixed Post Verification (`AuthContext.ANONYMOUS`)

### 5.1 Douyin Photo-Note (`https://v.douyin.com/VydVa8AHacg/` → `7725127792552019593`, 58 Photos + M4A BGM)
- **Root-Cause & Discovery**: User-provided share link resolved cleanly to `iesdouyin.com/share/note/7725127792552019593/` (`aweme_type = 2`, `58` photos in `images[]`, background audio URL stored in `video.play_addr.uri`, no platform-rendered video).
- **Original Resolution Upgrade (`img_bitrate` `~q80`)**: Photos #1–#5 appear in `img_bitrate` with official watermark-free unresized `~q80.jpeg`/`~q80.webp` URLs delivering **`3238×2160` / `3240×2160`** (2.25× more pixels than `images[].url_list` `2158×1440`!). Photos #6–#58 use watermark-free `images[].url_list` (`~tplv-dy-lqen-new`), while watermarked `download_url_list` (`~tplv-dy-lqen-new-water`) is strictly avoided.

| Slot / Asset | Source Tier | Declared Dims | FFprobe Actual Dims | Format | Size | FFmpeg Decode | SHA-256 (prefix) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **Photo #01** | `img_bitrate` `~q80` (Original) | `2158×1440` | **`3238×2160`** | JPEG | `539,928 B` | **Pass (0 err)** | `afcefff6403c6c44` |
| **Photo #02** | `img_bitrate` `~q80` (Original) | `2158×1440` | **`3238×2160`** | JPEG | `620,594 B` | **Pass (0 err)** | `d85cefd53cafb25e` |
| **Photo #05** | `img_bitrate` `~q80` (Original) | `2160×1440` | **`3240×2160`** | JPEG | `730,468 B` | **Pass (0 err)** | `4b186475d77b09f2` |
| **Photo #06** | `images[].url_list` (No WM) | `2160×1440` | `2160×1440` | JPEG | `364,538 B` | **Pass (0 err)** | `7d855e29c59cd605` |
| **Photo #26** | `images[].url_list` (No WM) | `2564×1440` | `2564×1440` | JPEG | `534,293 B` | **Pass (0 err)** | `1c09624d4d89318d` |
| **Photo #42** | `images[].url_list` (No WM) | `2028×1288` | `2028×1288` | JPEG | `397,870 B` | **Pass (0 err)** | `eab86729b2e740fb` |
| **Photo #44** | `images[].url_list` (No WM) | `1598×1002` | `1598×1002` | JPEG | `290,012 B` | **Pass (0 err)** | `c5b88f7162de2a59` |
| **Background Audio** | `video.play_addr.uri` (`audio/mp4`) | `57s` | `57.00s` · `44.1 kHz` · `2ch` · `128 kbps` | AAC (M4A) | `923,517 B` | **Pass (0 err)** | `8cec577b0c93351e` |

- **Beta.7 Full 58-Photo + 57.0s M4A Host FFmpeg Auxiliary Verification (`7725127792552019593`, `PRESERVE_ORIGINAL_PIXELS`, `MATCH_MUSIC_DURATION` @ 30fps)**:
  - **Root-Cause Verification**: Real 58-photo dataset has `Wmax = 3240`, `Hmax = 2160` (`p01`–`p04`: `3238×2160`, `p05`: `3240×2160`, `p26`: `2564×1440`, `p44`: `1598×1002`, `p58`: `2292×1440`) and `bgm.m4a = 57,000 ms` (`923,517 B`, AAC 44.1 kHz 2ch).
  - **AUTO 1:1 (`3240×2160`, `1,710` frames, 30fps, `MATCH_MUSIC_DURATION`, lossless AAC stream-copy)**:
    - Output: `39,599,463 B`, exact canvas `3240×2160` (fixing Beta.6's `3240×2058` shrink!), container & audio duration `57,000 ms`, unified filename duration **`57s`**, **0 FFmpeg decode errors**.
    - **All 58/58 photos verified in exact original order (`#1..#58`)** against source files (`max RGB MAE = 0.36/255`).
    - Active 1:1 pixel bounding boxes verified with pure black borders: `p01` (`1,0..3239,2160` = `3238×2160`), `p05` (`0,0..3240,2160` = `3240×2160`), `p26` (`338,360..2902,1800` = `2564×1440`), `p44` (`821,579..2419,1581` = `1598×1002`), `p58` (`474,360..2766,1800` = `2292×1440`).
  - **9:16 1:1 Extended Black Canvas (`3240×5760`, `1,710` frames, 30fps, `MATCH_MUSIC_DURATION`, lossless AAC stream-copy)**:
    - Output: `119,722,561 B`, exact canvas **`3240×5760`** (fixing Beta.6's `1822×3240` shrink!), container & audio duration `57,000 ms`, unified filename duration **`57s`**, **0 FFmpeg decode errors**.
    - Active 1:1 pixel bounding boxes verified with extended top/bottom black borders (proving `3240×2160` is NEVER shrunk to `1822×1215`!): `p01` (`1,1800..3239,3960` = `3238×2160`), `p05` (`0,1800..3240,3960` = `3240×2160`), `p26` (`338,2160..2902,3600` = `2564×1440`), `p44` (`821,2379..2419,3381` = `1598×1002`), `p58` (`474,2160..2766,3600` = `2292×1440`).
  - **Synthetic Odd-Size Checkerboard Lossy 1:1 Geometry Verification (`639×479 → 9:16 = 648×1152`)**:
    - Encoded odd-dimension checkerboard padded 1:1 at `(4,336..643,815)` on `648×1152` black canvas, decoded back to RGB24: verified pure-black margins on all 4 sides and intact alternating checkerboard cell contrast (`c00=(33,41,50)`, `c10=(245,242,59)`, `c01=(235,35,46)`).
  - **Honesty Disclaimer**: Host FFmpeg/FFprobe verification is strictly auxiliary (validating planner math, 1:1 active regions, 58/58 ordering, and A/V duration parity) and **does NOT substitute** for real Android `MediaCodec` hardware encoding on Samsung Galaxy S25 Ultra / Tab S9, where super-4K (`3240×5760`) hardware acceptance remains **Pending Real Device**.

### 5.2 Weibo Multi-Photo (`Ryk8t5vwg`) & Mixed Photo+Video (`RxVVSwSvG`) Verification
- **Empirical Finding**: Weibo's JSON `"original"` field is capped at `/orj1080/` (`1080px`), `"mw2000"` at `2000px`, while **`"largest"` (`/large/`) serves the true full-resolution original upload** (even when its JSON width/height hint is capped at `2048px`) and preserves animated `.gif` verbatim (`RyiCHklim`).

| Weibo Post | Type / Asset | Declared JSON Dims | FFprobe Actual Dims | Format / Codec | Size | FFmpeg Decode | SHA-256 (prefix) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **`Ryk8t5vwg`** (10 photos) | Photo #01 (`largest`) | `2048×2730` | **`4805×6407` (30.8 MP)** | JPEG | `7,657,796 B` | **Pass (0 err)** | `b20e4f0193c2a4bd` |
| **`Ryk8t5vwg`** (10 photos) | Photo #02 (`largest`) | `2048×1536` | **`6989×5242` (36.6 MP)** | JPEG | `9,129,825 B` | **Pass (0 err)** | `3a5786f30557144b` |
| **`Ryk8t5vwg`** (10 photos) | Photo #03 (`largest`) | `2048×2730` | **`4193×5591` (23.4 MP)** | JPEG | `7,776,496 B` | **Pass (0 err)** | `d07244f91f9ba34f` |
| **`RxVVSwSvG`** (Mixed) | Video (`mix[0]`) | `1440×2560` | `1440×2560` | H.264 MP4 | `3,321,537 B` | **Pass (0 err)** | `369c02c99778b1be` |
| **`RxVVSwSvG`** (Mixed) | Photo (`mix[1]`, `largest`) | `1909×16378` | **`1909×16378`** | JPEG | `5,731,240 B` | **Pass (0 err)** | `9fe17d8e077ec556` |

---

## 6. Beta.8 P0-A Live / Motion Photo Master & P1 Weibo GIF Verification (`AuthContext.ANONYMOUS`)

### 6.1 Douyin Live Photo Slides (`https://www.iesdouyin.com/share/slides/7725308479224946662/`, `@en王翊恩工作室`)
- **Discovery Breakdown**: Anonymous official `slidesinfo?aid=6383` returned **100 items** (`66` Live Photos + `34` static originals) + BGM in **`1,508 ms`** (`15` HTTP requests, `0` failures).
- **Master (`ratio=default`) vs Direct (`play_addr`) Comparison on Slot #1 (Host FFprobe/FFmpeg Verified)**:
  - **Master (`ratio=default`)**: **`2160×3840` (4K)**, **`50.0 fps`**, **HEVC (`hevc`)**, `110` frames, `2.205s`, audio track present (`audio=True`), `7,774,068 B`, `frameDiffMAE(0.2s→1.5s) = 20.16` (confirmed real multi-frame motion), `fileSha = 6adf8d1875348a1b`, FFmpeg rawvideo `streamhash = 3cb0f01b572bd9bdb40a7cab58655ef4b9a7400353d55273817d0be5ab6559e7`, **0 decode errors**.
  - **Direct `play_addr` (720p)**: `720×1280`, `30.0 fps`, H.264, `67` frames, `2.233s`, audio present, `frameDiffMAE(0.2s→1.5s) = 20.01`, `fileSha = e4b53904578261b6`, `streamhash = e1e5ed21adeedb0a26a2e6c41874740977f584be0830c5dca296e02f9c0b45c9`, **0 decode errors**.
- **4-Slot Paired Download + Lossless Android Motion Photo 1.0 Packaging Verification (`20,624 ms` total, `0` failures)**:

| Slot | Still Resolution & Format | Motion Resolution / FPS / Codec / Duration | Motion Size & SHA-256 (prefix) | Motion Photo 1.0 Packed Size | Embedded MP4 SHA-256 Parity |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **Slot #01** | `2160×3840` JPEG (`320,824 B`) | **`2160×3840` · `50.0 fps` · HEVC · `2,205 ms`** | `7,774,068 B` (`6adf8d1875348a1b`) | `8,096,064 B` | **`mp4ShaExact = true`** |
| **Slot #02** | `2160×3840` JPEG (`399,260 B`) | **`2160×3840` · `50.0 fps` · HEVC · `5,038 ms`** | `18,006,598 B` (`d8af1daf3cda3894`) | `18,407,032 B` | **`mp4ShaExact = true`** |
| **Slot #30** | `2160×2880` JPEG (`569,752 B`) | `654×872` · `30.23 fps` · HEVC · `2,184 ms` | `1,020,925 B` (`447f503569826dda`) | `1,591,849 B` | **`mp4ShaExact = true`** |
| **Slot #100** | `1554×2072` JPEG (`271,807 B`) | `522×696` · `50.0 fps` · HEVC · `2,700 ms` | `1,700,953 B` (`2d386ef67133c716`) | `1,973,932 B` | **`mp4ShaExact = true`** |

- **Motion Slideshow Host FFmpeg Auxiliary Check (Slot #1 Live + Static Slot)**: Output duration `4.000s`; Live segment `frameDiffMAE(0.2s→1.5s) = 20.09` (genuine frame motion preserved), Static segment `frameDiffMAE(2.3s→3.5s) = 0.00`.

### 6.2 P1 Weibo Animated GIF Verification (`RyiCHklim` → `5381747434848422`)
- Live extracted `9` photos including `1` animated GIF (`https://wx4.sinaimg.cn/large/...gif`, probed `540×960`, **`6,370,328 B`**, original `.gif` preserved verbatim without JPEG/PNG flattening).
- Weibo LivePhoto (`video_hd` > `video` > `video_src` priority + failover backups) verified via MockWebServer unit tests; live Weibo LivePhoto post remains **Pending Real User Sample**.

---

## 7. Beta.8 P0-B Unified Photo Display Size vs Strict 1:1 Benchmark *(Independent of `7725308479224946662`)*

- **Independent Synthetic 3:2 Multi-Resolution Set** (`3240×2160`, `2160×1440`, `1620×1080` on `9:16` `3240×5760` canvas, `138` frames, `4.600s`, Host FFmpeg/FFprobe Auxiliary):

| Slide | Source Size (3:2) | `PRESERVE_QUALITY_UNIFIED_DISPLAY` Decoded BBox & Bounds | `PRESERVE_ORIGINAL_PIXELS` (Strict 1:1) Decoded BBox & Bounds |
| :---: | :---: | :---: | :---: |
| **#1** | `3240×2160` | **`3240×2160`** `(0,1800)..(3239,3959)` *(1.00×, 0 downscale)* | `3240×2160` `(0,1800)..(3239,3959)` *(1.00×)* |
| **#2** | `2160×1440` | **`3240×2160`** `(0,1800)..(3239,3959)` *(1.50× bicubic upscale)* | `2160×1440` `(540,2160)..(2699,3599)` *(1.00×)* |
| **#3** | `1620×1080` | **`3240×2160`** `(0,1800)..(3239,3959)` *(2.00× bicubic upscale)* | `1622×1080` `(810,2340)..(2431,3419)` *(1.00×, ±2px chroma edge)* |

- **Key Guarantee**: Unified Display mode produces **100% identical display bounds** across all same-aspect photos without downscaling the largest photo or cropping any photo, while strict 1:1 remains untouched and selectable.

---

## 8. Beta.8 P0-C Download Speed, Cache Reuse & Segmented Transfer Benchmark (Real Network, 3-Run Median)

All measurements ran end-to-end through YuaDL's real Kotlin `DownloadEngine` / `VerifiedAssetCache` / `YuaHttpClientFactory` against live Douyin CDNs (`DownloadPerformanceBenchmarkTest`, 3 runs each, 100% SHA-256 bit-exact parity).

| Scenario | Payload | Beta.7 Baseline Median (Range) | **Beta.8 Median (Range)** | Beta.8 Throughput | Requests / Fails | Speedup vs Baseline | SHA-256 Parity |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **58-Photo + BGM Cold Fetch** *(vs Beta.7 Slideshow Sequential `conc=1`)* | `28,076,203 B` (`59` files) | `86,380 ms` (`12,660–145,408 ms`, `0.31 MiB/s`) | **`4,521 ms`** (`4,488–5,237 ms`, `conc=4`) | **`5.92 MiB/s`** | `59 reqs` / `0 fail` *(0ms DNS/conn/TLS on runs 2–3)* | **19.1× faster** | **100% Exact (58/58 + BGM)** |
| **58-Photo Cold Fetch** *(vs Beta.7 Batch `conc=3`)* | `27.15–28.08 MB` | `10,578 ms` (`6,694–11,002 ms`, `2.45 MiB/s`) | **`4,521 ms`** (`4,488–5,237 ms`, incl. BGM) | **`5.92 MiB/s`** | `59 reqs` / `0 fail` | **2.34× faster** | **100% Exact** |
| **58-Photo + BGM Warm Shared Cache** *(Download → Slideshow / Retry)* | `28,076,203 B` (`59` files) | *(No shared cache; re-downloaded)* | **`185 ms`** (`182–188 ms`) | Local SHA-256 verified | **`0` network reqs** (`59/59` cache hits) | **467× faster** *(vs Beta.7 slideshow)* | **100% Exact** |
| **Single-File 16.5 MiB Douyin HEVC (`6961737553342991651`)** | `17,318,448 B` | Beta.7 1-stream: `4,068 ms` (`3,993–4,376 ms`, `4.06 MiB/s`)<br>Beta.8 same-window 1-stream: `4,857 ms` (`4,803–5,148 ms`, `3.40 MiB/s`) | **Safe 3-Segment (`206` + `If-Range` + `ETag`): `2,534 ms`** (`2,339–2,642 ms`) | **`6.52 MiB/s`** | `4 reqs` (`206:4`) / `0 fail` | **1.92× faster** *(same-window 1-stream)*<br>**1.61× faster** *(vs Beta.7)* | **Exact** (`3d3de669d118442a...`) |
| **Extract 58-Photo Note (`7725127792552019593`)** *(Honest variance disclosure)* | Metadata + probes | `34,894 ms` (`2,524–66,034 ms`, `10–11 reqs`) | `82,839 ms` (`3,915–87,175 ms`, `11–13 reqs`, warmed run 3 = `3,915 ms`) | N/A | `0–4 fail` *(cold dual-stack IP timeouts)* | Cold DNS variance; warmed `3.92s` | N/A |

---

## 9. Beta.9 P0-A Smart Auto Canvas & Unified Static/GIF/Live Photo Benchmark (`v0.1.0-beta.9`)

### 9.1 Live 100-Item Mixed Live Photo Album (`7725308479224946662`, Real Parsed Dimensions)
*(Honest note: `7725308479224946662` is a live mixed Douyin Live Photo album used for reproducible verification; it is NOT asserted to be identical to unattached user screenshots `54380.png`/`54378.png`.)*

| Strategy (`AUTO_MATCH_PHOTOS` + `PRESERVE_QUALITY_UNIFIED_DISPLAY`) | Planned Canvas | Dominant Ratio | Natural Full-Bleed Slots | Avg Visible Area Ratio | Original Resolution Retained | Notes |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| **Beta.8 Legacy (`LEGACY_MIN_ENCLOSING`)** | `3240×3840` (`0.84375`) | Unnatural enclosing | **`0 / 100`** | `84.2%` | `100.0%` | Forces left/right black bars on EVERY portrait photo & Live Photo |
| **Beta.9 Smart Auto (`SMART_DOMINANT_RATIO`, Default)** | **`3240×4320`** (`k=1080`) | **`3:4`** *(clusters: `3:4:72, 2:3:11, 9:16:6, 4:3:6`)* | **`72 / 100`** | **`93.5%`** | **`100.0%`** *(0 downscale, 0 crop)* | 72% of album renders edge-to-edge full-bleed; minority items keep necessary bars |

### 9.2 Host FFmpeg/FFprobe Auxiliary Synthetic Unified Static + GIF + Live Photo MP4 Verification *(Auxiliary — NOT Android MediaCodec/GLES)*
- Synthetic checkerboard + bright 16px border markers (`540×960` static PNG, 6-frame animated GIF, 15-frame Live Photo MP4, plus `1080×720` `3:2` landscape):
  - **Beta.9 Smart Auto `9:16` (`540×960`, `4.000s`)**: `bbox_static = (0,0,540,960)`, `bbox_gif = (0,0,540,960)`, `bbox_live = (0,0,540,960)` (identical full-bleed bounds across all 3 source types!), `bbox_land = (0,300,540,660)` (exact centered `3:2` with necessary top/bottom bars, 0 crop).
  - **Beta.8 Legacy `0.84375` (`810×960` proxy of `3240×3840`)**: `bbox_legacy = (134,0,674,960)` (reproduces ~540px left/right black bars at `3240×3840`).
  - **Multi-Frame Motion Delta**: `gif = 8.86`, `live_mp4 = 7.31` (genuine multi-frame motion preserved).

---

## 10. Beta.9 P1 Cold & Warm Extraction Latency Benchmark (`7725127792552019593`, 3-Run Median)

Measured end-to-end using production `YuaHttpClientFactory.createDefaultClient()` (`InterleavedDualStackDns` RFC 8305 IPv6-first interleaving + 120s per-IP cooldown + single-fetch `MediaInspector.probeRemoteAudio`), resetting `HostHealthTracker` and evicting `ConnectionPool` before every cold run:

| Scenario (`7725127792552019593`, 58 photos + BGM) | Beta.8 Median (Range) | **Beta.9 Median (Range)** | Improvement | Honesty Note |
| :--- | :---: | :---: | :---: | :--- |
| **Cold Extraction** *(fresh pool & tracker)* | `82,839 ms` (`3,915–87,175 ms`) | **`3,359 ms`** (`3,144–4,148 ms`) | **24.7× faster** | IPv6 preserved & interleaved; live CDN edge reachability still varies by network window |
| **Warm Extraction** *(active pool & tracker)* | `3,915 ms` | **`2,425 ms`** (`2,006–2,658 ms`) | **1.61× faster** | Eliminates duplicate `probeRemoteAudio` fetch & promotes healthy edge IP |

---

## 11. Pending Benchmarks (Not Yet Verified on Real Hardware)

1. **On-Device Android `MediaCodec` + GLES OES Smart Auto Slideshow & Super-4K Verification (`v0.1.0-beta.9` Acceptance)**: Real hardware HEVC/H.264 capability query, real `configure/start` pre-flight, Smart Auto `3240×4320`/`3240×5760` output, GPU 16-tap Catmull-Rom bicubic (static & OES), and Live Photo `SurfaceTexture` OES orientation/crop decoding on **Samsung Galaxy S25 Ultra / Galaxy Tab S9** remain **Pending Real Device** (host has no connected ADB device and `/dev/kvm` lacks user ACL).
2. **Real-Device Screen-Off / Lock-Screen / Doze / Samsung One UI Stability (`v0.1.0-beta.9` P0-B Acceptance)**: Physical unplugged 30s / 2m / 5m+ screen-off transfers, Doze, Wi-Fi↔5G handovers, Airplane toggle auto-recovery, and Samsung One UI battery/Deep Sleep behavior remain **Pending Real Device**.
3. **Samsung Gallery Experimental Single-File Android Motion Photo 1.0 Verification**: Byte-exact XMP `Container:Directory` + EXIF + embedded MP4 SHA-256 verification passed offline and on live slots `#1/#2/#30/#100`, while real Samsung Gallery native Motion Photo icon/playback acceptance remains **Pending Real Device**.
4. **Real Weibo LivePhoto Sample**: MockWebServer verified (`video_hd` > `video` > `video_src`); live verification awaits a user-provided public Weibo LivePhoto URL.
5. **HiViTool Same-Video Comparison (`@en王翊恩` 845 MB `超高清HD.mp4`)**: Pending user-supplied share URL and HiViTool output file.
6. **Authenticated Douyin & Weibo Account-Gated Streams**: Live testing with user-owned signed-in sessions is pending real-device acceptance.
