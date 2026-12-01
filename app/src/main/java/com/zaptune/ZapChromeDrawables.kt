package com.zaptune

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Custom Canvas drawables matching the ZapTune dark-glass top navbar glow
 * and smoked-glass pill search bar glow from the reference UI while keeping
 * accents harmonized with ZapTune's default palette.
 */
object ZapChromeDrawables {

    @Volatile
    private var cachedBrandLogo: Bitmap? = null

    /**
     * Extracts the official ZapTune Z-lightning-music-note foreground mark
     * tightly cropped from ic_launcher_foreground so it renders pixel-exact
     * without adaptive-icon padding.
     */
    fun getTightBrandLogo(context: Context): Bitmap? {
        cachedBrandLogo?.let { if (!it.isRecycled) return it }
        val opts = BitmapFactory.Options().apply { inScaled = false }
        val raw = BitmapFactory.decodeResource(
            context.resources,
            R.mipmap.ic_launcher_foreground,
            opts
        ) ?: return null
        val w = raw.width
        val h = raw.height
        val pixels = IntArray(w * h)
        raw.getPixels(pixels, 0, w, 0, 0, w, h)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val alpha = (pixels[row + x] ushr 24) and 0xFF
                if (alpha > 12) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return raw
        val pad = 2
        val left = (minX - pad).coerceAtLeast(0)
        val top = (minY - pad).coerceAtLeast(0)
        val right = (maxX + pad + 1).coerceAtMost(w)
        val bottom = (maxY + pad + 1).coerceAtMost(h)
        val cropped = Bitmap.createBitmap(raw, left, top, right - left, bottom - top)
        if (cropped !== raw) raw.recycle()
        cachedBrandLogo = cropped
        return cropped
    }

    /**
     * Dark obsidian glass top nav bar with cool top-edge rim sheen, vibrant
     * orange bottom-right corner wrap glow, subtle bottom-left corner glow,
     * and crisp bottom-center specular light flare.
     */
    class TopBarGlowDrawable(private val density: Float) : Drawable() {

        private val rect = RectF()
        private val matrix = Matrix()

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * density
        }
        private val bottomRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }

        private fun dp(v: Float) = v * density

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            val w = b.width().toFloat()
            val h = b.height().toFloat()
            val inset = dp(1.2f)
            val radius = dp(18f).coerceAtMost(h * 0.45f)
            rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)

            // 1. Deep dark obsidian body
            fillPaint.shader = LinearGradient(
                rect.left, rect.top, rect.left, rect.bottom,
                intArrayOf(0xF7111521.toInt(), 0xF70A0D15.toInt(), 0xFA0C0F18.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, radius, radius, fillPaint)

            // 2. Clipped internal warm amber edge blooms matching reference navbar
            val save = canvas.save()
            val clipPath = android.graphics.Path().apply {
                addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clipPath)

            // Bottom-right corner orange bloom (signature glow in reference)
            val brRadius = (h * 0.92f).coerceAtLeast(dp(44f))
            glowPaint.shader = RadialGradient(
                rect.right - dp(2f), rect.bottom - dp(1f),
                brRadius,
                intArrayOf(0xD8FF7A18.toInt(), 0x66FF6810.toInt(), 0x18FF5510.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.34f, 0.68f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(rect.right - dp(2f), rect.bottom - dp(1f), brRadius, glowPaint)

            // Subtle bottom-left corner warm amber kiss
            val blRadius = (h * 0.62f).coerceAtLeast(dp(30f))
            glowPaint.shader = RadialGradient(
                rect.left + dp(4f), rect.bottom - dp(1f),
                blRadius,
                intArrayOf(0x55FF7A18.toInt(), 0x1AFF7A18.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(rect.left + dp(4f), rect.bottom - dp(1f), blRadius, glowPaint)

            // Wide bottom-center orange light wash
            val cx = rect.centerX()
            val centerGrad = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(0xB8FF9E44.toInt(), 0x58FF7A18.toInt(), 0x18FF7A18.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            matrix.reset()
            matrix.setScale(w * 0.34f, dp(16f))
            matrix.postTranslate(cx, rect.bottom)
            centerGrad.setLocalMatrix(matrix)
            glowPaint.shader = centerGrad
            canvas.drawRect(rect.left, rect.bottom - dp(20f), rect.right, rect.bottom, glowPaint)

            // White-hot pinpoint specular core at bottom-center
            val coreGrad = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(0xFFFFFFFF.toInt(), 0xCCFFB86C.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            matrix.reset()
            matrix.setScale(dp(46f), dp(3.2f))
            matrix.postTranslate(cx, rect.bottom - dp(0.6f))
            coreGrad.setLocalMatrix(matrix)
            glowPaint.shader = coreGrad
            canvas.drawRect(cx - dp(50f), rect.bottom - dp(5f), cx + dp(50f), rect.bottom, glowPaint)

            canvas.restoreToCount(save)

            // 3. Cool glass perimeter bevel stroke (top & sides)
            strokePaint.shader = LinearGradient(
                rect.left, rect.top, rect.left, rect.bottom,
                intArrayOf(0x4ADCE6F8.toInt(), 0x20DCE6F8.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, radius, radius, strokePaint)

            // 4. Warm orange-gold glowing bottom border + right corner rim
            val rimSave = canvas.save()
            canvas.clipRect(b.left.toFloat(), rect.top + h * 0.46f, b.right.toFloat(), b.bottom.toFloat())
            bottomRimPaint.shader = LinearGradient(
                rect.left, rect.bottom, rect.right, rect.bottom,
                intArrayOf(
                    0x88FF7A18.toInt(),
                    0xAAFF7A18.toInt(),
                    0xFFFFB266.toInt(),
                    0xFFFFFFFF.toInt(),
                    0xFFFFB266.toInt(),
                    0xDDFF7A18.toInt(),
                    0xFFFF8C1A.toInt()
                ),
                floatArrayOf(0f, 0.20f, 0.42f, 0.50f, 0.58f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, radius, radius, bottomRimPaint)
            canvas.restoreToCount(rimSave)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            glowPaint.alpha = alpha
            strokePaint.alpha = alpha
            bottomRimPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * Smoked-glass capsule search bar with subtle silver-white glass outline and
     * warm golden-orange centered top & bottom glow flares matching the reference.
     * Expects vertical padding (~10dp top & bottom) on the host container so the
     * outer aura spills smoothly over the dark cosmos backdrop.
     */
    class SearchPillGlowDrawable(
        private val density: Float,
        private val glowInsetYDp: Float = 10f
    ) : Drawable() {

        private val pillRect = RectF()
        private val matrix = Matrix()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.15f * density
        }
        private val warmRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.45f * density
        }

        private fun dp(v: Float) = v * density

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            val insetX = dp(1.5f)
            val insetY = dp(glowInsetYDp)
            pillRect.set(
                b.left + insetX,
                b.top + insetY,
                b.right - insetX,
                b.bottom - insetY
            )
            if (pillRect.height() <= 0f) return
            val radius = pillRect.height() * 0.5f
            val cx = pillRect.centerX()

            // 1. Soft top & bottom orange atmospheric flares spilling outside the pill
            fun drawFlare(cy: Float, rx: Float, ry: Float, centerAlpha: Int) {
                val grad = RadialGradient(
                    0f, 0f, 1f,
                    intArrayOf(
                        (centerAlpha shl 24) or 0x00FF9436,
                        ((centerAlpha / 3) shl 24) or 0x00FF7A18,
                        0x00FF7A18
                    ),
                    floatArrayOf(0f, 0.50f, 1f),
                    Shader.TileMode.CLAMP
                )
                matrix.reset()
                matrix.setScale(rx, ry)
                matrix.postTranslate(cx, cy)
                grad.setLocalMatrix(matrix)
                auraPaint.shader = grad
                canvas.drawRect(cx - rx, cy - ry, cx + rx, cy + ry, auraPaint)
            }
            drawFlare(pillRect.top, pillRect.width() * 0.28f, dp(11f), 0x70)
            drawFlare(pillRect.bottom, pillRect.width() * 0.32f, dp(12f), 0x80)

            // 2. Dark smoked translucent glass fill
            fillPaint.shader = LinearGradient(
                pillRect.left, pillRect.top, pillRect.left, pillRect.bottom,
                intArrayOf(0xBA12141E.toInt(), 0xCC10121B.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(pillRect, radius, radius, fillPaint)

            // 3. Crisp translucent silver-white glass outline
            rimPaint.color = 0x62E2E8F5
            canvas.drawRoundRect(pillRect, radius, radius, rimPaint)

            // 4. Centered warm amber-white specular highlight along top & bottom rims
            warmRimPaint.shader = LinearGradient(
                pillRect.left, pillRect.top, pillRect.right, pillRect.top,
                intArrayOf(
                    0x00FF7A18,
                    0x00FF7A18,
                    0xAAFF9A3E.toInt(),
                    0xFFFFE5C2.toInt(),
                    0xAAFF9A3E.toInt(),
                    0x00FF7A18,
                    0x00FF7A18
                ),
                floatArrayOf(0f, 0.24f, 0.42f, 0.50f, 0.58f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(pillRect, radius, radius, warmRimPaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            auraPaint.alpha = alpha
            rimPaint.alpha = alpha
            warmRimPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
