package net.ryuya_dev.galaxyglass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigProviderAuthorizationTest {
    @Test
    fun guardStateAllowsSelfOwnerAndInstalledManagedProfileCallers() {
        val knownHosts = GlassTargets.HOSTS
        val installed = setOf("com.android.chrome", "com.sec.android.app.myfiles")

        // 自アプリとオーナーユーザーは常に許可する。
        assertTrue(
            ConfigProvider.isAllowedGuardStateCaller(
                uid = 10200,
                myUid = 10200,
                callingPackage = BuildConfig.APPLICATION_ID,
                callerPackages = setOf(BuildConfig.APPLICATION_ID),
                knownHosts = knownHosts,
                isInstalledPackage = { it in installed },
            ),
        )
        assertTrue(
            ConfigProvider.isAllowedGuardStateCaller(
                uid = 1000,
                myUid = 10200,
                callingPackage = GlassTargets.SYSTEM_UI,
                callerPackages = setOf(GlassTargets.SYSTEM_UI),
                knownHosts = knownHosts,
                isInstalledPackage = { it in installed },
            ),
        )

        // 仕事用プロファイル（userId = 10）のインストール済みアプリ・対象ホストは許可する。
        assertTrue(
            ConfigProvider.isAllowedGuardStateCaller(
                uid = 1_010_234,
                myUid = 10200,
                callingPackage = "com.android.chrome",
                callerPackages = setOf("com.android.chrome"),
                knownHosts = knownHosts,
                isInstalledPackage = { it in installed },
            ),
        )
        assertTrue(
            ConfigProvider.isAllowedGuardStateCaller(
                uid = 1_001_000,
                myUid = 10200,
                callingPackage = GlassTargets.LAUNCHER,
                callerPackages = setOf(GlassTargets.LAUNCHER),
                knownHosts = knownHosts,
                isInstalledPackage = { false },
            ),
        )

        // 仕事用プロファイルでパッケージ不一致または未確認パッケージは拒否する。
        assertFalse(
            ConfigProvider.isAllowedGuardStateCaller(
                uid = 1_010_999,
                myUid = 10200,
                callingPackage = "com.example.spoofed",
                callerPackages = setOf("com.android.chrome"),
                knownHosts = knownHosts,
                isInstalledPackage = { it in installed },
            ),
        )
        assertFalse(
            ConfigProvider.isAllowedGuardStateCaller(
                uid = 1_010_999,
                myUid = 10200,
                callingPackage = "com.example.unknown",
                callerPackages = setOf("com.example.unknown"),
                knownHosts = knownHosts,
                isInstalledPackage = { it in installed },
            ),
        )
        assertFalse(
            ConfigProvider.isAllowedGuardStateCaller(
                uid = 1_010_999,
                myUid = 10200,
                callingPackage = null,
                callerPackages = emptySet(),
                knownHosts = knownHosts,
                isInstalledPackage = { it in installed },
            ),
        )
    }
}
