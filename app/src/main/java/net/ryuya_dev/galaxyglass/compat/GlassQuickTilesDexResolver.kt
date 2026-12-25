package net.ryuya_dev.galaxyglass.compat

import net.ryuya_dev.galaxyglass.HookEntry
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.util.concurrent.ConcurrentHashMap

/**
 * GlassQuickTiles で使用する SystemUI Compose 合成ラムダおよびマングル済みメソッドを
 * DexRuntimeCache 経由の機能別 DexKit クエリで構造解決するリゾルバー。
 */
internal object GlassQuickTilesDexResolver {
    private const val RULE = "glass-quick-tiles-v1"
    private const val QS = "com.android.systemui.samsung.quicksetting.ui."
    private const val TILES = "${QS}tiles."
    private const val PANEL = "${QS}panel."
    private const val DETAILS = "${QS}details."
    private const val MEDIA = "${QS}media.components."

    /** 解決されたクラス・メソッド・フィールド名の束。未解決項目は null となり呼び出し側でフォールバックする。 */
    data class Bindings(
        val simBarClass: String?,
        val headerTooltipClass: String?,
        val securityFooterClass: String?,
        val emptyMediaClass: String?,
        val controlBarClass: String?,
        val dndActionsClass: String?,
        val surfaceContentClass: String?,
        val surfaceMethodName: String?,
        val headerActionClass: String?,
        val headerActionIconField: String?,
        val sizeMethodName: String?,
        val sliderMethodName: String?,
        val detailBgMethodName: String?,
        val oneUi90MediaMethodName: String?,
        val mediaMethodName: String?,
        val volumeRadioMethodName: String?,
    )

    /** APK ごとの解決結果をインメモリ保持し、同一プロセス内の重複 IPC を防止する。 */
    private val memoryCache = ConcurrentHashMap<String, Bindings>()

    /** テスト用にインメモリキャッシュを初期化する。 */
    internal fun clearCacheForTest() {
        memoryCache.clear()
    }

    /**
     * 永続・インメモリキャッシュ付きで SystemUI の QuickTiles 合成シンボルを解決する。
     * キャッシュミス時はメインスレッドをブロックせずバックグラウンド解析へ逃がし `null` を返す。
     */
    fun resolve(onReady: () -> Unit): Bindings? {
        val apk = DexRuntimeCache.hostApkPath() ?: return null
        memoryCache[apk]?.let { return it }
        val map = runCatching {
            DexRuntimeCache.queryOrWarmup(apk, RULE, onReady) { bridge -> scan(bridge) }
        }.onFailure {
            HookEntry.log("GLASS_QUICK_TILES_DEXKIT_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull() ?: return null

        return Bindings(
            simBarClass = map["simBar"],
            headerTooltipClass = map["headerTooltip"],
            securityFooterClass = map["securityFooter"],
            emptyMediaClass = map["emptyMedia"],
            controlBarClass = map["controlBar"],
            dndActionsClass = map["dndActions"],
            surfaceContentClass = map["surfaceContent"],
            surfaceMethodName = map["surfaceMethod"],
            headerActionClass = map["headerAction"],
            headerActionIconField = map["headerActionIconField"],
            sizeMethodName = map["sizeMethod"],
            sliderMethodName = map["sliderMethod"],
            detailBgMethodName = map["detailBgMethod"],
            oneUi90MediaMethodName = map["oneUi90MediaMethod"],
            mediaMethodName = map["mediaMethod"],
            volumeRadioMethodName = map["volumeRadioMethod"],
        ).also { memoryCache[apk] = it }
    }

    private fun scan(bridge: DexKitBridge): Map<String, String?> {
        val result = linkedMapOf<String, String?>()

        // 3引数 invoke を持つ各 Compose コンテナラムダを構造一致で解決する
        result["simBar"] = findInvokeLambda(bridge, "${TILES}MultiSIMPreferredBarKt", 3)
        result["securityFooter"] = findInvokeLambda(bridge, "${QS}banner.SecurityFooterKt", 3)
        result["controlBar"] = findInvokeLambda(bridge, "${TILES}QuickControlBarKt", 3)
        result["dndActions"] = findInvokeLambda(bridge, "${DETAILS}DndDetailPageKt", 3)

        // One UI 9 のクラスを優先し、One UI 8 でも同じフィールドと引数の条件で絞り込む。
        fun emptyMediaLambda(owner: String) = bridge.findClass {
            searchPackages("com.android.systemui.samsung.quicksetting.ui.tiles")
            matcher {
                className("${TILES}${owner}\$", StringMatchType.StartsWith)
                fields { add { type = "com.android.systemui.samsung.quicksetting.ui.base.spannablegrid.SpannableGridTileScope" } }
                methods { add { name = "invoke"; paramCount = 3 } }
            }
        }.singleOrNull()?.name

        result["emptyMedia"] = emptyMediaLambda("OneUI90EmptyMediaPlayerKt") ?: emptyMediaLambda("EmptyMediaPlayerKt")

        // SecQuickSettingHeaderKt の 3 引数ラムダのうち 1 フィールド保持のツールチップ本体を特定する
        result["headerTooltip"] = bridge.findClass {
            searchPackages("com.android.systemui.samsung.quicksetting.ui.panel")
            matcher {
                className("${PANEL}SecQuickSettingHeaderKt\$", StringMatchType.StartsWith)
                methods { add { name = "invoke"; paramCount = 3 } }
            }
        }.singleOrNull { it.fields.size == 1 }?.name

        // SecQuickSettingHeaderKt のヘッダーアイコンボタン用 2 引数ラムダと drawable ID フィールドを特定する
        val headerAction = bridge.findClass {
            searchPackages("com.android.systemui.samsung.quicksetting.ui.panel")
            matcher {
                className("${PANEL}SecQuickSettingHeaderKt\$", StringMatchType.StartsWith)
                fields {
                    add { type = "androidx.compose.material3.TooltipState" }
                    add { type = "android.view.View" }
                    add { type = "int" }
                }
                methods { add { name = "invoke"; paramCount = 2 } }
            }
        }.singleOrNull()
        result["headerAction"] = headerAction?.name
        result["headerActionIconField"] = headerAction?.fields?.singleOrNull {
            it.typeName == "int" && !it.name.startsWith("\$r8\$")
        }?.name

        // Material3 SurfaceKt のコンテンツラムダ（MutableInteractionSource を持たず BorderStroke + Function2 を持つ）
        result["surfaceContent"] = bridge.findClass {
            searchPackages("androidx.compose.material3")
            matcher {
                className("androidx.compose.material3.SurfaceKt\$", StringMatchType.StartsWith)
                fields {
                    add { type = "androidx.compose.ui.Modifier" }
                    add { type = "androidx.compose.ui.graphics.Shape" }
                    add { type = "androidx.compose.foundation.BorderStroke" }
                    add { type = "kotlin.jvm.functions.Function2" }
                }
                methods { add { name = "invoke"; paramCount = 2 } }
            }
        }.singleOrNull { cls ->
            cls.fields.none { it.typeName == "androidx.compose.foundation.interaction.MutableInteractionSource" }
        }?.name

        // マングル済み Compose 値クラスメソッド群を接頭辞＋シグネチャで解決する
        result["surfaceMethod"] = findMangledMethod(bridge, "androidx.compose.material3.SurfaceKt", "surface-")
        result["sizeMethod"] = bridge.findMethod {
            searchPackages("androidx.compose.foundation.layout")
            matcher {
                declaredClass = "androidx.compose.foundation.layout.SizeKt"
                name("size-", StringMatchType.StartsWith)
                paramTypes("androidx.compose.ui.Modifier", "float", "float")
            }
        }.singleOrNull()?.name
        result["sliderMethod"] = findMangledMethod(bridge, "${TILES}IconProgressBarWithTileKt", "IconProgressBarWithTile-")
        result["detailBgMethod"] = findMangledMethod(bridge, "${DETAILS}PopupDetailSceneKt", "DetailBG-")
        result["oneUi90MediaMethod"] = findMangledMethod(bridge, "${MEDIA}OneUI90MediaPlayerPageKt", "OneUI90MediaPlayerPage-")
        result["mediaMethod"] = findMangledMethod(bridge, "${MEDIA}MediaPlayerPageKt", "MediaPlayerPage-")
        result["volumeRadioMethod"] = findMangledMethod(
            bridge,
            "com.android.systemui.volume.panel.component.selector.ui.composable.VolumePanelRadioButtonsKt",
            "VolumePanelRadioButtonBar-",
        )

        HookEntry.log("GLASS_QUICK_TILES_DEXKIT_RESOLVED count=${result.values.count { it != null }}/${result.size}")
        return result
    }

    private fun findInvokeLambda(bridge: DexKitBridge, ownerFqcn: String, invokeParams: Int): String? =
        bridge.findClass {
            searchPackages(ownerFqcn.substringBeforeLast('.'))
            matcher {
                className("$ownerFqcn\$", StringMatchType.StartsWith)
                methods { add { name = "invoke"; paramCount = invokeParams } }
            }
        }.singleOrNull()?.name

    private fun findMangledMethod(bridge: DexKitBridge, ownerFqcn: String, prefix: String): String? =
        bridge.findMethod {
            searchPackages(ownerFqcn.substringBeforeLast('.'))
            matcher {
                declaredClass = ownerFqcn
                name(prefix, StringMatchType.StartsWith)
            }
        }.singleOrNull()?.name
}
