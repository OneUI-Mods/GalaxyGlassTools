package net.ryuya_dev.galaxyglass

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.SeekBar
import kotlin.math.roundToInt

/** 標準の入力処理と状態遷移を維持し、ピルの地色だけを選ぶ。 */
internal enum class QuickPill(val profile: GlassMaterial.Profile, val reduction: Float) {
    BRIGHTNESS(GlassMaterial.Profile.QUICK_SLIDER, .72f),
    BUTTON(GlassMaterial.Profile.QUICK_CONTROL, .65f);

    fun fill(view: View): Drawable? = when (this) {
        // 進捗側は Samsung が型を指定して参照するため、ラップも差し替えもしない。
        BRIGHTNESS -> ((view as? SeekBar)?.progressDrawable as? LayerDrawable)
            ?.findDrawableByLayerId(android.R.id.background)
        BUTTON -> when (val stock = view.background) {
            is GradientDrawable -> stock
            // SeslRecoilDrawable の末尾のマスクと押下時の着色はそのまま残す。
            is LayerDrawable -> if (stock.numberOfLayers > 0 && stock.getId(0) != android.R.id.mask) {
                stock.getDrawable(0) as? GradientDrawable
            } else null
            else -> null
        }
    }
}

/** 再配色や背景の交換をまたいでも、最後に自分で変更した値だけを戻す。 */
internal class StockFillAlpha {
    private var stock: Drawable? = null
    private var original = 255
    private var applied = -1

    fun changed(fill: Drawable?): Boolean = stock !== fill || (fill != null && fill.alpha != applied)

    fun update(fill: Drawable?, strength: Int, reduction: Float) {
        if (stock !== fill || strength <= 0) restore()
        if (fill == null || strength <= 0) return
        if (fill.alpha != applied) original = fill.alpha
        val alpha = (original * (1f - reduction * strength.coerceAtMost(100) / 100f)).roundToInt()
        if (fill.alpha != alpha) fill.mutate().alpha = alpha
        stock = fill
        applied = alpha
    }

    fun restore() {
        val fill = stock
        if (fill != null && fill.alpha == applied && original != applied) fill.alpha = original
        stock = null
        applied = -1
    }
}
