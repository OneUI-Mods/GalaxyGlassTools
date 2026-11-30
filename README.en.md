# Galaxy Glass Tools

This prerelease installs on Android 16 (API 36) or later. On Android 16 Galaxy devices, support for the One UI Home dock, the long-press menu, and Samsung Capture is experimental.

[日本語](README.md) · [Developer guide](docs/development.md)

An Android module for glass effects in Galaxy SystemUI, One UI Home, Samsung Capture and system apps with screens. Configure the Quick Panel, notifications and lock screen, volume panel, Home folders and dock, and capture controls independently.

1. Install Galaxy Glass Tools.
2. For an existing setup, update to One UI Home Tweaks 0.21.52 and Galaxy Capture Tools 0.4.15 or later. The app imports the previous glass settings once.
3. Enable Galaxy Glass Tools in Vector or another libxposed API 102 manager and select SystemUI, One UI Home and Samsung Capture as needed.
4. Choose the features in the **Targets** tab. To include other system apps, select **Add all system apps to scope** and approve the request in your Xposed manager.
5. Reopen those apps or reload the selected SystemUI and launcher processes.

The system-app adapter styles toolbars, tabs, search bars, navigation, cards, dialogs, popups, and bottom sheets. It includes dedicated drawing paths for the share sheet, Samsung Keyboard backgrounds and candidates, and the preinstalled Chrome toolbar. The SystemUI adapter covers DeX title bars. To use it in a work profile, add that profile's system apps to the Vector scope.

Authentication screens, protected windows, and the keyboard during password entry retain their native appearance.

On Galaxy devices running Android 17, glass effects require matching classes, method signatures and field types in each host. The physical-device baseline is Galaxy S26 Ultra. The dock checks its own method signatures, so it can work on launchers where some Home effects are unavailable. The local preview is available without enabling the module.

The **Manage** tab can reload One UI Home and Samsung Capture separately with root access. Home opens immediately. Samsung Capture starts on the next screenshot or recording. A current recording or screen share blocks its reload.
