# Galaxy Glass Tools

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/GalaxyGlassTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/GalaxyGlassTools/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/GalaxyGlassTools?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest)
![Android 15+](https://img.shields.io/badge/Android-15%2B-168454?style=flat-square&logo=android&logoColor=white)
![One UI 7 beta, 8, 9](https://img.shields.io/badge/One_UI-7%20beta%20%7C%208%20%7C%209-6750a4?style=flat-square)

[日本語](README.md) · English · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

Galaxy Glass Tools is a Vector/libxposed module that adds glass effects to Galaxy SystemUI, One UI Home, Samsung Capture, and system apps with screens. You can configure the Quick Panel, notifications and lock screen, volume panel, Home folders and dock, and capture controls independently.

## Compatibility

Galaxy Glass Tools runs on `arm64-v8a` Galaxy devices with Android 15 (API 35) or later (`targetSdk 37`). It checks each target app's classes, methods, and fields at runtime and applies each effect only when its requirements are met.

On **Android 15 (One UI 7, Beta) and later**, glass effects are available for the One UI Home dock, folders, and menus (including the long-press menu), as well as Edge panel settings, SystemUI, and Samsung Capture. You can add other system apps to the scope in bulk (One UI 7 support is in Beta).

The dock checks its own method signatures, so it can work even when other Home effects are unavailable. The dock's glass background smoothly follows the wallpaper as it zooms and shifts when you open, close, or switch apps.

## Supported languages

The app UI supports **10 locales**:

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`), and Español (`es`).

By default, the app follows your device language. On Android 13 and later, you can set a per-app language under **Settings → Apps → Galaxy Glass Tools → Language**.

## Installation and setup

1. Install the signed release APK from [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/GalaxyGlassTools/releases/latest). You can preview glass effects in the app before enabling the module.
2. If migrating, update One UI Home Tweaks to 0.21.52 and Galaxy Capture Tools to 0.4.15 or later. Galaxy Glass Tools imports your previous glass settings once.
3. Enable Galaxy Glass Tools in Vector or another libxposed API 102 manager and select SystemUI, One UI Home, and Samsung Capture as needed.
4. Choose the features you want in the **Targets** tab. To include other system apps, select **Add all system apps to scope** and approve the request in your manager.
5. Reopen the affected apps. For SystemUI and One UI Home, you can reload the relevant processes to apply your settings.

## System app scope

Glass effects apply to standard toolbars, tabs, search bars, navigation, cards, dialogs, popups, and bottom sheets. The share sheet, Samsung Keyboard backgrounds and suggestions, and the preinstalled Chrome toolbar have dedicated rendering support. The SystemUI scope includes DeX title bars.

Bulk selection skips system daemons without a user interface and some Google apps, including the Google Play Store and Google Play services. If you add these Google apps manually in Vector, Galaxy Glass Tools warns you that doing so may affect Play Integrity checks or the detection of root or Zygisk.

Choose **Keep using glass** to keep the effects on those apps. To remove all listed apps in one tap, choose **Remove from scope** in the dialog or on the warning card in **Targets**.

The module automatically detaches from isolated processes such as Chrome renderers and from certain background processes of Google Play services, including `:unstable`.

For a work profile, add that profile's system apps to the Vector scope separately.

Authentication screens, protected windows, and the keyboard during password entry retain their native appearance.

## Manage tab

- **Reload components** — With root access, you can reload One UI Home and Samsung Capture separately. Home opens immediately. Samsung Capture starts on the next screenshot or recording. You cannot reload Samsung Capture while recording or sharing your screen.
- **Material You** — Turn this on to match the colors in Galaxy Glass Tools to your wallpaper using Material 3 Dynamic Color. The app uses the default blue theme when the switch is off or Dynamic Color is unavailable.
- **Open-source licenses** — Search the [app license](LICENSE) and [open-source library licenses](THIRD_PARTY_NOTICES.md) on one screen. Open any license to read or copy the full text. Libraries with identical Apache License 2.0 terms share a single copy of the license text.
- **Reset crash protection** — Manually clear blocks for all target apps. Reopen the affected apps or reload their processes to apply the reset.

## Crash protection, power saving, and performance

CrashGuard automatically pauses hooks in a process that repeatedly crashes just after startup. Background ANRs do not count as startup crashes. Protection resets automatically when the module or the target app changes version.

While the screen is idle, live backdrop capture gradually backs off to 1-second intervals to reduce power consumption.

The module uses DexKit to dynamically locate hook targets for features such as Quick Panel tiles (QuickTiles). It caches results for each feature in memory and on disk to avoid repeated scans.

Release builds use R8 to shrink DEX code, reducing DEX memory use in each process within the Vector scope. To keep the APK small, these builds remove unused resources and unnecessary metadata, limit locales to the 10 supported languages via `localeFilters`, and package native libraries only for `arm64-v8a`.

## Development and license

See the [Developer guide](docs/development.md) for architecture and build details.

Galaxy Glass Tools is licensed under the [MIT License](LICENSE). See [third-party notices](THIRD_PARTY_NOTICES.md) for dependency licenses.

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
