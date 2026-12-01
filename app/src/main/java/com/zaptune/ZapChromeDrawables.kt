package com.zaptune

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Custom Canvas drawables matching the ZapTune flush dark-glass top navbar
 * (square top corners, 32dp bottom corners, orange bottom-right & center glow)
 * and eye-catching smoked-glass pill search bar glow.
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
     * Full-bleed flush dark obsidian top nav bar:
     * - Top-left and top-right corners = 0dp (square, zero top gap or top border)
     * - Bottom-left and bottom-right corners = 32dp (matching main's header_gradient)
     * - Vibrant orange bottom-right corner wrap bloom, subtle bottom-left warmth,
     *   and bright white-orange bottom-center specular light flare.
     */
    class TopBarGlowDrawable(private val density: Float) : Drawable() {

        private val rect = RectF()
        private val strokeRect = RectF()
        private val clipPath = Path()
        private val bottomArcPath = Path()
        private val matrix = Matrix()

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val bottomRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
            strokeCap = Paint.Cap.ROUND
        }

        private fun dp(v: Float) = v * density

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            val w = b.width().toFloat()
            val h = b.height().toFloat()
            val bottomRadius = dp(32f).coerceAtMost(h * 0.55f)
            val radii = floatArrayOf(
                0f, 0f,
                0f, 0f,
                bottomRadius, bottomRadius,
                bottomRadius, bottomRadius
            )

            rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
            clipPath.reset()
            clipPath.addRoundRect(rect, radii, Path.Direction.CW)

            // 1. Elevated Midnight Indigo body (Option A, matching ZapTune zaptune_card #1E1E2E)
            //    clearly distinct from the pitch-black #05070D cosmos sky below
            fillPaint.shader = LinearGradient(
                rect.left, rect.top, rect.left, rect.bottom,
                intArrayOf(0xFF232338.toInt(), 0xFF1D1D2F.toInt(), 0xFF171726.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(clipPath, fillPaint)

            // 2. Clipped internal warm orange edge blooms matching reference navbar
            val save = canvas.save()
            canvas.clipPath(clipPath)

            // Bottom-right corner orange bloom (refined intensity over midnight indigo)
            val brRadius = (h * 0.92f).coerceAtLeast(dp(58f))
            glowPaint.shader = RadialGradient(
                rect.right - dp(2f), rect.bottom - dp(2f),
                brRadius,
                intArrayOf(0xC8FF7A18.toInt(), 0x58FF6810.toInt(), 0x16FF5510.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.34f, 0.68f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(rect.right - dp(2f), rect.bottom - dp(2f), brRadius, glowPaint)

            // Subtle bottom-left corner warm amber kiss
            val blRadius = (h * 0.65f).coerceAtLeast(dp(42f))
            glowPaint.shader = RadialGradient(
                rect.left + dp(4f), rect.bottom - dp(2f),
                blRadius,
                intArrayOf(0x55FF7A18.toInt(), 0x1AFF7A18.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(rect.left + dp(4f), rect.bottom - dp(2f), blRadius, glowPaint)

            // Wide bottom-center orange light wash
            val cx = rect.centerX()
            val centerGrad = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(0xC4FF9E44.toInt(), 0x62FF7A18.toInt(), 0x1CFF7A18.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            matrix.reset()
            matrix.setScale(w * 0.36f, dp(18f))
            matrix.postTranslate(cx, rect.bottom)
            centerGrad.setLocalMatrix(matrix)
            glowPaint.shader = centerGrad
            canvas.drawRect(rect.left, rect.bottom - dp(24f), rect.right, rect.bottom, glowPaint)

            // White-hot pinpoint specular core at bottom-center
            val coreGrad = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(0xFFFFFFFF.toInt(), 0xD8FFB86C.toInt(), 0x00FF7A18),
                floatArrayOf(0f, 0.44f, 1f),
                Shader.TileMode.CLAMP
            )
            matrix.reset()
            matrix.setScale(dp(56f), dp(3.6f))
            matrix.postTranslate(cx, rect.bottom - dp(0.8f))
            coreGrad.setLocalMatrix(matrix)
            glowPaint.shader = coreGrad
            canvas.drawRect(cx - dp(60f), rect.bottom - dp(6f), cx + dp(60f), rect.bottom, glowPaint)

            canvas.restoreToCount(save)

            // 3. Glowing orange bottom rim ONLY along bottom-left curve -> bottom -> bottom-right curve (no top border!)
            val halfStroke = bottomRimPaint.strokeWidth * 0.5f
            val r = (bottomRadius - halfStroke).coerceAtLeast(1f)
            strokeRect.set(
                rect.left + halfStroke,
                rect.top,
                rect.right - halfStroke,
                rect.bottom - halfStroke
            )
            bottomArcPath.reset()
            // Start slightly above bottom-left curve, sweep around left arc, straight across bottom, up right arc
            bottomArcPath.moveTo(strokeRect.left, strokeRect.bottom - r - dp(6f))
            bottomArcPath.lineTo(strokeRect.left, strokeRect.bottom - r)
            bottomArcPath.arcTo(
                RectF(strokeRect.left, strokeRect.bottom - 2f * r, strokeRect.left + 2f * r, strokeRect.bottom),
                180f, -90f, false
            )
            bottomArcPath.lineTo(strokeRect.right - r, strokeRect.bottom)
            bottomArcPath.arcTo(
                RectF(strokeRect.right - 2f * r, strokeRect.bottom - 2f * r, strokeRect.right, strokeRect.bottom),
                90f, -90f, false
            )
            bottomArcPath.lineTo(strokeRect.right, strokeRect.bottom - r - dp(8f))

            bottomRimPaint.shader = LinearGradient(
                strokeRect.left, strokeRect.bottom, strokeRect.right, strokeRect.bottom,
                intArrayOf(
                    0x66FF7A18,
                    0xAAFF7A18.toInt(),
                    0xFFFFB266.toInt(),
                    0xFFFFFFFF.toInt(),
                    0xFFFFB266.toInt(),
                    0xE0FF7A18.toInt(),
                    0xFFFF8C1A.toInt()
                ),
                floatArrayOf(0f, 0.18f, 0.42f, 0.50f, 0.58f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(bottomArcPath, bottomRimPaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            glowPaint.alpha = alpha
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
     * Eye-catching smoked-glass capsule search bar with crisp translucent glass
     * outline and rich golden-orange top & bottom glow flares.
     */
    class SearchPillGlowDrawable(
        private val density: Float,
        private val glowInsetYDp: Float = 12f
    ) : Drawable() {

        private val pillRect = RectF()
        private val matrix = Matrix()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.3f * density
        }
        private val warmRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.75f * density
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

            // 1. Richer top & bottom orange atmospheric glow spilling softly into space
            fun drawFlare(cy: Float, rx: Float, ry: Float, centerAlpha: Int) {
                val grad = RadialGradient(
                    0f, 0f, 1f,
                    intArrayOf(
                        (centerAlpha shl 24) or 0x00FF9638,
                        ((centerAlpha * 2 / 5) shl 24) or 0x00FF7A18,
                        0x00FF7A18
                    ),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                matrix.reset()
                matrix.setScale(rx, ry)
                matrix.postTranslate(cx, cy)
                grad.setLocalMatrix(matrix)
                auraPaint.shader = grad
                canvas.drawRect(cx - rx, cy - ry, cx + rx, cy + ry, auraPaint)
            }
            drawFlare(pillRect.top, pillRect.width() * 0.34f, dp(13f), 0x90)
            drawFlare(pillRect.bottom, pillRect.width() * 0.38f, dp(14f), 0xA0)

            // 2. Dark smoked translucent glass fill with subtle top inner sheen
            fillPaint.shader = LinearGradient(
                pillRect.left, pillRect.top, pillRect.left, pillRect.bottom,
                intArrayOf(0xCC171A28.toInt(), 0xD811131E.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(pillRect, radius, radius, fillPaint)

            // 3. Crisp translucent silver-white glass outline
            rimPaint.color = 0x7AE6ECF8
            canvas.drawRoundRect(pillRect, radius, radius, rimPaint)

            // 4. Centered warm amber-white specular highlight along top & bottom rims
            warmRimPaint.shader = LinearGradient(
                pillRect.left, pillRect.top, pillRect.right, pillRect.top,
                intArrayOf(
                    0x00FF7A18,
                    0x22FF7A18,
                    0xCCFF9D42.toInt(),
                    0xFFFFEED4.toInt(),
                    0xCCFF9D42.toInt(),
                    0x22FF7A18,
                    0x00FF7A18
                ),
                floatArrayOf(0f, 0.18f, 0.40f, 0.50f, 0.60f, 0.82f, 1f),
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
