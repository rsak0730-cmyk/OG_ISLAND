package com.ogisland.app.ui

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region

/**
 * Keeps the hardware cutout untouched by any Canvas layer. DisplayCutout supplies a bounding
 * rectangle rather than the manufacturer's stencil, so the exclusion contour is derived from
 * its aspect ratio and edge placement instead of assuming a camera coordinate or black disk.
 */
class CameraMaskRenderer {
    private val exclusionPath = Path()
    private val sourceBounds = RectF()
    private val maskBounds = RectF()
    private val exclusionRegion = Region()
    private val regionBounds = Rect()
    private val regionClip = Region()
    private var hasMask = false

    fun update(cutout: RectF?, densityScale: Float) {
        exclusionPath.reset()
        if (cutout == null || cutout.isEmpty) {
            hasMask = false
            sourceBounds.setEmpty()
            maskBounds.setEmpty()
            exclusionRegion.setEmpty()
            return
        }

        sourceBounds.set(cutout)
        val featherAllowance = (densityScale * 0.75f).coerceAtLeast(0.5f)
        maskBounds.set(cutout)
        maskBounds.inset(-featherAllowance, -featherAllowance)
        val width = maskBounds.width().coerceAtLeast(1f)
        val height = maskBounds.height().coerceAtLeast(1f)
        val opensAtWindowEdge = sourceBounds.top <= densityScale * 2f && width > height * 1.08f
        val nearCircular = width / height in 0.72f..1.38f

        when {
            opensAtWindowEdge -> addTopNotchContour(width, height)
            nearCircular -> exclusionPath.addOval(maskBounds, Path.Direction.CW)
            else -> exclusionPath.addRoundRect(
                maskBounds,
                minOf(width, height) * 0.44f,
                minOf(width, height) * 0.44f,
                Path.Direction.CW,
            )
        }
        exclusionPath.fillType = Path.FillType.WINDING
        maskBounds.roundOut(regionBounds)
        regionClip.set(regionBounds)
        exclusionRegion.setPath(exclusionPath, regionClip)
        hasMask = true
    }

    /** Call inside the island-shape clip and before drawing any glass, glow or content. */
    fun clipOut(canvas: Canvas) {
        if (hasMask) canvas.clipOutPath(exclusionPath)
    }

    fun bounds(): RectF? = if (hasMask) RectF(sourceBounds) else null

    /** Removes the physical camera region from the native overlay's input hit region as well. */
    fun excludeFrom(touchableRegion: Region) {
        if (hasMask) touchableRegion.op(exclusionRegion, Region.Op.DIFFERENCE)
    }

    private fun addTopNotchContour(width: Float, height: Float) {
        val left = maskBounds.left
        val right = maskBounds.right
        val top = maskBounds.top
        val bottom = maskBounds.bottom
        val centerX = maskBounds.centerX()
        exclusionPath.moveTo(left, top)
        exclusionPath.lineTo(right, top)
        exclusionPath.cubicTo(
            right - width * 0.08f,
            top + height * 0.38f,
            centerX + width * 0.40f,
            bottom,
            centerX,
            bottom,
        )
        exclusionPath.cubicTo(
            centerX - width * 0.40f,
            bottom,
            left + width * 0.08f,
            top + height * 0.38f,
            left,
            top,
        )
        exclusionPath.close()
    }
}
