# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · 繁體中文 · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Galaxy Glass Tools 是一款支援 Vector / libxposed 的模組，可為 Samsung Galaxy 的 SystemUI、One UI 主螢幕、Samsung Capture 以及具備介面的系統應用程式套用玻璃質感效果。可個別切換快速面板、通知與鎖定畫面、音量面板、主螢幕資料夾與 Dock、以及截圖／錄影操作介面。

## 支援環境

可安裝於 Android 15（API 35）以上的 `arm64-v8a` Galaxy 裝置（`targetSdk 37`）。模組會於執行期動態比對目標應用程式的類別、方法與欄位，僅在符合條件時套用對應的玻璃效果。

從 **Android 15（One UI 7，Beta）** 起，One UI 主螢幕的 Dock、資料夾與各類選單（含長按選單），以及側螢幕面板設定、SystemUI 和 Samsung Capture 都支援玻璃效果。您也可以一次將其他系統應用程式加入作用範圍（One UI 7 為 Beta 支援）。

Dock 會獨立驗證所需方法簽章，因此在主螢幕其他效果不可用時仍可能正常運作。開啟、關閉或切換應用程式的動畫期間，Dock 玻璃背景也能平順跟隨桌布的縮放與位移。

## 支援語言

應用程式介面支援以下 **10 種語言**：

- English (`en`)、日本語 (`ja`)、한국어 (`ko`)、简体中文 (`zh-CN`)、繁體中文 (`zh-TW`)、Русский (`ru`)、Português (Brasil) (`pt-BR`)、Bahasa Indonesia (`id`)、Türkçe (`tr`)、Español (`es`)

預設跟隨系統語言。在 Android 13 以上裝置中，可透過 **設定 → 應用程式 → Galaxy Glass Tools → 語言** 單獨指定本應用程式的顯示語言。

## 安裝與設定

1. 從 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest) 安裝已簽署的正式版 APK。啟用模組前即可於應用程式內預覽玻璃效果。
2. 若要從舊應用程式移轉設定，請將 One UI Home Tweaks 更新至 0.21.52、Galaxy Capture Tools 更新至 0.4.15 以上，原有玻璃設定會自動匯入一次。
3. 在 Vector 或其他支援 libxposed API 102 的管理員中啟用 Galaxy Glass Tools，並依需求勾選 SystemUI、One UI 主螢幕與 Samsung Capture。
4. 於 **套用對象** 分頁選擇要啟用的功能；若要套用至其他系統應用程式，點選 **批次將系統應用程式加入作用範圍** 並在管理員中核准。
5. 重新開啟目標應用程式，或重新載入 SystemUI／One UI 主螢幕程序以套用設定。

## 系統應用程式作用範圍

適用於標準工具列、分頁、搜尋列、導覽列、卡片、對話框、彈出視窗與底部工作表，並為分享選單、三星鍵盤背景與候選字欄及預載 Chrome 工具列提供專屬繪製處理。DeX 標題列包含於 SystemUI 作用範圍內。

批次選取會略過無介面的系統背景常駐程式及 Google Play 商店、Google Play 服務等部分 Google 應用程式。若在 Vector 手動加入這些 Google 應用程式，開啟 Galaxy Glass Tools 時會提示可能影響 Play Integrity 驗證或 root／Zygisk 偵測。

選擇 **繼續使用玻璃效果** 可保留效果；在警告對話框或 **套用對象** 分頁的警告卡片中點選 **從作用範圍移除** 即可一鍵移除清單中的應用程式。

模組會自動從 Chrome 轉譯器等隔離程序及 Google Play 服務的無介面子程序（如 `:unstable`）脫離。若要在工作設定檔中使用，請另行將該設定檔的系統應用程式加入 Vector 作用範圍。驗證畫面、受保護視窗與輸入密碼時的鍵盤一律維持原廠外觀。

## 管理分頁

- **重新載入元件** — 授予 Root 權限後可分別重新載入 One UI 主螢幕與 Samsung Capture。主螢幕會立即重啟，Samsung Capture 則會在下次截圖或錄影時啟動（錄影或螢幕分享期間不可重載）。
- **Material You** — 開啟後透過 Material 3 Dynamic Color 依桌布調整配色；關閉或不支援時使用標準藍色主題。
- **開放原始碼授權** — 可於同一畫面搜尋、瀏覽並複製 [應用程式授權](../LICENSE) 與 [第三方函式庫授權](../THIRD_PARTY_NOTICES.md)。
- **重設當機保護** — 手動解除所有目標應用程式的封鎖；解除後請重新開啟應用程式或重載程序。

## 當機保護、省電與輕量化

CrashGuard 會在程序啟動後連續發生當機時自動暫停該程序的 Hook（不計入背景 ANR），並在模組或目標應用程式變更版本時自動重設。

畫面靜止時，即時背景擷取間隔會逐步退避至最長 1 秒以節省電力。

快速面板磚塊（QuickTiles）等功能透過 DexKit 動態定位目標，並依功能快取於記憶體與儲存空間中避免重複掃描。正式版建置採用 R8 縮減 DEX、移除未用資源與多餘中繼資料，透過 `localeFilters` 僅保留 10 種語言並限定 `arm64-v8a` 原生函式庫以縮小 APK 體積。

## 開發與授權

架構與建置說明請參閱 [開發者文件](development.md)。

本應用程式以 [MIT License](../LICENSE) 釋出，相依函式庫授權請見 [第三方聲明](../THIRD_PARTY_NOTICES.md)。

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
