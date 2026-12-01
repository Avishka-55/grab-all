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
            strokeWidth = 1.35f * density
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

            // Subtle bottom-center orange light wash (softened)
            val cx = rect.centerX()
            val centerGrad = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(0x66FF9638, 0x30FF7A18, 0x0EFF7A18, 0x00FF7A18),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            matrix.reset()
            matrix.setScale(w * 0.32f, dp(14f))
            matrix.postTranslate(cx, rect.bottom)
            centerGrad.setLocalMatrix(matrix)
            glowPaint.shader = centerGrad
            canvas.drawRect(rect.left, rect.bottom - dp(18f), rect.right, rect.bottom, glowPaint)

            // Softened center specular glint at bottom-center
            val coreGrad = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(0xB8FFD8B0.toInt(), 0x62FF9A44, 0x00FF7A18),
                floatArrayOf(0f, 0.44f, 1f),
                Shader.TileMode.CLAMP
            )
            matrix.reset()
            matrix.setScale(dp(44f), dp(2.6f))
            matrix.postTranslate(cx, rect.bottom - dp(0.7f))
            coreGrad.setLocalMatrix(matrix)
            glowPaint.shader = coreGrad
            canvas.drawRect(cx - dp(48f), rect.bottom - dp(5f), cx + dp(48f), rect.bottom, glowPaint)

            canvas.restoreToCount(save)

            // 3. Soft glowing orange bottom rim ONLY along bottom-left curve -> bottom -> bottom-right curve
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
                    0x44FF7A18,
                    0x72FF7A18,
                    0xB0FFA654.toInt(),
                    0xD4FFE0BE.toInt(),
                    0xB0FFA654.toInt(),
                    0x96FF7A18.toInt(),
                    0xC4FF8C1A.toInt()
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
            strokeWidth = 1.2f * density
        }
        private val warmRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.3f * density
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
            drawFlare(pillRect.top, pillRect.width() * 0.28f, dp(10f), 0x44)
            drawFlare(pillRect.bottom, pillRect.width() * 0.30f, dp(11f), 0x4E)

            // 2. Dark smoked translucent glass fill with subtle top inner sheen
            fillPaint.shader = LinearGradient(
                pillRect.left, pillRect.top, pillRect.left, pillRect.bottom,
                intArrayOf(0xCC171A28.toInt(), 0xD811131E.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(pillRect, radius, radius, fillPaint)

            // 3. Crisp translucent silver-white glass outline
            rimPaint.color = 0x5CE6ECF8
            canvas.drawRoundRect(pillRect, radius, radius, rimPaint)

            // 4. Subtle warm amber specular highlight along top & bottom middle edges
            warmRimPaint.shader = LinearGradient(
                pillRect.left, pillRect.top, pillRect.right, pillRect.top,
                intArrayOf(
                    0x00FF7A18,
                    0x10FF7A18,
                    0x62FF983C,
                    0x94FFE0BA.toInt(),
                    0x62FF983C,
                    0x10FF7A18,
                    0x00FF7A18
                ),
                floatArrayOf(0f, 0.22f, 0.42f, 0.50f, 0.58f, 0.78f, 1f),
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

    /**
     * Minimalist Option 1 — Ambient Mesh Spotlight backdrop:
     * Deep ZapTune matte dark base (#10101A -> #0E0E16) with silky, low-opacity
     * ambient aurora gradients: warm tangerine (#FF7A18) softly illuminating the
     * search bar area, plus subtle magenta-pink (#FF3D77) and midnight-indigo
     * atmospheric corner blooms that scale cleanly on every phone aspect ratio.
     */
    class AmbientMeshBackdropDrawable : Drawable() {

        var focusYPx: Float = -1f
            set(value) {
                if (field != value) {
                    field = value
                    invalidateSelf()
                }
            }

        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val matrix = Matrix()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return

            // 1. Deep ZapTune dark vertical base
            basePaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0xFF12121E.toInt(), 0xFF10101A.toInt(), 0xFF0D0D15.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(b, basePaint)

            val focusY = if (focusYPx > 0f) focusYPx else h * 0.44f

            fun drawAura(cx: Float, cy: Float, rx: Float, ry: Float, colors: IntArray, stops: FloatArray) {
                val grad = RadialGradient(0f, 0f, 1f, colors, stops, Shader.TileMode.CLAMP)
                matrix.reset()
                matrix.setScale(rx, ry)
                matrix.postTranslate(cx, cy)
                grad.setLocalMatrix(matrix)
                orbPaint.shader = grad
                canvas.drawRect(cx - rx, cy - ry, cx + rx, cy + ry, orbPaint)
            }

            // 2. Subtle cool indigo-violet upper-left atmospheric wash
            drawAura(
                cx = w * 0.16f,
                cy = h * 0.22f,
                rx = w * 0.72f,
                ry = h * 0.30f,
                colors = intArrayOf(0x1E5E48FF, 0x0A3C2E99, 0x0012121C),
                stops = floatArrayOf(0f, 0.52f, 1f)
            )

            // 3. Primary warm orange ambient spotlight gently behind the search bar
            drawAura(
                cx = w * 0.50f,
                cy = focusY,
                rx = w * 0.78f,
                ry = h * 0.26f,
                colors = intArrayOf(0x28FF7A18, 0x12FF6820, 0x04FF7A18, 0x00FF7A18),
                stops = floatArrayOf(0f, 0.42f, 0.74f, 1f)
            )

            // 4. Soft ZapTune magenta-pink aurora drifting near upper-right
            drawAura(
                cx = w * 0.88f,
                cy = focusY - h * 0.14f,
                rx = w * 0.62f,
                ry = h * 0.25f,
                colors = intArrayOf(0x1DFF3D77, 0x0AFF3D77, 0x00FF3D77),
                stops = floatArrayOf(0f, 0.50f, 1f)
            )

            // 5. Whisper-soft warm magenta-orange bottom corner mist behind Quick Sites
            drawAura(
                cx = w * 0.22f,
                cy = h * 0.88f,
                rx = w * 0.68f,
                ry = h * 0.26f,
                colors = intArrayOf(0x18FF3D77, 0x09FF7A18, 0x0012121C),
                stops = floatArrayOf(0f, 0.55f, 1f)
            )
        }

        override fun setAlpha(alpha: Int) {
            basePaint.alpha = alpha
            orbPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            basePaint.colorFilter = colorFilter
            orbPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }
}
