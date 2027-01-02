package net.ryuya_dev.galaxyglass

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.util.Log
import kotlin.math.min

internal data class GlassAppearance(
    val quick: Boolean = false,
    val notifications: Boolean = false,
    val home: Boolean = false,
    val strength: Int = 60,
    val tint: Int = DEFAULT_TINT,
    val volume: Boolean = false,
    val volumeTheme: Int = 0,
    val systemSurfaces: Boolean = false,
    val lockScreen: Boolean = false,
) {
    fun stateForReload() = Bundle().apply {
        putBoolean(QUICK, quick)
        putBoolean(NOTIFICATIONS, notifications)
        putBoolean(HOME, home)
        putInt(STRENGTH, strength)
        putInt(TINT, tint)
        putBoolean(VOLUME, volume)
        putInt("volume", volumeTheme)
        putBoolean(SYSTEM_SURFACES, systemSurfaces)
        putBoolean(LOCK_SCREEN, lockScreen)
    }

    companion object {
        const val QUICK = "glass_quick"
        const val NOTIFICATIONS = "glass_notifications"
        const val VOLUME = "glass_volume"
        const val HOME = "glass_home"
        const val SYSTEM_SURFACES = "glass_system_surfaces"
        const val LOCK_SCREEN = "glass_lock_screen"
        const val STRENGTH = "glass_strength"
        const val TINT = "glass_tint"
        const val DEFAULT_STRENGTH = 60
        const val DEFAULT_TINT = 50

        fun read(config: Bundle) = GlassAppearance(
            quick = config.getBoolean(QUICK),
            notifications = config.getBoolean(NOTIFICATIONS),
            home = config.getBoolean(HOME),
            strength = config.getInt(STRENGTH, DEFAULT_STRENGTH),
            tint = config.getInt(TINT, DEFAULT_TINT),
            volume = config.getBoolean(VOLUME),
            volumeTheme = config.getInt("volume"),
            systemSurfaces = config.getBoolean(SYSTEM_SURFACES),
            lockScreen = config.getBoolean(LOCK_SCREEN, config.getBoolean(SYSTEM_SURFACES)),
        )

        // UIKit の正規化値は 20 分の 1 単位に丸める。
        fun tintPercent(value: Int): Int = ((value.coerceIn(0, 100) + 2) / 5) * 5

        fun lockScreenEnabled(prefs: SharedPreferences) =
            prefs.getBoolean(LOCK_SCREEN, prefs.getBoolean(SYSTEM_SURFACES, false))
    }
}

/** プレビューと三つのホストで共用する輪郭と表面の照明。 */
internal class GlassMaterial(private val density: Float) {
    enum class Profile {
        STANDARD, QUICK_CONTROL, QUICK_GROUP, QUICK_SLIDER, NOTIFICATION, VOLUME, SYSTEM_SURFACE, POWER_ACTION,
        APP_CHROME, PRIVACY_PANEL, PIP_CONTROL,
    }

    companion object {
        /** 幅・高さ・強度・夜間・着色・種類に順に 16・16・7・1・7・4 ビットを割り当てる。 */
        internal fun packLightingKey(
            width: Int, height: Int, strength: Int, dark: Boolean, tint: Int, profile: Profile,
        ): Long {
            if (width !in 0..0xffff || height !in 0..0xffff || strength !in 0..0x7f ||
                tint !in 0..0x7f || profile.ordinal !in 0..0xf) return -1L
            return width.toLong() or (height.toLong() shl 16) or (strength.toLong() shl 32) or
                (if (dark) 1L shl 39 else 0L) or (tint.toLong() shl 40) or (profile.ordinal.toLong() shl 47)
        }
    }

    var tint: Int = GlassAppearance.DEFAULT_TINT
    val tintFactor: Float
        get() = tintFactor(tint)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val reflectionTransform = Matrix()
    private val reflection = RadialGradient(
        0f, 0f, 1f, intArrayOf(0xc9ffffff.toInt(), 0x5fd9efff, 0x00ffffff),
        floatArrayOf(0f, 0.43f, 1f), Shader.TileMode.CLAMP,
    )
    private val outline = Path()
    private val corners = FloatArray(8)
    private var cachedOutlineValid = false
    private var cachedOutlineWidth = 0f
    private var cachedOutlineHeight = 0f
    private var cachedOutlineInset = 0f
    private val cachedOutlineCorners = FloatArray(8)
    private val contourTransform = Matrix()
    private val surfaceLighting by lazy {
        if (Build.VERSION.SDK_INT < 33) null else runCatching { GlassSurfaceLighting(density) }
            .onFailure { Log.w("GalaxyGlassTools", "Glass bevel unavailable", it) }.getOrNull()
    }
    private var lightingGeneration = -1L
    private val fastKeys = LongArray(16)
    private val fastValues = arrayOfNulls<GlassGradients>(16)
    private var fastCount = 0
    private val fallbackGradients = object : LinkedHashMap<Lighting, GlassGradients>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Lighting, GlassGradients>?,
        ) = size > 16
    }

    private data class Lighting(
        val height: Int,
        val width: Int,
        val strength: Int,
        val dark: Boolean,
        val tint: Int,
        val profile: Profile,
    )

    /** 直近の項目を先頭に置き、満杯のときだけ末尾を押し出す。 */
    private inline fun fastGradient(key: Long, create: () -> GlassGradients): GlassGradients {
        var index = 0
        while (index < fastCount && fastKeys[index] != key) index++
        val value = if (index < fastCount) {
            val cached = checkNotNull(fastValues[index])
            if (index == 0) return cached
            cached
        } else {
            val created = create()
            if (fastCount < fastKeys.size) fastCount++ else index--
            created
        }
        if (index > 0) {
            fastKeys.copyInto(fastKeys, 1, 0, index)
            fastValues.copyInto(fastValues, 1, 0, index)
        }
        fastKeys[0] = key
        fastValues[0] = value
        return value
    }

    private fun matchesOutline(width: Float, height: Float, inset: Float): Boolean {
        if (!cachedOutlineValid || cachedOutlineWidth != width || cachedOutlineHeight != height ||
            cachedOutlineInset != inset) return false
        for (index in corners.indices) {
            if (cachedOutlineCorners[index] != corners[index]) return false
        }
        return true
    }

    fun draw(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        topRadius: Float,
        bottomRadius: Float,
        strength: Int,
        dark: Boolean,
        fill: Boolean = true,
        glint: GlassGlint? = null,
        contour: Path? = null,
        profile: Profile = Profile.STANDARD,
    ) {
        val radiusLimit = min(right - left, bottom - top) * 0.5f
        if (radiusLimit <= 0f) return
        for (index in corners.indices) corners[index] = if (index < 4) topRadius else bottomRadius
        drawSurface(canvas, left, top, right, bottom, corners, strength, dark,
            fill, rim = true, glint = glint, contour = contour, profile = profile)
    }

    fun drawSurface(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radii: FloatArray,
        strength: Int,
        dark: Boolean,
        fill: Boolean,
        rim: Boolean,
        glint: GlassGlint? = null,
        opacity: Float = 1f,
        profile: Profile = Profile.STANDARD,
        contour: Path? = null,
    ): Boolean {
        val width = right - left
        val height = bottom - top
        if (width < 6f * density || height < 6f * density || strength <= 0 || opacity <= 0f ||
            canvas.quickReject(left, top, right, bottom)) return false
        val w = width.toInt()
        val h = height.toInt()
        val clampedStrength = strength.coerceIn(0, 100)
        val currentTint = tint
        val packed = packLightingKey(w, h, clampedStrength, dark, currentTint, profile)
        val code = GlassLightingRuntime.capture()
        if (lightingGeneration != code.generation) {
            lightingGeneration = code.generation
            fastCount = 0
            fastValues.fill(null)
            fallbackGradients.clear()
        }
        val finish = if (packed >= 0L) {
            fastGradient(packed) {
                GlassLightingRuntime.gradients(code, w, h, clampedStrength, dark, currentTint, profile)
            }
        } else {
            val lighting = Lighting(h, w, clampedStrength, dark, currentTint, profile)
            fallbackGradients.getOrPut(lighting) {
                GlassLightingRuntime.gradients(code, w, h, clampedStrength, dark, currentTint, profile)
            }
        }
        // クリップのすぐ内側に標準の角の曲線に沿って一本の線を描く。
        val lineWidth = (0.54f + strength * 0.0032f) * density
        val inset = lineWidth * 0.64f
        if (contour != null) {
            cachedOutlineValid = false
            // 呼び出し側から正規化座標で標準の輪郭を受け取る。
            contourTransform.setScale(width - 2f * inset, height - 2f * inset)
            contourTransform.postTranslate(inset, inset)
            outline.set(contour)
            outline.transform(contourTransform)
        } else {
            val radiusLimit = min(width, height) * 0.5f
            for (index in corners.indices) {
                corners[index] = (radii[index].coerceIn(0f, radiusLimit) - inset).coerceAtLeast(0f)
            }
            // draw() からは同じ配列が渡されるため、全要素の補正を終えてから比較する。
            if (!matchesOutline(width, height, inset)) {
                cachedOutlineValid = false
                rect.set(inset, inset, width - inset, height - inset)
                outline.rewind()
                outline.addRoundRect(rect, corners, Path.Direction.CW)
                cachedOutlineWidth = width
                cachedOutlineHeight = height
                cachedOutlineInset = inset
                corners.copyInto(cachedOutlineCorners)
                cachedOutlineValid = true
            }
        }
        val save = canvas.save()
        try {
            canvas.translate(left, top)
            if (canvas.quickReject(outline)) return false
            paint.alpha = (255 * opacity).toInt().coerceIn(0, 255)
            if (fill) {
                paint.style = Paint.Style.FILL
                paint.shader = finish.body
                canvas.drawPath(outline, paint)
            }
            if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated &&
                (profile == Profile.SYSTEM_SURFACE || profile == Profile.POWER_ACTION)) {
                surfaceLighting?.draw(canvas, outline, width, height, radii, strength, dark,
                    icon = profile == Profile.POWER_ACTION, opacity = opacity)
            }
            if (rim) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = lineWidth
                paint.shader = finish.edge
                canvas.drawPath(outline, paint)
                if (glint != null && glint.amount > 0f) {
                    val x = width * (0.08f + 0.84f * glint.x)
                    val y = if (glint.y < 0.60f) 0f else height
                    reflectionTransform.setScale(width * 0.39f, height * 0.65f)
                    reflectionTransform.postTranslate(x, y)
                    reflection.setLocalMatrix(reflectionTransform)
                    paint.shader = reflection
                    paint.alpha = (opacity * glint.amount * (44 + strength * 0.66f)).toInt().coerceIn(0, 255)
                    canvas.drawPath(outline, paint)
                }
            }
        } finally {
            paint.alpha = 255
            canvas.restoreToCount(save)
        }
        return true
    }

    private fun tintFactor(value: Int): Float = 0.35f + 1.3f * value / 100f
}
