# YuaDL

**YuaDL** 是一款專為 Android 12+ 打造的輕量原生高畫質影片與圖文下載器（Package ID: `com.hmy0901.yuadl`），以 **Kotlin + Jetpack Compose + Material 3 + OkHttp + Room** 開發，無 WebView 套殼介面、無第三方線上解析伺服器、無 FFmpeg 肥大套件依賴。

現階段專注於 **中國版抖音（Douyin，非 TikTok）** 與 **微博（Weibo）**，**預設免登入**即可直接偵測並下載平台合法提供的最高畫質原始串流、原圖與背景音樂，零轉碼、零升頻、零假數據。

---

## 核心特色（`v0.1.0-beta.5`）

- **抖音圖文作品完整解析、原圖探索與選用本機合成（Beta.5 新增）**
  - **精準媒體分類**：區分影片、圖文、混合貼文與背景音樂，絕不將背景音樂或封面誤判為影片，也不會於圖文卡片顯示一排未知影片規格。
  - **完整原順序原圖與無縮放來源發現**：保留全部圖片原始順序與重複圖片位置（CDN 備援鏡像收斂於 `backupUrls` 絕不誤增張數）；自動自 `img_bitrate` 發現平台合法簽章之未縮放原始解析度來源（如 `~q80` 實測 `3238×2160` / `3240×2160`，較 `images[]` 宣告 `2158×1440` 高出 2.25 倍像素），並支援全部圖片、單張、多選下載、縮圖瀏覽、全螢幕左右滑動預覽與背景音樂（M4A/AAC/MP3）獨立下載。
  - **選用本機合成影片（需編碼）**：純原生 Android `MediaCodec` + `MediaMuxer` + `MediaExtractor` 輕量實作（零 FFmpeg APK 膨脹），支援設定每張停留時間與音樂長度處理（裁切／循環／配合音樂／靜音），保持原圖比例不裁切並採用 `inSampleSize` 防止 OOM；介面明確標示「本機合成（需編碼）」而非平台原流，裝置編碼器不支援時誠實提示且不影響原圖與音樂下載。
- **微博多圖貼文與混合圖文影片支援（Beta.5 新增）**
  - 支援公開多圖貼文（`pic_ids` / `pic_infos`）與混合圖文影片貼文（`mix_media_info`），混合貼文中的影片與圖片分別展示、互不干擾。
  - 嚴格僅採用 API JSON 正式欄位（不猜測竄改網址），實測確認 `largest`（`/large/`）為真正未縮放原圖（實測可達 `4805×6407` / `6989×5242` / `1909×16378` 且原樣保留 GIF），並支援單張、多選、全選下載。
- **高畫質免登入影片解析引擎（真實平台 FFprobe 驗證）**
  - **抖音（Douyin）**：支援完整連結、短網址（`v.douyin.com`）、`modal_id`、純 ID、分享文字與多行批次；透過 `ratio=default` 原流來源（`/tos-cn-v-` Master）與尾端 `moov` HTTP Range 實測，免登入即可解鎖 **4K UHD / 2K 60fps 10-bit HEVC / 1080p60 HEVC** 原始串流，並保留可選本地 Keystore 加密登入。
  - **微博（Weibo）**：支援 `weibo.com`、`m.weibo.cn`、`weibo.com/tv/show/`、`video.weibo.com`、`t.cn` 短網址、多影片混排動態與 `/tv/api/component` 備援；免登入即可取得最高 **4K 60fps / 4K 50fps / 4K 30fps（15.1 Mbps）/ 2K 60fps** 無浮水印原始 MP4，並獨立顯示創作者原始上傳碼率（`origin_total_bitrate`）。
  - **三種挑選策略與透明元數據**：支援 **綜合最高品質**、**最高視訊碼率**、**最高相容性（H.264/AAC 不轉碼）** 與手動選單；嚴格區分實測、宣告、估算與未知。
- **高可靠串流與批次下載、MediaStore 集合分類與安全直連**
  - 支援 >4GB 檔案、HTTP 206 斷點續傳、多工並行（1–6）、備援 CDN 切換、批次下載進度／取消／重試失敗／部分成功回報、Wi-Fi 限制、空間不足防護、App 重啟恢復與 Android 12–17 `dataSync` 前景服務。
  - 依媒體類型自動匯出至正確 MediaStore 集合：**影片 → `Movies/YuaDL`**、**圖片 → `Pictures/YuaDL`**、**音樂 → `Music/YuaDL`**（或既有 SAF 自訂資料夾），檔名安全、補零可排序且含作品 ID 防止跨作品覆蓋。
  - Room 資料庫提供非破壞性遷移（`v1 → v2`），原地升級完整保留舊下載紀錄、佇列、設定與登入資訊。
- **原生個別 App 語言切換與完整繁體中文化**
  - 採用 Android 原生 **Per-app Language API**（`minSdk 31`–Android 17），支援系統「個別應用程式語言」雙向同步，提供 **跟隨系統（預設）**、**繁體中文**、**简体中文**、**English**，切換不中斷背景下載且繁體中文通過零簡體用詞自動化驗證。
- **App 內安全自動更新（GitHub Releases 公開優先）**
  - 預設使用公開 GitHub Releases API（完全免填 PAT），含 6 小時間隔與 ETag 快取、Stable／Beta 雙通道、選填唯讀 PAT 備援、跨域重導向 `Authorization` 剝除、SHA-256 與 APK 簽章驗證及 `PackageInstaller` 原地升級。

---

## 專案文件

- [ARCHITECTURE.md](ARCHITECTURE.md) — 模組化架構與資料流設計
- [BUILD_GUIDE.md](BUILD_GUIDE.md) — Debian / Linux 建置、測試與同金鑰簽章指南
- [QUALITY_BENCHMARK.md](QUALITY_BENCHMARK.md) — FFprobe / FFmpeg 實測品質基準與圖文／原圖驗證結果
- [TEST_REPORT.md](TEST_REPORT.md) — 單元測試、Mock、Room 遷移、真實 E2E 與待實機項目報告
- [HIVITOOL_RESEARCH.md](HIVITOOL_RESEARCH.md) — HiViTool 合規研究、Douyin 原流突破與 Weibo 深入實測
- [LEGAL_COMPLIANCE.md](LEGAL_COMPLIANCE.md) — 授權相容性、隱私安全與合規聲明
- [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) — 第三方相依套件與開源研究授權清單
- [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) — 階段實作進度與後續規劃
- [CHANGELOG.md](CHANGELOG.md) — 版本變更紀錄

---

## 授權條款

本專案採用 **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** 授權，詳見 [LICENSE](LICENSE)。請僅下載您具有合法存取與使用權限的媒體內容，並遵守相關著作權法規與平台服務條款。
