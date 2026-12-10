package com.ogisland.app.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.ogisland.app.model.PixelStyle
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Small, allocation-light pixel field shared by the compact pill, expanded panel and preview. */
object PixelMatrixEngine {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(
        canvas: Canvas,
        bounds: RectF,
        style: PixelStyle,
        phase: Float,
        color: Int,
        intensity: Float = 1f,
    ) {
        if (bounds.width() <= 0f || bounds.height() <= 0f) return
        val columns = 7
        val rows = 5
        val cell = min(bounds.height() / 8.2f, bounds.width() / (columns * 1.65f)).coerceAtLeast(1.3f)
        val gap = cell * 0.36f
        val step = cell + gap
        val fieldWidth = columns * cell + (columns - 1) * gap
        val fieldHeight = rows * cell + (rows - 1) * gap
        val startX = bounds.centerX() - fieldWidth / 2f
        val startY = bounds.centerY() - fieldHeight / 2f
        val t = phase * (2f * Math.PI.toFloat())
        val opacity = intensity.coerceIn(0f, 1f)
        paint.style = Paint.Style.FILL

        for (column in 0 until columns) {
            for (row in 0 until rows) {
                val normalized = when (style) {
                    PixelStyle.EQUALIZER -> equalizer(column, row, rows, t)
                    PixelStyle.EXPLOSION -> explosion(column, row, t)
                    PixelStyle.RIPPLE -> ripple(column, row, t)
                    PixelStyle.WATERFALL -> waterfall(column, row, rows, t)
                    PixelStyle.ORBIT -> orbit(column, row, t)
                    PixelStyle.SCANNER -> scanner(column, row, columns, t)
                    PixelStyle.SHIMMER -> shimmer(column, row, t)
                    PixelStyle.MORPHING -> morphing(column, row, t)
                    PixelStyle.WAVE -> wave(column, row, columns, t)
                    PixelStyle.DISSOLVE -> dissolve(column, row, t)
                }
                if (normalized <= 0.06f) continue
                val alpha = (opacity * normalized * 235f).toInt().coerceIn(0, 235)
                paint.color = (color and 0x00FFFFFF) or (alpha shl 24)
                val x = startX + column * step
                val y = startY + row * step
                val radius = cell * if (style == PixelStyle.SHIMMER) 0.28f else 0.13f
                canvas.drawRoundRect(x, y, x + cell, y + cell, radius, radius, paint)
            }
        }
    }

    private fun equalizer(column: Int, row: Int, rows: Int, time: Float): Float {
        val height = 1 + ((0.5f + 0.5f * sin(time * 1.7f + column * 0.83f)) * (rows - 1)).toInt()
        return if (row >= rows - height) 0.35f + (row.toFloat() / rows) * 0.65f else 0f
    }

    private fun explosion(column: Int, row: Int, time: Float): Float {
        val dx = column - 3f
        val dy = row - 2f
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        val wave = 1f - abs(distance - (0.25f + (time % (2f * Math.PI.toFloat())) / 1.5f)) / 1.15f
        return wave.coerceIn(0f, 1f)
    }

    private fun ripple(column: Int, row: Int, time: Float): Float {
        val dx = column - 3f
        val dy = row - 2f
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        return (0.5f + 0.5f * sin(distance * 1.7f - time * 1.8f)).coerceIn(0f, 1f)
    }

    private fun waterfall(column: Int, row: Int, rows: Int, time: Float): Float {
        val travel = (time * 1.7f + column * 0.61f) % (rows + 1f)
        return (1f - abs(row - travel) / 2.1f).coerceIn(0f, 1f)
    }

    private fun orbit(column: Int, row: Int, time: Float): Float {
        val dx = column - 3f
        val dy = (row - 2f) * 1.2f
        val radius = kotlin.math.sqrt(dx * dx + dy * dy)
        val angle = kotlin.math.atan2(dy, dx)
        val ring = 1f - abs(radius - 1.9f) / 0.75f
        val comet = 1f - abs(kotlin.math.atan2(sin(angle - time * 1.8f), cos(angle - time * 1.8f))) / 0.65f
        return max(ring * 0.45f, comet * ring).coerceIn(0f, 1f)
    }

    private fun scanner(column: Int, row: Int, columns: Int, time: Float): Float {
        val beam = (time * 1.3f) % (columns + 2f) - 1f
        return (1f - abs(column - beam) / 1.8f).coerceIn(0f, 1f) * (0.45f + row * 0.12f)
    }

    private fun shimmer(column: Int, row: Int, time: Float): Float =
        (0.18f + 0.82f * (0.5f + 0.5f * sin(time * 2.2f + column * 0.8f + row * 0.47f))).coerceIn(0f, 1f)

    private fun morphing(column: Int, row: Int, time: Float): Float {
        val wave = 0.5f + 0.5f * sin(time * 1.5f + column * 0.9f - row * 0.55f)
        val pattern = if ((column + row) % 2 == 0) 0.82f else 0.35f
        return (wave * pattern).coerceIn(0f, 1f)
    }

    private fun wave(column: Int, row: Int, columns: Int, time: Float): Float {
        val centerRow = (2f + 1.65f * sin(column.toFloat() / columns * 2f * Math.PI.toFloat() + time * 1.8f))
        return (1f - abs(row - centerRow) / 1.3f).coerceIn(0f, 1f)
    }

    private fun dissolve(column: Int, row: Int, time: Float): Float {
        val seed = (column * 37 + row * 19) % 11 / 11f
        val gate = (0.5f + 0.5f * sin(time * 1.1f + seed * 15f))
        return (gate - seed * 0.42f).coerceIn(0f, 1f)
    }
}
