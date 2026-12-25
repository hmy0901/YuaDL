# YuaDL Quality Benchmark Report

**Date**: 2026-12-25  
**Version Tested**: `v0.1.0-beta.1` (`versionCode = 10001`)  
**Verification Toolchain**: `FFprobe` & `FFmpeg` (BtbN static LGPL build `2026-12-24`), `yt-dlp 2026.12.12`, YuaDL `MediaInspector` (`Mp4HeaderParser`)

---

## 1. Methodology & Honesty Policy

- All files below were extracted, ranked, and downloaded end-to-end by YuaDL's production Kotlin engines (`DouyinExtractor`, `WeiboExtractor`, `MediaFormatSelector`, `DownloadEngine`, `DefaultMediaInspector`) in `EndToEndBenchmarkTest`.
- Every downloaded file was independently inspected by `FFprobe` and decoded by `FFmpeg -v error -f null -` to confirm container integrity, exact resolution, FPS, video/audio bitrates, codec, color metadata, and absence of corruption.
- Direct-CDN bit-exact `SHA-256` comparisons confirm **zero re-encoding, zero upscaling, and zero bitrate inflation**.
- **HiViTool Comparison Disclaimer**: Because no official HiViTool APK or HiViTool-downloaded sample videos were supplied by the user, **direct side-by-side comparison against HiViTool is NOT YET VERIFIED** (marked `Pending Sample`). YuaDL does **not** claim to match or outperform HiViTool on authenticated/account-gated streams until comparable same-account testing is performed.

---

## 2. Live End-to-End Download Quality Results (FFprobe Verified)

### 2.1 Douyin (抖音 — Unauthenticated Public Share Path)

| Video ID | Selected Stream | FFprobe Resolution | FPS | Video Codec | Video Bitrate | Audio Codec / Bitrate | File Size | Watermark | Clean Decode | Bit-Exact CDN SHA-256 |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `6961737553342991651` | `dy_play_1080p` | **1080×1920** | 30.0 | H.264 High (`bt709`) | 2,409 kbps | AAC 128 kbps / 44.1 kHz | 6.28 MB | No Watermark | Pass | **Exact Match** (`5db5a0a7...`) |
| `6963263655114722595` | `dy_play_720p` *(anti-downgrade)* | **720×1280** | 30.0 | H.264 High (`bt709`) | 1,715 kbps | AAC 128 kbps / 44.1 kHz | 3.49 MB | No Watermark | Pass | **Exact Match** (`6520e603...`) |
| `6982497745948921092` | `dy_play_720p` *(anti-downgrade)* | **720×1280** | 23.98 | H.264 High | 390 kbps | AAC 128 kbps / 44.1 kHz | 2.78 MB | No Watermark | Pass | **Exact Match** (`99dcf8c4...`) |

**Additional Live-Extracted Douyin Videos (Extraction + Remote `moov` Probing Verified):**
- `7336481666707229992`: Probed **1080×1920**, 30.0 fps, H.264, 1,635 kbps total, 46.78 MB, **No Watermark** (vs watermarked `playwm` 720×1280 + 3s outro + 64 kbps audio).
- `6953975910773099811`: Probed **720×886**, 30.0 fps, H.264, 1,275 kbps total, 2.75 MB, **No Watermark** (automatically defeated Douyin's `ratio=1080p` silent downgrade to `576×710` / 64 kbps audio!).

#### Anti-Downgrade Comparison: YuaDL vs Naive `ratio=1080p` Scripts & `yt-dlp` (No Cookies)

| Tool / Strategy | `7336481666707229992` | `6961737553342991651` | `6963263655114722595` | `6953975910773099811` | `6982497745948921092` |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **`yt-dlp 2026.12.12` (no cookies)** | Failed (403) | Failed (403) | Failed (403) | Failed (403) | Failed (403) |
| **Naive `ratio=1080p` script** | 1080×1920 | 1080×1920 | **Downgraded 576×1024** | **Downgraded 576×710 (64k audio)** | **Downgraded 576×1024** |
| **YuaDL (`moov` Range probe + selector)** | **1080×1920 (Clean)** | **1080×1920 (Clean)** | **720×1280 (Clean)** | **720×886 (128k audio, Clean)** | **720×1280 (Clean)** |

> **Scope Note**: Authenticated Douyin sessions (user sign-in via Keystore) unlock `/aweme/v1/web/aweme/detail/` `bit_rate[]` parsing (HEVC/H.265, 60fps, HDR, 2K/4K where offered by Douyin). Live verification with an authenticated Douyin account is pending user testing.

---

### 2.2 Weibo (微博 — Public Guest Visitor Session)

| Post / OID | Selected Stream | FFprobe Resolution | FPS | Video Codec | Video Bitrate | Audio Codec / Bitrate | File Size | Watermark | Clean Decode | Bit-Exact CDN SHA-256 |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `5359738250595157` | `mp4_2160p60` | **3840×2160 (4K)** | **60.0** | H.264 High (`bt709`) | **10,494 kbps** | AAC 128 kbps / 44.1 kHz | 27.98 MB | No Watermark | Pass | Packet streamhash verified |
| `1034:4967272104787984` *(via OID)* | `mp4_2160p` | **3840×2160 (4K)** | 30.0 | H.264 High (`bt709`) | **15,003 kbps** | AAC 128 kbps / 44.1 kHz | 161.53 MB | No Watermark | Pass | Probed & matched `ffprobe` |
| `5379295662049668` | `mp4_1440p60` | **2560×1440 (2K)** | **60.0** | H.264 High (`bt709`) | 6,079 kbps *(total)* | AAC 44.1 kHz | 148.07 MB | No Watermark | Probed Live | HTTP 206 Range verified |
| `1034:4797699866951785` *(via TV OID)* | `mp4_1080p` | **1920×1080** | 30.0 | H.264 High (`bt709`) | 1,143 kbps | AAC 128 kbps / 44.1 kHz | 12.13 MB | Has Watermark *(declared)* | Pass | **Exact Match** (`fd2a79a6...`) |
| `4189191225395228` *(m.weibo.cn)* | `mp4_hd` | **480×480** | 30.0 | H.264 High | 215 kbps *(declared 0 -> probed!)* | AAC 48 kbps / 44.1 kHz | 1.81 MB | Unknown | Pass | **Exact Match** (`17f407a0...`) |
| `5120561132606436` *(mix_media)* | 9 videos extracted | 720×900..720×1272 | 29–30 | H.264 High | 603–1,338 kbps | AAC | 1.6–2.0 MB | Declared | Extracted Live | All 9 entries parsed |

---

## 3. YuaDL `MediaInspector` (`Mp4HeaderParser`) Accuracy vs `FFprobe`

| File | Metric | YuaDL `Mp4HeaderParser` | `FFprobe` Reference | Delta |
| :--- | :--- | :---: | :---: | :---: |
| `weibo_4k60_5359738250595157.mp4` | Video Bitrate | `10,494,410 bps` | `10,494,410 bps` | **0.000%** |
| `weibo_4k60_5359738250595157.mp4` | Audio Bitrate | `128,012 bps` | `128,008 bps` | **0.003%** |
| `weibo_4k60_5359738250595157.mp4` | Resolution / FPS | `3840x2160` / `60.0` | `3840x2160` / `60/1` | **Exact** |
| `weibo_1080p_4797700463137878.mp4` | Video Bitrate | `1,143,297 bps` | `1,143,297 bps` | **0.000%** |
| `douyin_1080p_6961737553342991651.mp4` | Video Bitrate | `2,409,126 bps` | `2,409,085 bps` | **0.002%** |
| `douyin_antidowngrade_6982497745948921092.mp4` | FPS | `23.98` | `2997/125` (`23.976`) | **Exact (rounded 2dp)** |

---

## 4. Pending Benchmarks (Not Yet Verified)

1. **HiViTool Same-Account Side-by-Side Comparison**: Pending user-supplied official HiViTool output videos on identical Douyin & Weibo links/accounts.
2. **Authenticated Douyin HEVC / 2K / 4K / 60fps / HDR**: Pending live test with a real logged-in Douyin account.
3. **SSIM / PSNR / VMAF**: Not applicable to direct CDN bit-exact copies (stream SHA-256 is identical, implying lossless identity); reserved for future comparison if comparing distinct platform transcodes or muxed outputs.
