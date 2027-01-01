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
    private const val CLASS_ID = "\$r8\$classId"
    private const val QS = "com.android.systemui.samsung.quicksetting.ui."
    private const val TILES = "${QS}tiles."
    const val SLIDER_TRACK_PREFIX = "drawBidirectionalBarTrackProgressThumbContent-"
    const val ROUND_ICON_PREFIX = "RoundIcon-"
    private const val PANEL = "${QS}panel."
    private const val DETAILS = "${QS}details."
    private const val MEDIA = "${QS}media.components."
    private val dndContentOwners = listOf(
        "${DETAILS}dnd.DndDetailContentKt",
        "com.android.systemui.qs.tiles.impl.dnd.ui.composable.DndDetailContentKt",
    )
    private val actionCaptures = setOf(
        "androidx.compose.material3.TooltipState",
        "androidx.compose.foundation.interaction.MutableInteractionSource",
        "kotlinx.coroutines.CoroutineScope",
        "kotlin.jvm.functions.Function0",
    )

    /** 解決されたクラス・メソッド・フィールド名の束。未解決項目は null となり呼び出し側でフォールバックする。 */
    data class Bindings(
        val simBarClass: String?,
        val headerTooltipClass: String?,
        val securityFooterClass: String?,
        val emptyMediaClasses: List<String>,
        val controlBarClass: String?,
        val dndActions: DndActions?,
        val surfaceContentClass: String?,
        val surfaceMethodName: String?,
        val headerActionClass: String?,
        val headerActionIconField: String?,
        val sizeMethodName: String?,
        val sliderMethodName: String?,
        val standaloneSliderMethodName: String?,
        val sliderTrackMethodName: String?,
        val roundIconMethodName: String?,
        val detailBgMethodName: String?,
        val oneUi90MediaMethodName: String?,
        val mediaMethodName: String?,
        val volumeRadioMethodName: String?,
    )

    data class DndActions(val owner: String, val method: String, val parameters: Int)

    /** 単独の明るさ・音量バーだけを選び、タイル結合型の外枠との重複を避ける。 */
    internal fun isStandaloneSlider(progress: String?, action: String?): Boolean =
        progress?.startsWith("${TILES}IconProgressBarKt\$") == true &&
            (action?.startsWith("${TILES}BrightBarKt\$") == true ||
                action?.startsWith("${TILES}VolumeBarKt\$") == true)

    /** カード内の小アイコンやグリッド内の円には適用しない。 */
    internal fun isStandaloneRoundTile(background: String?, isOneCell: Boolean): Boolean =
        isOneCell && background?.startsWith("${TILES}QuickTileKt\$") == true

    internal fun matchesRoundIcon(parameters: Array<Class<*>>, modifier: Class<*>): Boolean =
        parameters.size >= 12 && parameters[0] == modifier &&
            parameters[1].name == "kotlin.jvm.functions.Function0" &&
            parameters[10] == Boolean::class.javaPrimitiveType

    internal fun isHeaderTooltip(fields: List<String>): Boolean = fields.count { it != CLASS_ID } == 1

    internal fun headerActionIcon(fields: Map<String, String>): String? {
        if (!fields.values.containsAll(actionCaptures)) return null
        return fields.entries.singleOrNull { it.key != CLASS_ID && it.value == "int" }?.key
    }

    internal fun findDndActions(lambda: (String) -> String?, hasItem: (String) -> Boolean): String? {
        lambda("${DETAILS}DndDetailPageKt")?.let { return it }
        for (owner in dndContentOwners) {
            if (hasItem(owner)) return owner
            lambda(owner)?.let { return it }
        }
        return null
    }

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
            DexRuntimeCache.queryOrWarmup(apk, DexKitConfig.QUICK_TILES_RULE, onReady, ::scan)
        }.onFailure {
            HookEntry.log("GLASS_QUICK_TILES_DEXKIT_UNAVAILABLE ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull() ?: return null

        return bindings(map).also { memoryCache[apk] = it }
    }

    internal fun bindings(map: Map<String, String?>): Bindings =
        Bindings(
            simBarClass = map["simBar"],
            headerTooltipClass = map["headerTooltip"],
            securityFooterClass = map["securityFooter"],
            emptyMediaClasses = runCatching { DexRuntimeCache.list(map, "emptyMedia").distinct() }
                .getOrDefault(emptyList()),
            controlBarClass = map["controlBar"],
            dndActions = map["dndActions"]?.let {
                if (it in dndContentOwners) DndActions(it, "DndItem", 5) else DndActions(it, "invoke", 3)
            },
            surfaceContentClass = map["surfaceContent"],
            surfaceMethodName = map["surfaceMethod"],
            headerActionClass = map["headerAction"],
            headerActionIconField = map["headerActionIconField"],
            sizeMethodName = map["sizeMethod"],
            sliderMethodName = map["sliderMethod"],
            standaloneSliderMethodName = map["standaloneSliderMethod"],
            sliderTrackMethodName = map["sliderTrackMethod"],
            roundIconMethodName = map["roundIconMethod"],
            detailBgMethodName = map["detailBgMethod"],
            oneUi90MediaMethodName = map["oneUi90MediaMethod"],
            mediaMethodName = map["mediaMethod"],
            volumeRadioMethodName = map["volumeRadioMethod"],
        )

    private fun scan(bridge: DexKitBridge): Map<String, String?> {
        val result = linkedMapOf<String, String?>()

        // 3引数 invoke を持つ各 Compose コンテナラムダを構造一致で解決する
        result["simBar"] = findInvokeLambda(bridge, "${TILES}MultiSIMPreferredBarKt", 3)
        result["securityFooter"] = findInvokeLambda(bridge, "${QS}banner.SecurityFooterKt", 3)
        result["controlBar"] = findInvokeLambda(bridge, "${TILES}QuickControlBarKt", 3)
        // One UI 8.5 は各操作行を DndItem で描画し、合成ラムダは再構成専用のため対象外とする。
        result["dndActions"] = findDndActions({ findInvokeLambda(bridge, it, 3) }) { owner ->
            bridge.findMethod {
                searchPackages(owner.substringBeforeLast('.'))
                matcher {
                    declaredClass = owner
                    name = "DndItem"
                    paramTypes("java.lang.String", "kotlin.jvm.functions.Function0", "boolean", "androidx.compose.runtime.Composer", "int")
                    returnType = "void"
                }
            }.singleOrNull() != null
        }

        // 同じ所有クラスに複数の描画経路があるため、条件に合うラムダをすべて保存する。
        fun emptyMediaLambdas(owner: String) = bridge.findClass {
            searchPackages("com.android.systemui.samsung.quicksetting.ui.tiles")
            matcher {
                className("${TILES}${owner}\$", StringMatchType.StartsWith)
                fields { add { type = "com.android.systemui.samsung.quicksetting.ui.base.spannablegrid.SpannableGridTileScope" } }
                methods { add { name = "invoke"; paramCount = 3 } }
            }
        }.map { it.name }.sorted()

        DexRuntimeCache.putList(result, "emptyMedia",
            emptyMediaLambdas("OneUI90EmptyMediaPlayerKt") + emptyMediaLambdas("EmptyMediaPlayerKt"))

        // SecQuickSettingHeaderKt の 3 引数ラムダのうち 1 フィールド保持のツールチップ本体を特定する
        result["headerTooltip"] = bridge.findClass {
            searchPackages("com.android.systemui.samsung.quicksetting.ui.panel")
            matcher {
                className("${PANEL}SecQuickSettingHeaderKt\$", StringMatchType.StartsWith)
                methods { add { name = "invoke"; paramCount = 3 } }
            }
        }.singleOrNull { cls -> isHeaderTooltip(cls.fields.map { it.name }) }?.name

        // SecQuickSettingHeaderKt のヘッダーアイコンボタン用 2 引数ラムダと drawable ID フィールドを特定する
        val headerAction = bridge.findClass {
            searchPackages("com.android.systemui.samsung.quicksetting.ui.panel")
            matcher {
                className("${PANEL}SecQuickSettingHeaderKt\$", StringMatchType.StartsWith)
                fields {
                    for (capture in actionCaptures) add { type = capture }
                    add { type = "int" }
                }
                methods { add { name = "invoke"; paramCount = 2 } }
            }
        }.mapNotNull { cls ->
            headerActionIcon(cls.fields.associate { it.name to it.typeName })?.let { cls.name to it }
        }.singleOrNull()
        result["headerAction"] = headerAction?.first
        result["headerActionIconField"] = headerAction?.second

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
        result["standaloneSliderMethod"] = findMangledMethod(bridge, "${TILES}BidirectionalBarKt", "BidirectionalBar-")
        result["sliderTrackMethod"] = findMangledMethod(bridge, "${TILES}BidirectionalBarKt", SLIDER_TRACK_PREFIX)
        result["roundIconMethod"] = findMangledMethod(bridge, "${TILES}RoundIconKt", ROUND_ICON_PREFIX)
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
