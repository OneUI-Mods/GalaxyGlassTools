# Galaxy Glass Tools

[日本語](README.md) · [English](README.en.md) · [Developer guide](docs/development.md)

Galaxy Glass Tools is a Vector/libxposed module that adds glass effects to Galaxy SystemUI, One UI Home, Samsung Capture, and system apps with screens. You can configure the Quick Panel, notifications and lock screen, volume panel, Home folders and dock, and capture controls independently.

## Compatibility

Galaxy Glass Tools runs on Galaxy devices with Android 15 (API 35) or later. It checks each target app's classes, methods, and fields at runtime and applies each effect only when its requirements are met.

- **Android 15 and later** — Glass effects are available for the One UI Home dock and long-press menu.
- **Android 16 and later** — Glass effects also extend to One UI Home folders and menus, Edge panel settings, SystemUI, and Samsung Capture. You can add other system apps to the scope in bulk.

The dock checks its own method signatures, so it can work even when other Home effects are unavailable. In `v0.4.65`, the dock's glass background smoothly follows the wallpaper as it zooms and shifts when you open, close, or switch apps.

## Installation and setup

1. Install Galaxy Glass Tools. You can preview glass effects in the app before enabling the module.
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

## Crash protection and performance

CrashGuard automatically pauses hooks in a process that repeatedly crashes just after startup. Background ANRs do not count as startup crashes. Protection resets automatically when the module or the target app changes version.

The module uses DexKit to dynamically locate hook targets for features such as Quick Panel tiles (QuickTiles). It caches results for each feature in memory and on disk to avoid repeated scans.

Release builds use R8 to shrink DEX code, reducing DEX memory use in each process within the Vector scope. To keep the APK small, these builds remove unused resources and unnecessary metadata and package native libraries only for `arm64-v8a`.
