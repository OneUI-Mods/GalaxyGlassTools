package net.ryuya_dev.galaxyglass

import android.graphics.Path
import net.ryuya_dev.galaxyglass.compat.DexSymbols

/** 右から左への表示やアニメーション中の寸法も含め、Samsung のクリップと同じ角丸を取得する。 */
internal class GlassQuickOutline(private val loader: ClassLoader) {
    private fun resolve(name: String) = DexSymbols.findClass(name, false, loader)

    private val shape = resolve("androidx.compose.ui.graphics.Shape")
    private val direction = resolve("androidx.compose.ui.unit.LayoutDirection")
    private val density = resolve("androidx.compose.ui.unit.Density")
    private val createOutline = shape.getMethod("createOutline-Pq9zytI", Long::class.javaPrimitiveType, direction, density)
    private val rounded = resolve("androidx.compose.ui.graphics.Outline\$Rounded")
    private val roundRect = rounded.getField("roundRect")
    private val radiusFields = listOf("topLeft", "topRight", "bottomRight", "bottomLeft").map {
        roundRect.type.getField(it + "CornerRadius")
    }
    private val bounds = listOf("left", "top", "right", "bottom").map(roundRect.type::getField)

    data class Geometry(val left: Float, val top: Float, val right: Float, val bottom: Float, val radii: FloatArray) {
        val path by lazy(LazyThreadSafetyMode.NONE) {
            Path().apply { addRoundRect(left, top, right, bottom, radii, Path.Direction.CW) }
        }
    }

    fun read(nativeShape: Any, size: Long, layoutDirection: Any, drawScope: Any): Geometry? {
        val outline = createOutline.invoke(nativeShape, size, layoutDirection, drawScope)
        if (!rounded.isInstance(outline)) return null
        val rect = roundRect.get(outline)
        val radii = FloatArray(8)
        for (index in radiusFields.indices) {
            val pair = radiusFields[index].getLong(rect)
            radii[2 * index] = Float.fromBits((pair ushr 32).toInt())
            radii[2 * index + 1] = Float.fromBits(pair.toInt())
        }
        return Geometry(bounds[0].getFloat(rect), bounds[1].getFloat(rect), bounds[2].getFloat(rect), bounds[3].getFloat(rect), radii)
    }
}
