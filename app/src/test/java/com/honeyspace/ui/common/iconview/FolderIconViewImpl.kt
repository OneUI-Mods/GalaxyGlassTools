package com.honeyspace.ui.common.iconview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.View

/** 実際のフック登録から遅延プレビューまで通すため、照合対象の公開契約だけを用意する。 */
internal open class IconViewImpl(context: Context) : View(context) {
    enum class Ancestor { HOME }
    fun getAncestorTypeForAnim() = Ancestor.HOME
    override fun onDraw(canvas: Canvas) = Unit
}

internal class FolderIconViewImpl(context: Context) : IconViewImpl(context) {
    fun getCreateIconBitmap(): () -> Bitmap? = { null }
}

@Suppress("UNUSED_PARAMETER")
internal class FolderIconSupplier {
    fun get(): Drawable? = null
    fun getIconWithBg(): Drawable? = null
    fun getDrawOnlyIcon() = false
    fun getLocked() = false
    fun createIconBitmap(icons: List<Any>, width: Int, height: Int): Bitmap? = null
    fun updateIconWithBg(bitmap: Bitmap, icons: List<Any>, size: Int) = Unit
}
