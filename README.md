# YuaDL

**YuaDL** 是一款專為 Android 12+ 打造的輕量原生高畫質影片下載器（Package ID: `com.hmy0901.yuadl`），以 **Kotlin + Jetpack Compose + Material 3 + OkHttp + Room** 開發，無 WebView 套殼介面、無第三方線上解析伺服器。

第一階段專注於 **中國版抖音（Douyin，非 TikTok）** 與 **微博（Weibo）**，追求直接取得平台合法提供的最高畫質原始串流，零轉碼、零升頻、零假數據。

---

## 核心特色

- **高畫質解析引擎（真實平台驗證）**
  - **抖音（Douyin）**：支援完整連結、分享短網址（`v.douyin.com`）、分享文字與批次輸入；支援使用者以本地 Keystore 加密登入帳號後讀取完整 `bit_rate[]` 檔位（含 HEVC/60fps/HDR/2K/4K），公開分享路徑則透過 HTTP Range 實測 MP4 `moov` 標頭，主動偵測並避開抖音 `ratio=1080p` 靜默降級為 `576p` 的陷阱。
  - **微博（Weibo）**：支援 `weibo.com`、`m.weibo.cn`、`weibo.com/tv/show/`、`video.weibo.com`、`t.cn` 短網址與多影片混排動態（`mix_media_info`）；實測可直接取得最高 **4K 60fps / 4K 30fps / 2K 60fps** 無浮水印原始 MP4，過濾縮圖與字幕軌，修正位元率單位（bps）。
  - **透明元數據**：清楚區分 **實測值（Probed）** 與 **宣告值（Declared）**，顯示解析度、影片與音訊碼率、FPS、編碼（H.264/HEVC/AV1）、HDR/SDR、容器、檔案大小、時長與可靠判定的浮水印狀態；未知資料誠實標示為「未知」。
  - **綜合品質選流（`MediaFormatSelector`）**：綜合無浮水印、解析度、FPS、編碼效率（AV1 / HEVC / VP9 / H.264 加權，不單以原始碼率比較）、HDR 與音質排序，並允許手動挑選。
- **高可靠串流下載與原生無損封裝**
  - 64 位元偏移串流寫入，支援大於 4GB 檔案且不將整部影片載入記憶體。
  - 支援暫停、HTTP 206 斷點續傳（含省略 `Accept-Ranges` 之 CDN）、多工並行（1–6）、失敗重試、備援 CDN 切換、Wi-Fi 限制、空間不足防護、App 重啟恢復，以及 Android 12–17 合規的前景服務（`dataSync` + `onTimeout` 移交 WorkManager）。
  - 獨立音視訊以 Android 原生 `MediaExtractor` + `MediaMuxer` 執行 stream copy 無損封裝，失敗時保留暫存檔供恢復；下載完成後自動驗證容器完整性並匯出至 **MediaStore 相簿（`Movies/YuaDL`）** 或 **SAF 自訂資料夾**。
- **隱私與安全**
  - 可選登入自己的抖音／微博帳號，Cookie 與選填私有倉庫唯讀 GitHub Token 均以 **Android Keystore AES-256-GCM** 加密儲存於本機，支援一鍵登出與清除，絕不上傳或寫入日誌。
- **現代原生介面與自適應排版**
  - 完整支援 **Edge-to-Edge** 與手機（`NavigationBar`）／平板（`NavigationRail` + 雙欄）自適應排版（針對 Galaxy S25 Ultra、Tab S9、Android 17 大螢幕規範設計）。
  - 預設 **繁體中文**，內建 **簡體中文** 與 **English** 切換，支援系統深淺色模式與 Material You 動態色彩。
- **App 內安全自動更新（GitHub Releases）**
  - 支援 Stable / Beta 雙通道、嚴格 SemVer + 單調遞增 `versionCode` 比較（Beta 切回 Stable 不降級）、強制驗證 **SHA-256、Package ID 與 APK 簽章一致性**，並透過 Android `PackageInstaller` 由系統確認安裝。

---

## 專案文件

- [ARCHITECTURE.md](ARCHITECTURE.md) — 模組化架構與資料流設計
- [BUILD_GUIDE.md](BUILD_GUIDE.md) — Debian / Linux 建置、測試與簽章指南
- [QUALITY_BENCHMARK.md](QUALITY_BENCHMARK.md) — FFprobe 實測品質基準與逐位元比對結果
- [TEST_REPORT.md](TEST_REPORT.md) — 單元測試、Mock、實測與實機待驗證項目報告
- [HIVITOOL_RESEARCH.md](HIVITOOL_RESEARCH.md) — HiViTool 合規研究與開源引擎實測紀錄
- [LEGAL_COMPLIANCE.md](LEGAL_COMPLIANCE.md) — 授權相容性、隱私安全與合規聲明
- [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) — 第三方相依套件授權清單
- [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) — 階段實作進度與後續規劃
- [CHANGELOG.md](CHANGELOG.md) — 版本變更紀錄

---

## 授權條款

本專案採用 **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** 授權，詳見 [LICENSE](LICENSE)。請僅下載您具有合法存取與使用權限的媒體內容，並遵守相關著作權法規與平台服務條款。
