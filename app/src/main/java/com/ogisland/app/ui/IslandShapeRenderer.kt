package com.ogisland.app.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import com.ogisland.app.core.BorderStyle
import com.ogisland.app.core.ExpansionStyle
import com.ogisland.app.core.GlassFinish
import com.ogisland.app.core.IslandConfig
import com.ogisland.app.model.IslandActivity
import kotlin.math.min

/** Reusable path-based shape, glass, glow, and border renderer for the camera island. */
class IslandShapeRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val shapePath = Path()
    private val leftFacetPath = Path()
    private val centerFacetPath = Path()
    private val energyPath = Path()
    private val pathMeasure = PathMeasure()
    private val runnerPosition = FloatArray(2)
    private val cornerRadii = FloatArray(8)
    private val reusableRect = RectF()

    /** Builds the morphing asymmetric contour from the same configuration used by live and Studio. */
    fun shapePath(
        bounds: RectF,
        radius: Float,
        cameraBounds: RectF?,
        config: IslandConfig,
        morph: Float,
        densityScale: Float,
    ): Path {
        shapePath.reset()
        val maxRadius = min(bounds.width(), bounds.height()) / 2f
        val progress = morph.coerceIn(0f, 1f)
        val base = radius.coerceIn(0f, maxRadius)
        val cameraBias = cameraBounds?.let {
            ((it.centerX() - bounds.centerX()) / bounds.width().coerceAtLeast(1f)).coerceIn(-0.45f, 0.45f)
        } ?: 0f
        val styleBias = when (config.expansionStyle) {
            ExpansionStyle.MAGNETIC_EXPANSION -> 0.16f
            ExpansionStyle.ELASTIC_STRETCH, ExpansionStyle.SPRING_MORPH -> 0.12f
            ExpansionStyle.GLASS_FOLDING -> 0.2f
            ExpansionStyle.PIXEL_FORMATION -> 0.08f
            ExpansionStyle.RIPPLE_EXPANSION -> 0.14f
            ExpansionStyle.LIQUID_MORPH -> 0.1f
        }
        val cameraAsymmetry = base * cameraBias * (0.12f + styleBias * progress)
        val transition = kotlin.math.sin(progress * Math.PI.toFloat()) * densityScale
        val verticalFold = if (config.expansionStyle == ExpansionStyle.GLASS_FOLDING) transition * 2.2f else 0f
        val horizontalStretch = if (
            config.expansionStyle == ExpansionStyle.ELASTIC_STRETCH ||
            config.expansionStyle == ExpansionStyle.SPRING_MORPH
        ) transition * 1.4f else 0f

        cornerRadii[0] = (base + cameraAsymmetry + horizontalStretch).coerceIn(0f, maxRadius)
        cornerRadii[1] = (base + cameraAsymmetry + verticalFold).coerceIn(0f, maxRadius)
        cornerRadii[2] = (base - cameraAsymmetry - horizontalStretch * 0.55f).coerceIn(0f, maxRadius)
        cornerRadii[3] = (base - cameraAsymmetry + verticalFold * 0.45f).coerceIn(0f, maxRadius)
        cornerRadii[4] = (base - cameraAsymmetry * 0.45f + horizontalStretch * 0.35f).coerceIn(0f, maxRadius)
        cornerRadii[5] = (base - cameraAsymmetry * 0.45f - verticalFold * 0.35f).coerceIn(0f, maxRadius)
        cornerRadii[6] = (base + cameraAsymmetry * 0.45f - horizontalStretch * 0.3f).coerceIn(0f, maxRadius)
        cornerRadii[7] = (base + cameraAsymmetry * 0.45f + verticalFold * 0.25f).coerceIn(0f, maxRadius)
        shapePath.addRoundRect(bounds, cornerRadii, Path.Direction.CW)
        return shapePath
    }

    fun drawBackground(
        canvas: Canvas,
        bounds: RectF,
        contour: Path,
        radius: Float,
        activity: IslandActivity?,
        config: IslandConfig,
        densityScale: Float,
        phase: Float,
    ) {
        val activityColor = activity?.let { blend(config.primaryColor, it.kind.accent, 0.12f) }
        val base = activityColor ?: config.theme.surface
        val alpha = (config.transparency * 255f).toInt().coerceIn(90, 255)
        val dark = if (config.glassFinish == GlassFinish.SMOKED) blend(base, Color.BLACK, 0.42f) else base
        val topColor = withAlpha(blend(dark, Color.WHITE, if (config.glassFinish == GlassFinish.SMOKED) 0.025f else 0.07f), alpha)
        val bottomColor = withAlpha(blend(dark, Color.BLACK, if (config.glassFinish == GlassFinish.SMOKED) 0.48f else 0.28f), alpha)
        paint.style = Paint.Style.FILL
        paint.shader = when (config.glassFinish) {
            GlassFinish.IRIDESCENT -> LinearGradient(
                bounds.left, bounds.top, bounds.right, bounds.bottom,
                intArrayOf(topColor, withAlpha(config.primaryColor, alpha), withAlpha(config.secondaryColor, alpha), bottomColor),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
            else -> LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom, topColor, bottomColor, Shader.TileMode.CLAMP)
        }
        canvas.drawPath(contour, paint)
        paint.shader = null

        val save = canvas.save()
        canvas.clipPath(contour)
        when (config.glassFinish) {
            GlassFinish.FROSTED -> {
                paint.shader = LinearGradient(
                    bounds.left, bounds.top, bounds.left, bounds.top + bounds.height() * 0.54f,
                    intArrayOf(withAlpha(Color.WHITE, (34 * config.glowIntensity).toInt()), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
                )
                canvas.drawRect(bounds, paint)
                paint.shader = null
                paint.color = withAlpha(Color.WHITE, (15 + 24 * config.glowIntensity).toInt())
                reusableRect.set(
                    bounds.left + radius * 0.72f,
                    bounds.top + dp(2f, densityScale),
                    bounds.right - radius * 0.72f,
                    bounds.top + dp(4f, densityScale),
                )
                canvas.drawRoundRect(reusableRect, dp(2f, densityScale), dp(2f, densityScale), paint)
            }
            GlassFinish.IRIDESCENT -> {
                paint.shader = LinearGradient(
                    bounds.left, bounds.top, bounds.right, bounds.bottom,
                    intArrayOf(
                        withAlpha(Color.WHITE, (24 * config.glowIntensity).toInt()),
                        withAlpha(config.glowColor, (52 * config.glowIntensity).toInt()),
                        withAlpha(config.secondaryColor, (34 * config.glowIntensity).toInt()),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.38f, 0.72f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(bounds, paint)
                paint.shader = null
                paint.color = withAlpha(Color.WHITE, (30 * config.glowIntensity).toInt())
                reusableRect.set(
                    bounds.left + radius * 0.8f,
                    bounds.top + dp(2f, densityScale),
                    bounds.right - radius * 0.8f,
                    bounds.top + dp(3.5f, densityScale),
                )
                canvas.drawRoundRect(reusableRect, dp(2f, densityScale), dp(2f, densityScale), paint)
            }
            GlassFinish.LIQUID -> {
                val highlightX = bounds.left + bounds.width() * (0.18f + 0.64f * phase)
                paint.shader = RadialGradient(
                    highlightX,
                    bounds.top + bounds.height() * 0.28f,
                    bounds.width() * 0.8f,
                    intArrayOf(
                        withAlpha(Color.WHITE, (70 * config.glowIntensity).toInt()),
                        withAlpha(config.glowColor, (45 * config.glowIntensity).toInt()),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.34f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(bounds, paint)
                paint.shader = null
                val streakLeft = highlightX - bounds.width() * 0.15f
                paint.shader = LinearGradient(
                    streakLeft, bounds.top, streakLeft + bounds.width() * 0.3f, bounds.top,
                    intArrayOf(Color.TRANSPARENT, withAlpha(Color.WHITE, (42 * config.glowIntensity).toInt()), Color.TRANSPARENT),
                    null,
                    Shader.TileMode.CLAMP,
                )
                reusableRect.set(bounds.left, bounds.top + dp(2f, densityScale), bounds.right, bounds.top + dp(4f, densityScale))
                canvas.drawRect(reusableRect, paint)
                paint.shader = null
            }
            GlassFinish.CRYSTAL -> {
                leftFacetPath.reset()
                leftFacetPath.moveTo(bounds.left, bounds.top)
                leftFacetPath.lineTo(bounds.left + bounds.width() * 0.45f, bounds.top)
                leftFacetPath.lineTo(bounds.left + bounds.width() * 0.27f, bounds.bottom)
                leftFacetPath.lineTo(bounds.left, bounds.bottom)
                leftFacetPath.close()
                centerFacetPath.reset()
                centerFacetPath.moveTo(bounds.left + bounds.width() * 0.45f, bounds.top)
                centerFacetPath.lineTo(bounds.right, bounds.top + bounds.height() * 0.24f)
                centerFacetPath.lineTo(bounds.right - bounds.width() * 0.18f, bounds.bottom)
                centerFacetPath.lineTo(bounds.left + bounds.width() * 0.27f, bounds.bottom)
                centerFacetPath.close()
                paint.color = withAlpha(config.primaryColor, (25 * config.glowIntensity).toInt())
                canvas.drawPath(leftFacetPath, paint)
                paint.color = withAlpha(config.secondaryColor, (28 * config.glowIntensity).toInt())
                canvas.drawPath(centerFacetPath, paint)
                paint.color = withAlpha(Color.WHITE, (24 * config.glowIntensity).toInt())
                canvas.drawLine(bounds.left + dp(5f, densityScale), bounds.top + dp(3f, densityScale), bounds.right - dp(8f, densityScale), bounds.top + dp(3f, densityScale), paint)
                paint.color = withAlpha(Color.WHITE, (15 * config.glowIntensity).toInt())
                canvas.drawLine(bounds.left + bounds.width() * 0.28f, bounds.bottom - dp(2f, densityScale), bounds.right - dp(12f, densityScale), bounds.bottom - dp(2f, densityScale), paint)
            }
            GlassFinish.SMOKED -> {
                paint.shader = LinearGradient(
                    bounds.left, bounds.top, bounds.left, bounds.bottom,
                    intArrayOf(withAlpha(Color.WHITE, (18 * config.glowIntensity).toInt()), Color.TRANSPARENT, withAlpha(Color.BLACK, 36)),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(bounds, paint)
                paint.shader = null
            }
        }
        canvas.restoreToCount(save)
        paint.shader = null
        paint.style = Paint.Style.FILL
    }

    fun drawBorder(
        canvas: Canvas,
        bounds: RectF,
        contour: Path,
        config: IslandConfig,
        densityScale: Float,
        phase: Float,
    ) {
        pathMeasure.setPath(contour, true)
        val length = pathMeasure.length.coerceAtLeast(1f)
        val style = config.borderStyle
        val primary = config.primaryColor
        val secondary = config.secondaryColor
        val glow = config.glowColor
        val violet = 0xFF9D72FF.toInt()
        val now = phase * (2f * Math.PI.toFloat())
        val breath = 0.48f + 0.52f * (kotlin.math.sin(now * 1.7f) + 1f) * 0.5f
        val borderAlpha = (138 + 90 * config.glowIntensity * breath).toInt().coerceIn(0, 255)

        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(config.borderWidthDp + 3f, densityScale)
        paint.color = withAlpha(blend(glow, violet, 0.34f), (7 + 25 * config.glowIntensity * breath).toInt())
        canvas.drawPath(contour, paint)
        paint.strokeWidth = dp(config.borderWidthDp, densityScale)
        if (style == BorderStyle.NEON_SWIMMER) {
            val gradient = SweepGradient(
                bounds.centerX(), bounds.centerY(),
                intArrayOf(
                    withAlpha(primary, borderAlpha),
                    withAlpha(secondary, borderAlpha),
                    withAlpha(violet, (borderAlpha * 0.78f).toInt()),
                    withAlpha(secondary, borderAlpha),
                    withAlpha(primary, borderAlpha),
                ),
                null,
            )
            matrix.setRotate(phase * 360f, bounds.centerX(), bounds.centerY())
            gradient.setLocalMatrix(matrix)
            paint.shader = gradient
            canvas.drawPath(contour, paint)
            paint.shader = null
        } else {
            paint.color = withAlpha(primary, (68 + 70 * config.glowIntensity).toInt())
            canvas.drawPath(contour, paint)
        }

        when (style) {
            BorderStyle.BREATHING_GLOW -> {
                paint.strokeWidth = dp(config.borderWidthDp + 0.5f, densityScale)
                paint.color = withAlpha(glow, (60 + 170 * config.glowIntensity * breath).toInt())
                canvas.drawPath(contour, paint)
            }
            BorderStyle.FLOWING_LIGHT, BorderStyle.AURORA_FLOW, BorderStyle.LIQUID_BORDER,
            BorderStyle.LIQUID_REFLECTION -> {
                val colors = if (style == BorderStyle.AURORA_FLOW || style == BorderStyle.LIQUID_BORDER) {
                    intArrayOf(withAlpha(primary, borderAlpha), withAlpha(secondary, borderAlpha), withAlpha(glow, borderAlpha), withAlpha(primary, borderAlpha))
                } else {
                    intArrayOf(withAlpha(primary, 35), withAlpha(glow, borderAlpha), withAlpha(secondary, 35), withAlpha(primary, 35))
                }
                val gradient = SweepGradient(bounds.centerX(), bounds.centerY(), colors, null)
                matrix.setRotate(phase * 360f, bounds.centerX(), bounds.centerY())
                gradient.setLocalMatrix(matrix)
                paint.shader = gradient
                paint.strokeWidth = dp(config.borderWidthDp + if (style == BorderStyle.LIQUID_BORDER) 0.7f else 0f, densityScale)
                canvas.drawPath(contour, paint)
                paint.shader = null
                if (style == BorderStyle.LIQUID_REFLECTION) drawReflection(canvas, bounds, contour, densityScale, phase)
            }
            else -> {
                paint.color = withAlpha(primary, (90 + 90 * config.glowIntensity).toInt())
                canvas.drawPath(contour, paint)
            }
        }

        when (style) {
            BorderStyle.NEON_SWIMMER -> drawRunners(canvas, length, phase, primary, 1, false, densityScale)
            BorderStyle.PIXEL_RUNNER -> drawRunners(canvas, length, phase, glow, 7, true, densityScale)
            BorderStyle.DUAL_ENERGY -> {
                drawRunners(canvas, length, phase, primary, 2, false, densityScale)
                drawRunners(canvas, length, 1f - phase, secondary, 2, false, densityScale)
            }
            BorderStyle.SPARK_TRAIL -> drawRunners(canvas, length, phase, glow, 5, false, densityScale)
            BorderStyle.ENERGY_PULSE -> drawEnergyPulse(canvas, length, phase, primary, secondary, densityScale, config)
            BorderStyle.LIQUID_BORDER -> drawRunners(canvas, length, phase, glow, 3, false, densityScale)
            else -> Unit
        }
        paint.style = Paint.Style.FILL
        paint.shader = null
    }

    private fun drawRunners(
        canvas: Canvas,
        length: Float,
        phase: Float,
        color: Int,
        count: Int,
        pixels: Boolean,
        densityScale: Float,
    ) {
        val previousStyle = paint.style
        paint.style = Paint.Style.FILL
        for (index in 0 until count) {
            val fraction = (phase + index.toFloat() / count) % 1f
            pathMeasure.getPosTan(length * fraction, runnerPosition, null)
            val fade = if (count <= 1) 1f else 1f - index.toFloat() / count * 0.72f
            paint.color = withAlpha(color, (230 * fade).toInt())
            if (pixels) {
                val size = dp(2.5f, densityScale)
                canvas.drawRect(runnerPosition[0] - size, runnerPosition[1] - size, runnerPosition[0] + size, runnerPosition[1] + size, paint)
            } else {
                canvas.drawCircle(runnerPosition[0], runnerPosition[1], dp(if (index == 0) 2.6f else 1.7f, densityScale), paint)
            }
        }
        paint.style = previousStyle
    }

    private fun drawEnergyPulse(
        canvas: Canvas,
        length: Float,
        phase: Float,
        first: Int,
        second: Int,
        densityScale: Float,
        config: IslandConfig,
    ) {
        val start = length * phase
        val end = start + length * 0.11f
        energyPath.reset()
        if (end <= length) {
            pathMeasure.getSegment(start, end, energyPath, true)
        } else {
            pathMeasure.getSegment(start, length, energyPath, true)
            pathMeasure.getSegment(0f, end - length, energyPath, true)
        }
        paint.color = withAlpha(first, 220)
        paint.strokeWidth = dp(config.borderWidthDp + 1.2f, densityScale)
        canvas.drawPath(energyPath, paint)
        paint.color = withAlpha(second, 90)
        paint.strokeWidth = dp(config.borderWidthDp + 3.2f, densityScale)
        canvas.drawPath(energyPath, paint)
    }

    private fun drawReflection(canvas: Canvas, bounds: RectF, contour: Path, densityScale: Float, phase: Float) {
        val previousStyle = paint.style
        val save = canvas.save()
        canvas.clipPath(contour)
        paint.style = Paint.Style.FILL
        val sweepX = bounds.left - bounds.width() * 0.35f + bounds.width() * 1.7f * phase
        paint.shader = LinearGradient(
            sweepX - dp(25f, densityScale), bounds.top,
            sweepX + dp(25f, densityScale), bounds.bottom,
            intArrayOf(Color.TRANSPARENT, withAlpha(Color.WHITE, 34), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(bounds, paint)
        paint.shader = null
        canvas.restoreToCount(save)
        paint.style = previousStyle
    }

    private fun dp(value: Float, densityScale: Float): Float = value * densityScale

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun blend(first: Int, second: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(first) + (Color.red(second) - Color.red(first)) * t).toInt(),
            (Color.green(first) + (Color.green(second) - Color.green(first)) * t).toInt(),
            (Color.blue(first) + (Color.blue(second) - Color.blue(first)) * t).toInt(),
        )
    }

    companion object {
        fun needsContinuousFrames(style: BorderStyle): Boolean = when (style) {
            BorderStyle.NEON_SWIMMER,
            BorderStyle.FLOWING_LIGHT,
            BorderStyle.BREATHING_GLOW,
            BorderStyle.PIXEL_RUNNER,
            BorderStyle.DUAL_ENERGY,
            BorderStyle.AURORA_FLOW,
            BorderStyle.LIQUID_BORDER,
            BorderStyle.SPARK_TRAIL,
            BorderStyle.ENERGY_PULSE,
            BorderStyle.LIQUID_REFLECTION -> true
        }
    }
}
