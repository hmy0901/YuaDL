# YuaDL

**YuaDL** 是一款專為 Android 12+ 打造的輕量原生高畫質影片下載器（Package ID: `com.hmy0901.yuadl`），以 **Kotlin + Jetpack Compose + Material 3 + OkHttp + Room** 開發，無 WebView 套殼介面、無第三方線上解析伺服器。

現階段專注於 **中國版抖音（Douyin，非 TikTok）** 與 **微博（Weibo）**，**預設免登入**即可直接偵測並下載平台合法提供的最高畫質原始串流，零轉碼、零升頻、零假數據。

---

## 核心特色（`v0.1.0-beta.4`）

- **高畫質免登入解析引擎（真實平台 FFprobe 驗證）**
  - **抖音（Douyin）**：支援完整連結、短網址（`v.douyin.com`）、`modal_id`、純影片 ID、分享文字與多行批次；自動在 `www.iesdouyin.com` 與 `m.douyin.com` 之間備援，並行探測 `default` / `1080p` / `720p` / `540p` / `4k` 等所有去浮水印公開檔位。透過 **`ratio=default` 原流來源（`/tos-cn-v-` Master）** 與尾端 `moov` HTTP Range 實測，免登入即可解鎖 **4K UHD / 2K 60fps 10-bit HEVC / 1080p60 HEVC** 原始串流，同時保留同解析度不同編碼／幀率／碼率選項並徹底避開 `ratio=1080p → 576p` 靜默降級。亦保留可選本地 Keystore 加密登入以存取自有帳號介面。
  - **微博（Weibo）**：支援 `weibo.com`、`m.weibo.cn`、`weibo.com/tv/show/`、`video.weibo.com`、`t.cn` 短網址、多影片混排動態（`mix_media_info`）與舊貼文 `/tv/api/component` 備援；免登入即可取得最高 **4K 60fps / 4K 50fps / 4K 30fps（15.1 Mbps）/ 2K 60fps** 無浮水印原始 MP4，過濾縮圖與字幕軌，修正 bps 單位，自動升級 `/large/` 原圖封面，並誠實獨立顯示創作者原始上傳碼率（`origin_total_bitrate`）。
  - **三種挑選策略與透明元數據**：兩平台均支援 **綜合最高品質**、**最高視訊碼率**、**最高相容性（既有 H.264/AAC MP4 不轉碼）** 三種策略與完整手動選單；嚴格區分 **實測（Probed）**、**宣告（Declared）**、**估算（Estimated）** 與 **未知（Unknown）**，獨立標示視訊碼率、音訊碼率、總碼率、10-bit 位元深度與免登入／已登入狀態。
- **高可靠串流下載、畫質降級防護、封面與安全直連**
  - 64 位元偏移串流寫入（支援 >4GB 檔案）、HTTP 206 斷點續傳（含省略 `Accept-Ranges` 之 CDN）、多工並行（1–6）、備援 CDN 切換、Wi-Fi 限制、空間不足防護、App 重啟恢復與 Android 12–17 `dataSync` 前景服務。
  - **下載後完整性與畫質降級檢查**：完成下載後自動實測容器結構與解析度，若 CDN 回傳降級畫質將主動警示並保留檔案供檢查，絕不靜默覆蓋。
  - **原圖封面下載與安全直連複製**：支援一鍵下載原圖封面至相簿 `Pictures/YuaDL` 或 SAF；支援複製公開影片直連並提醒時效性，且透過 `SafeDirectUrlPolicy` 嚴格阻擋含 Cookie、Token、PAT 或個人識別參數的敏感連結。
- **原生個別 App 語言切換與完整繁體中文化**
  - 採用 Android 原生 **Per-app Language API**（`AppCompatDelegate.setApplicationLocales` + `localeConfig` + `AppLocalesMetadataHolderService`，兼容 `minSdk 31` 至 Android 17），支援 Android 系統設定內的個別 App 語言同步。
  - 設定頁提供「介面語言」選項：**跟隨系統（預設）**、**繁體中文**、**简体中文**、**English**；切換後即時自動套用、無須手動重啟 App，不中斷背景下載且完整保留解析結果、下載紀錄與設定；四套語系鍵值 100% 一致且通過繁體中文零簡體混用自動化測試。
- **App 內安全自動更新（GitHub Releases 公開優先）**
  - **預設使用公開 GitHub Releases API，完全免填 PAT**：啟動時依 6 小時間隔與 ETag／快取自動檢查，並保留手動立即檢查與 Stable／Beta 雙通道（嚴格 SemVer + 單調遞增 `versionCode` 不降級）。
  - 僅於公開 API 遇權限或速率限制時才啟用「進階設定」中的選填唯讀 PAT 備援；網路中斷或 5xx 異常自動重試而不誤切 PAT；優先透過公開 Release Asset 下載並保留跨網域重導向 `Authorization` 剝除機制。
  - 強制驗證 **SHA-256、Package ID 與 APK 簽章一致性**，經 Android `PackageInstaller` 由使用者確認安裝，原地升級完整保留設定、歷史與登入資訊。

---

## 專案文件

- [ARCHITECTURE.md](ARCHITECTURE.md) — 模組化架構與資料流設計
- [BUILD_GUIDE.md](BUILD_GUIDE.md) — Debian / Linux 建置、測試與同金鑰簽章指南
- [QUALITY_BENCHMARK.md](QUALITY_BENCHMARK.md) — FFprobe / FFmpeg 實測品質基準與逐位元比對結果
- [TEST_REPORT.md](TEST_REPORT.md) — 單元測試、Mock、真實 E2E 與實機待驗證項目報告
- [HIVITOOL_RESEARCH.md](HIVITOOL_RESEARCH.md) — HiViTool 合規研究、Douyin 原流突破與 Weibo 深入實測
- [LEGAL_COMPLIANCE.md](LEGAL_COMPLIANCE.md) — 授權相容性、隱私安全與合規聲明
- [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) — 第三方相依套件與開源研究授權清單
- [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) — 階段實作進度與後續規劃
- [CHANGELOG.md](CHANGELOG.md) — 版本變更紀錄

---

## 授權條款

本專案採用 **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** 授權，詳見 [LICENSE](LICENSE)。請僅下載您具有合法存取與使用權限的媒體內容，並遵守相關著作權法規與平台服務條款。
