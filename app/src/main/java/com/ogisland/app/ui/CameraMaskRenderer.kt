package com.ogisland.app.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import kotlin.math.min

/**
 * Keeps hardware cutouts untouched by every Canvas layer. Android 15's DisplayCutout stencil is
 * preferred; on older releases, a conservative contour is synthesized only from reported bounds.
 */
class CameraMaskRenderer {
    private val exclusionPath = Path()
    private val candidatePath = Path()
    private val clippedPath = Path()
    private val expandedPath = Path()
    private val strokedPath = Path()
    private val boundsClipPath = Path()
    private val expansionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val sourceBounds = RectF()
    private val maskBounds = RectF()
    private val exclusionRegion = Region()
    private val regionBounds = Rect()
    private val regionClip = Region()
    private var hasMask = false

    /**
     * The optional path and its bounds are already expressed in the view's local pixel coordinates.
     * A small scaled safety contour prevents antialiased drawing or hit regions leaking onto glass.
     */
    fun update(cutout: RectF?, densityScale: Float, reportedPath: Path? = null) {
        reset()
        if (cutout == null || cutout.isEmpty) return

        sourceBounds.set(cutout)
        val safety = (densityScale * SAFETY_MARGIN_DP).coerceAtLeast(MINIMUM_SAFETY_PX)
        maskBounds.set(cutout)
        maskBounds.inset(-safety, -safety)

        if (reportedPath != null && useReportedPath(reportedPath, safety)) {
            finishMask()
            return
        }
        buildBoundsFallback(densityScale)
        finishMask()
    }

    /** Call before any island background, content, border, glow or mini-pill layer is drawn. */
    fun clipOut(canvas: Canvas) {
        if (hasMask) canvas.clipOutPath(exclusionPath)
    }

    fun bounds(): RectF? = if (hasMask) RectF(sourceBounds) else null

    /** Removes the physical camera region from the native overlay's input hit region as well. */
    fun excludeFrom(touchableRegion: Region) {
        if (hasMask) touchableRegion.op(exclusionRegion, Region.Op.DIFFERENCE)
    }

    private fun useReportedPath(reportedPath: Path, safety: Float): Boolean {
        candidatePath.set(reportedPath)
        boundsClipPath.reset()
        boundsClipPath.addRect(maskBounds, Path.Direction.CW)
        clippedPath.reset()
        if (!runCatching { clippedPath.op(candidatePath, boundsClipPath, Path.Op.INTERSECT) }.getOrDefault(false) ||
            clippedPath.isEmpty
        ) return false

        // Expand the vendor stencil slightly without replacing its actual contour with an oval.
        expansionPaint.strokeWidth = safety * 2f
        strokedPath.reset()
        val hasStroke = runCatching { expansionPaint.getFillPath(clippedPath, strokedPath) }.getOrDefault(false)
        if (hasStroke && !strokedPath.isEmpty) {
            expandedPath.reset()
            val unionSucceeded = runCatching {
                expandedPath.op(clippedPath, strokedPath, Path.Op.UNION)
            }.getOrDefault(false)
            if (unionSucceeded && !expandedPath.isEmpty) {
                exclusionPath.set(expandedPath)
            } else {
                exclusionPath.set(clippedPath)
            }
        } else {
            exclusionPath.set(clippedPath)
        }
        exclusionPath.fillType = Path.FillType.WINDING
        return !exclusionPath.isEmpty
    }

    private fun buildBoundsFallback(densityScale: Float) {
        val width = maskBounds.width().coerceAtLeast(1f)
        val height = maskBounds.height().coerceAtLeast(1f)
        val opensAtWindowEdge = sourceBounds.top <= SAFETY_EDGE_DP * densityScale && width > height * NOTCH_ASPECT_RATIO
        val nearCircular = width / height in ROUND_CUTOUT_MIN_ASPECT..ROUND_CUTOUT_MAX_ASPECT

        when {
            opensAtWindowEdge -> addTopNotchContour(width, height)
            nearCircular -> exclusionPath.addOval(maskBounds, Path.Direction.CW)
            else -> {
                val radius = min(width, height) * FALLBACK_CORNER_RATIO
                exclusionPath.addRoundRect(maskBounds, radius, radius, Path.Direction.CW)
            }
        }
        exclusionPath.fillType = Path.FillType.WINDING
    }

    private fun finishMask() {
        maskBounds.roundOut(regionBounds)
        regionClip.set(regionBounds)
        exclusionRegion.setPath(exclusionPath, regionClip)
        hasMask = !exclusionPath.isEmpty
    }

    private fun reset() {
        exclusionPath.reset()
        candidatePath.reset()
        clippedPath.reset()
        expandedPath.reset()
        strokedPath.reset()
        boundsClipPath.reset()
        sourceBounds.setEmpty()
        maskBounds.setEmpty()
        exclusionRegion.setEmpty()
        regionBounds.setEmpty()
        regionClip.setEmpty()
        hasMask = false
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

    private companion object {
        private const val SAFETY_MARGIN_DP = 0.75f
        private const val MINIMUM_SAFETY_PX = 0.5f
        private const val SAFETY_EDGE_DP = 2f
        private const val NOTCH_ASPECT_RATIO = 1.08f
        private const val ROUND_CUTOUT_MIN_ASPECT = 0.72f
        private const val ROUND_CUTOUT_MAX_ASPECT = 1.38f
        private const val FALLBACK_CORNER_RATIO = 0.44f
    }
}
