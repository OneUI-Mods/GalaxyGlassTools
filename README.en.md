# Galaxy Glass Tools

This prerelease installs on Android 15 (API 35) or later. Experimental support covers the One UI Home dock and long-press menu on Android 15 Galaxy devices, plus Samsung Capture on Android 16 Galaxy devices.

[日本語](README.md) · English · [Developer guide](docs/development.md)

An Android module for glass effects in Galaxy SystemUI, One UI Home, Samsung Capture and system apps with screens. Configure the Quick Panel, notifications and lock screen, volume panel, Home folders and dock, and capture controls independently.

1. Install Galaxy Glass Tools.
2. For an existing setup, update to One UI Home Tweaks 0.21.52 and Galaxy Capture Tools 0.4.15 or later. The app imports the previous glass settings once.
3. Enable Galaxy Glass Tools in Vector or another libxposed API 102 manager and select SystemUI, One UI Home and Samsung Capture as needed.
4. Choose the features in the **Targets** tab. To include other system apps, select **Add all system apps to scope** and approve the request in your Xposed manager.
5. Reopen those apps or reload the selected SystemUI and launcher processes.

The system-app adapter styles toolbars, tabs, search bars, navigation, cards, dialogs, popups, and bottom sheets. It includes dedicated drawing paths for the share sheet, Samsung Keyboard backgrounds and candidates, and the preinstalled Chrome toolbar. The SystemUI adapter covers DeX title bars. To use it in a work profile, add that profile's system apps to the Vector scope.

Authentication screens, protected windows, and the keyboard during password entry retain their native appearance.

On Galaxy devices running Android 17 or later, glass effects are enabled dynamically without hardcoded build or fingerprint locks whenever the host's classes, method signatures, and field types match. The dock checks its own method signatures, so it can work on launchers where some Home effects are unavailable. The local preview is available without enabling the module.

The **Manage** tab can reload One UI Home and Samsung Capture separately with root access. Home opens immediately. Samsung Capture starts on the next screenshot or recording. A current recording or screen share blocks its reload.

Built-in crash protection pauses hooks automatically if repeated startup crashes occur. Background ANRs are excluded from triggering it, protection resets automatically on version changes, and you can manually clear blocks for all hosts anytime via **Reset crash protection** in the **Manage** tab.
