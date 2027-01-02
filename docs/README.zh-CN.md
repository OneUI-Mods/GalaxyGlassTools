# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · 简体中文 · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

Galaxy Glass Tools 是一款基于 Vector / libxposed 的模块，用于为三星 Galaxy 的 SystemUI、One UI 主屏幕、Samsung Capture 以及带界面的系统应用添加玻璃质感效果。可独立开关快捷面板、通知与锁屏、音量面板、主屏文件夹与底栏（Dock）及截屏/录屏控制界面。

## 兼容环境

支持运行 Android 15（API 35）及以上、采用 `arm64-v8a` 架构的 Galaxy 设备（`targetSdk 37`）。模块会在运行时动态匹配目标应用的类、方法与字段，仅在条件满足时启用对应的玻璃效果。

从 **Android 15（One UI 7，Beta）** 起，One UI 主屏幕的底栏（Dock）、文件夹和各类菜单（包括长按菜单），以及侧屏幕面板设置、SystemUI 和 Samsung Capture 均支持玻璃效果。你还可以将其他系统应用批量加入作用域（One UI 7 为 Beta 支持）。

底栏会独立校验所需方法签名，因此即使主屏幕的其他效果暂不可用，底栏玻璃仍可能正常工作。在打开、关闭或切换应用的动画过程中，底栏玻璃背景也会平滑跟随壁纸的缩放与位移变化。

## 支持语言

应用界面支持以下 **10 种语言**：

- English (`en`)、日本語 (`ja`)、한국어 (`ko`)、简体中文 (`zh-CN`)、繁體中文 (`zh-TW`)、Русский (`ru`)、Português (Brasil) (`pt-BR`)、Bahasa Indonesia (`id`)、Türkçe (`tr`)、Español (`es`)

默认跟随系统语言。在 Android 13 及以上系统中，可在 **设置 → 应用 → Galaxy Glass Tools → 语言** 中为本应用单独指定语言。

## 安装与配置

1. 通过 [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 或 [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest) 安装已签名的正式版 APK。启用模块前即可在应用内预览玻璃效果。
2. 如需从旧应用迁移设置，请先将 One UI Home Tweaks 更新至 0.21.52 及以上、Galaxy Capture Tools 更新至 0.4.15 及以上，现有玻璃设置会自动迁移一次。
3. 在 Vector 或其他支持 libxposed API 102 的管理器中启用 Galaxy Glass Tools，并按需勾选 SystemUI、One UI 主屏幕与 Samsung Capture。
4. 在 **应用目标** 标签中启用所需功能；如需覆盖其他系统应用，点击 **将所有系统应用添加到作用域** 并在管理器中确认授权。
5. 重新打开受影响的应用，或重载 SystemUI / One UI 主屏幕进程使设置生效。

## 系统应用作用域

玻璃效果适用于标准工具栏、标签栏、搜索栏、导航栏、卡片、对话框、弹窗及底部弹窗，并为分享菜单、三星键盘背景与候选栏以及预装 Chrome 工具栏提供专属渲染处理。DeX 标题栏归属 SystemUI 作用域。

批量添加会自动跳过无界面的系统守护进程以及 Google Play 商店、Google Play 服务等部分 Google 应用。若在 Vector 中手动勾选这些 Google 应用，打开 Galaxy Glass Tools 时会提示可能影响 Play Integrity 检测或 root / Zygisk 检测。

选择 **继续使用玻璃效果** 可保留效果；在警告弹窗或 **应用目标** 标签的警告卡片中点击 **从作用域中移除** 可一键移除列表中的应用。

模块会自动从 Chrome 渲染器等隔离进程以及 Google Play 服务的部分无界面子进程（如 `:unstable`）中脱离。如需在工作资料中生效，请单独将该资料下的系统应用加入 Vector 作用域。身份验证界面、受保护窗口及密码输入时的键盘始终保持原生外观。

## 管理标签页

- **重新加载组件** — 授予 Root 权限后可分别重载 One UI 主屏幕与 Samsung Capture。主屏幕会立即重启，Samsung Capture 则会在下次截屏或录屏时启动（录屏或屏幕共享期间不可重载）。
- **Material You** — 开启后通过 Material 3 Dynamic Color 随壁纸变化配色；关闭或设备不支持时使用标准蓝色主题。
- **开源许可证** — 可在同一界面搜索并查看、复制 [应用本体许可证](../LICENSE) 与 [第三方开源库许可证](../THIRD_PARTY_NOTICES.md)。
- **重置崩溃保护** — 手动解除所有目标应用的保护拦截；重置后请重新打开或重载对应进程。

## 崩溃保护、省电与轻量化

CrashGuard 会在目标进程启动后连续崩溃时自动暂停其 Hook（不计入后台 ANR），并在模块或目标应用版本变化时自动重置状态。

画面静止期间，实时背景采集间隔会逐步退避至最长 1 秒，以降低功耗。

快捷面板磁贴（QuickTiles）等功能通过 DexKit 动态定位目标，并将结果按功能缓存于内存与存储中避免重复扫描。正式版通过 R8 缩减 DEX 降低每个目标进程的内存占用，移除未用资源与冗余元数据，并通过 `localeFilters` 仅保留 10 种语言、仅打包 `arm64-v8a` 原生库以减小 APK 体积。

## 开发与许可证

架构与构建详情请参阅 [开发者文档](development.md)。

本应用采用 [MIT License](../LICENSE) 开源，依赖库授权详见 [第三方声明](../THIRD_PARTY_NOTICES.md)。

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
