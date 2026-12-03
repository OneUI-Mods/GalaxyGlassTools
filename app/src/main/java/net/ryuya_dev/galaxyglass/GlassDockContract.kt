package net.ryuya_dev.galaxyglass

import android.graphics.Point
import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Native members used by the dock when other Home surfaces have a different contract. */
internal class GlassDockContract private constructor(
    val setup: Method,
    val iconCenter: Method,
    val iconStyle: Method,
    val itemSize: Method,
) {
    companion object {
        private const val CONTAINER = "com.honeyspace.ui.honeypots.hotseat.presentation.HotseatContainer"
        private const val MODEL = "com.honeyspace.ui.honeypots.hotseat.viewmodel.HotseatViewModel"
        private const val ICON = "com.honeyspace.ui.common.iconview.IconViewImpl"
        private const val STYLE = "com.honeyspace.sdk.source.entity.ItemStyle"

        fun bind(loader: ClassLoader): GlassDockContract {
            val container = loader.loadClass(CONTAINER).asSubclass(ViewGroup::class.java)
            val icon = loader.loadClass(ICON).asSubclass(View::class.java)
            val model = loader.loadClass(MODEL)
            val style = loader.loadClass(STYLE)
            return GlassDockContract(
                container.requireMethod("setup", Void.TYPE, model),
                icon.requireMethod("getCenterPosition", Point::class.java),
                icon.requireMethod("getItemStyle", style),
                style.requireMethod("getItemSize", Int::class.javaPrimitiveType!!),
            )
        }

        private fun Class<*>.requireMethod(name: String, returns: Class<*>, vararg params: Class<*>): Method =
            getDeclaredMethod(name, *params).also {
                check(it.returnType == returns && Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers))
            }
    }
}
