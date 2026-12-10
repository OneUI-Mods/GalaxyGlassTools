# ==============================================================================
# GalaxyGlassTools R8 Full Mode 最適化ルール
# ==============================================================================

# 積極的なインライン化・アクセス最適化を有効化
# ApplicationComposeChrome のスタックトレース自モジュール判定（net.ryuya_dev.galaxyglass.）を保つため自パッケージ配下へ集約する
-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'net.ryuya_dev.galaxyglass.o'

# Vector (libxposed API 102) のエントリーポイントとライフサイクルメソッドを保持
-keep class net.ryuya_dev.galaxyglass.HookEntry {
    public <init>();
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface$PackageReadyParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
    public void onHotReloaded(io.github.libxposed.api.XposedModuleInterface$HotReloadedParam);
}

# 署名済みホット更新ロジック（SignedLogic / GlassLightingRuntime）の ABI 境界と動的ロード対象パッケージを保持
-keep class net.ryuya_dev.galaxyglass.GlassLightingV1 { *; }
-keep class net.ryuya_dev.galaxyglass.GlassGradients { *; }
-keep class net.ryuya_dev.galaxyglass.GlassMaterial$Profile { *; }
-keep class net.ryuya_dev.galaxyglass.live.** { *; }

# 別 ClassLoader で常駐ロードされる Compose コールバック（GlassComposeCallbacks）を保持
-keep class net.ryuya_dev.galaxyglass.resident.** { *; }

# AndroidManifest 登録コンポーネント
-keep class net.ryuya_dev.galaxyglass.ModuleApplication { *; }
-keep class net.ryuya_dev.galaxyglass.ConfigProvider { *; }
-keep class net.ryuya_dev.galaxyglass.compat.DexKitProvider { *; }

# レイアウト XML から生成されるカスタム View
-keep class net.ryuya_dev.galaxyglass.GlassPreview {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# libxposed service の Binder / AIDL / Parcelable 境界のみ保持
-keep class io.github.libxposed.service.XposedProvider { *; }
-keep class io.github.libxposed.service.XposedServiceHelper {
    static void onBinderReceived(android.os.IBinder);
}
-keep interface io.github.libxposed.service.I* { *; }
-keep class io.github.libxposed.service.I*$* { *; }
-keep class io.github.libxposed.service.* implements android.os.Parcelable {
    public static final ** CREATOR;
}

# DexKit JNI (libdexkit.so) から直接参照される native メソッドのみ保持
-keepclasseswithmembers,includedescriptorclasses class org.luckypray.dexkit.** {
    native <methods>;
}

# ホストアプリ側 ClassLoader / DexKit へ文字列で渡すライブラリクラス名の R8 書き換えを防止
-keep class androidx.appcompat.widget.SearchView
-keep class androidx.cardview.widget.CardView
-keep class androidx.lifecycle.LifecycleOwner
-keep class androidx.lifecycle.LifecycleRegistry
-keep class androidx.lifecycle.ViewTreeLifecycleOwner
-keep class androidx.savedstate.SavedStateRegistryOwner
-keep class androidx.savedstate.ViewTreeSavedStateRegistryOwner
-keep class kotlin.Unit
-keep class kotlin.jvm.functions.Function1
-keep class kotlin.jvm.functions.Function2

# compileOnly 依存および推移的ライブラリに対する警告抑止
-dontwarn io.github.libxposed.**
-dontwarn org.luckypray.dexkit.**
-dontwarn org.jf.**
-dontwarn com.google.common.**
-dontwarn javax.annotation.**
