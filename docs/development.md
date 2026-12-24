# Development

Use Android SDK 37.2 with Build Tools 37.0.0. The Gradle wrapper pins the build toolchain. Kotlin sources and the libxposed API 102 entry and scopes live under `app/src/main`.

Run `./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease`. Supply `GALAXY_GLASS_SIGNING_PROPERTIES` with the path to a local signing properties file for the signed release. Keep signing material outside Git. Use `apksigner verify --print-certs` and `zipalign -c -P 16 4` to verify the resulting release APK.

The old apps export their last glass settings to the release certificate of Galaxy Glass Tools. The new app owns the settings and writes imports once. Old applications keep their non-glass hooks and private configuration. The recording picker tags its native dialog so the separate theming module can style it in the same process.

[Rendering and review notes](glass-appearance.md)

The release APK bundles the Android 17 DexKit profiles as `assets/oneui-dexkit-profiles.json`. The profile digest in `DexKitConfig` identifies the cache generation. On the reviewed BZI9 stock SystemUI and Home APKs, the module retains the verified native class names and signatures even if a semantic search returns an unresolved entry. Updated APKs use the discovery result.

## Application scope

SystemUI, One UI Home, and Samsung Capture use dedicated adapters in the owner profile. API 102 bulk scope requests cover launchable system apps (including updated ones) and explicitly listed UI packages such as Samsung Keyboard.

Bulk requests skip headless system daemons, the Google Play Store, Google Play services, Google Services Framework, and Google Wallet. Scope cleanup preserves manual selections of these four Google packages in Vector. Their eligible UI processes still use `ApplicationGlassTargets.includes()`.

On Android 16 or later, `GlassActivity` checks the scope on launch, resume, and service connection. A dialog warns about possible effects on Play Integrity checks and root or Zygisk detection. The dialog and the **Targets** card both offer one-tap removal via `XposedService.removeScope()`. **Keep using glass** stores the acknowledged packages locally. A successful scope read clears acknowledgments for packages that have left the scope, so adding them again triggers a new warning.

`HookEntry` detaches before installing hooks in isolated processes and in three non-UI Google Play services processes (`com.google.android.gms:unstable`, `com.google.android.gms.persistent`, and `com.google.android.gms:snet`). A successful hot reload cancels pending unlock receivers and lifecycle callbacks before the old module retires.

For managed profiles, the common adapter requires a separate per-profile scope in Vector and waits for the profile to unlock. Hook processes read appearance settings from the framework's remote preferences.

The first Activity or the supported IME service initializes the common renderer. The Activity class loader is checked when it first appears, including components in isolated APK splits. The native traversal works in batches and continues into child controls. System bar drawing clips out surfaces already styled by the common renderer and covers the caption inset when Android supplies one. The WindowManager Shell layouts cover the separate DeX headers.

The common renderer styles app-owned surfaces while the screen and profile are unlocked. It rejects secure windows, password and private IME fields, and sensitive Activity or dialog types. The standard uninstall confirmation in Google Package Installer is identified by its native fragment and uninstall intent. Only its confirmation panel receives the glass finish. It uses Android window blur where the dialog theme supports it and Samsung per-view blur on Samsung's floating dialog. The renderer uses the existing material over native backgrounds and performs no screen capture. Each active app process has its own crash guard.

Launcher quick options reuse Samsung's menu crop. A separate background display list applies a single blur and tint to the crop. It is recorded again when the source, dimensions, theme or glass strength changes. Menu text, icons and their animations keep their native drawing paths.
