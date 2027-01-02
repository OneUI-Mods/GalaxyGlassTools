package net.ryuya_dev.galaxyglass

import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import androidx.collection.SparseArrayCompat
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal enum class NowBarPart { ITEM, BORDER, BACKGROUND, EXCLUDED, OTHER }

/** プラグインの読み込み先ごとに、対象外を含めて解決済みの ID を再利用する。 */
internal class NowBarIdCache<R : Any>(private val entryName: (R, Int) -> String) {
    private val entries = WeakHashMap<R, SparseArrayCompat<NowBarPart>>()
    private var lastResources = WeakReference<R>(null)
    private var lastParts: SparseArrayCompat<NowBarPart>? = null

    fun part(resources: R, id: Int): NowBarPart {
        if (id == View.NO_ID || id == 0 || id ushr 24 == 0x01) return NowBarPart.OTHER
        val cached = lastParts
        val parts = if (cached != null && lastResources.get() === resources) cached else {
            entries.getOrPut(resources) { SparseArrayCompat() }.also {
                lastResources = WeakReference(resources)
                lastParts = it
            }
        }
        parts[id]?.let { return it }
        val name = runCatching { entryName(resources, id) }.getOrNull()
        val part = when {
            name == "nowbar_item_root_view" -> NowBarPart.ITEM
            name == "nowbar_card_border_stroke_view" -> NowBarPart.BORDER
            name == "nowbar_cardview_background" -> NowBarPart.BACKGROUND
            name == "nowbar_cardview_mpsm_background" || name?.startsWith("nowbar_card_settings_") == true ->
                NowBarPart.EXCLUDED
            else -> NowBarPart.OTHER
        }
        parts.put(id, part)
        return part
    }

    fun clear() {
        lastResources.clear()
        lastParts = null
        entries.clear()
    }
}

/** 各カードの候補を親へ集約し、カードの境界を越えて候補を持ち出さない。 */
internal abstract class NowBarCardSelector<T : Any> {
    protected abstract fun part(node: T): NowBarPart
    protected abstract fun visible(node: T): Boolean
    protected abstract fun childCount(node: T): Int
    protected abstract fun childAt(node: T, index: Int): T

    private var foundItem = false

    fun collect(root: T, targets: MutableList<T>) {
        foundItem = false
        val fallback = visit(root, targets)
        // カード単位のコンテナがない旧レイアウトだけは全体を一つのカードとして扱う。
        if (!foundItem && fallback != null) targets.add(fallback)
    }

    private fun visit(node: T, targets: MutableList<T>): T? {
        val role = part(node)
        if (role == NowBarPart.EXCLUDED) return null
        var best = when (role) {
            NowBarPart.BORDER, NowBarPart.BACKGROUND -> node.takeIf { visible(it) }
            else -> null
        }
        for (index in 0 until childCount(node)) {
            val candidate = visit(childAt(node, index), targets) ?: continue
            if (best == null || part(best) == NowBarPart.BACKGROUND && part(candidate) == NowBarPart.BORDER) {
                best = candidate
            }
        }
        if (role != NowBarPart.ITEM) return best
        foundItem = true
        if (best != null) targets.add(best)
        return null
    }
}

internal class GlassNowBarCards : NowBarCardSelector<View>() {
    private val ids = NowBarIdCache<Resources> { resources, id -> resources.getResourceEntryName(id) }

    override fun part(node: View) = ids.part(node.resources, node.id)
    override fun visible(node: View) = node.isShown && node.width > 0 && node.height > 0
    override fun childCount(node: View) = (node as? ViewGroup)?.childCount ?: 0
    override fun childAt(node: View, index: Int): View = (node as ViewGroup).getChildAt(index)

    fun clear() = ids.clear()
}
