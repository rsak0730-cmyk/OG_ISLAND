package com.ogisland.app.ui

import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/** Device-density-aware content regions shared by compact activity lanes and expanded island panels. */
class ContentLayoutManager {
    class CompactActivityLayout {
        val iconBounds = RectF()
        val pixelBounds = RectF()
        var textLeft = 0f
        var textMaxWidth = 0f
        var progressCenterX = 0f
        var hasIcon = false
        var hasText = false
        var hasPixels = false
        var hasProgress = false
    }

    class ExpandedContentLayout {
        val safeBounds = RectF()
        val iconBounds = RectF()
        val pixelBounds = RectF()
        val progressTrack = RectF()
        val actionArea = RectF()
        var contentTop = 0f
        var titleLeft = 0f
        var titleBaseline = 0f
        var detailLeft = 0f
        var detailBaseline = 0f
        var infoBaseline = 0f
        var textMaxWidth = 0f
        var progressTimeBaseline = 0f
    }

    private val compactActivityLayout = CompactActivityLayout()

    /** Fills measured content regions; the caller clips these regions to the island contour. */
    fun expandedContent(
        out: ExpandedContentLayout,
        bounds: RectF,
        contentOffsetPx: Float,
        densityScale: Float,
    ): ExpandedContentLayout {
        val pad = 18f * densityScale
        val contentTop = bounds.top + 15f * densityScale + contentOffsetPx
        out.safeBounds.set(bounds.left + pad, contentTop, bounds.right - pad, bounds.bottom - 8f * densityScale)
        out.contentTop = contentTop
        out.iconBounds.set(
            bounds.left + 17f * densityScale,
            contentTop,
            bounds.left + 47f * densityScale,
            contentTop + 30f * densityScale,
        )
        out.titleLeft = bounds.left + 57f * densityScale
        out.titleBaseline = contentTop + 12f * densityScale
        out.detailLeft = bounds.left + 57f * densityScale
        out.detailBaseline = contentTop + 28f * densityScale
        out.textMaxWidth = (bounds.width() - 83f * densityScale).coerceAtLeast(0f)
        out.infoBaseline = bounds.top + 70f * densityScale + contentOffsetPx
        out.pixelBounds.set(
            bounds.right - 74f * densityScale,
            contentTop + 34f * densityScale,
            bounds.right - 15f * densityScale,
            contentTop + 65f * densityScale,
        )
        out.textMaxWidth = (out.pixelBounds.left - 8f * densityScale - out.titleLeft).coerceAtLeast(0f)
        out.progressTrack.set(
            bounds.left + pad,
            bounds.top + 78f * densityScale + contentOffsetPx,
            bounds.right - pad,
            bounds.top + 81f * densityScale + contentOffsetPx,
        )
        out.progressTimeBaseline = bounds.top + 99f * densityScale + contentOffsetPx
        out.actionArea.set(
            bounds.left + 14f * densityScale,
            bounds.bottom - 36f * densityScale,
            bounds.right - 14f * densityScale,
            bounds.bottom - 9f * densityScale,
        )
        return out
    }

    /** Reuses the same measured action-row geometry for its drawing and touch hit targets. */
    fun actionButtonBounds(
        out: RectF,
        actionArea: RectF,
        index: Int,
        count: Int,
        densityScale: Float,
    ): RectF {
        if (count <= 0) {
            out.setEmpty()
            return out
        }
        val gap = 7f * densityScale
        val buttonWidth = ((actionArea.width() - gap * (count - 1)) / count).coerceAtMost(112f * densityScale)
        val totalWidth = buttonWidth * count + gap * (count - 1)
        val start = actionArea.centerX() - totalWidth / 2f
        val left = start + index * (buttonWidth + gap)
        out.set(left, actionArea.top, left + buttonWidth, actionArea.bottom)
        return out
    }

    /** Picks the larger safe side lane when a real cutout intersects compact content. */
    fun compactActivity(
        bounds: RectF,
        cameraBounds: RectF?,
        iconSizePx: Float,
        hasProgress: Boolean,
        showVisualizer: Boolean,
        densityScale: Float,
    ): CompactActivityLayout {
        val layout = compactActivityLayout
        layout.hasIcon = false
        layout.hasText = false
        layout.hasPixels = false
        layout.hasProgress = false
        layout.iconBounds.setEmpty()
        layout.pixelBounds.setEmpty()
        layout.textLeft = 0f
        layout.textMaxWidth = 0f
        layout.progressCenterX = 0f

        val camera = cameraBounds?.takeIf { RectF.intersects(it, bounds) }
        val centerY = bounds.centerY()
        val padding = 9f * densityScale
        if (camera == null) {
            val left = bounds.left + 12f * densityScale
            layout.iconBounds.set(left, centerY - iconSizePx / 2f, left + iconSizePx, centerY + iconSizePx / 2f)
            layout.hasIcon = true
            layout.textLeft = layout.iconBounds.right + 8f * densityScale
            val rightReserve = when {
                hasProgress -> 38f * densityScale
                showVisualizer -> 52f * densityScale
                else -> 13f * densityScale
            }
            val textRight = bounds.right - rightReserve
            layout.textMaxWidth = (textRight - layout.textLeft).coerceAtLeast(0f)
            layout.hasText = layout.textMaxWidth >= 12f * densityScale
            if (hasProgress) {
                layout.progressCenterX = bounds.right - 13f * densityScale
                layout.hasProgress = true
            } else if (showVisualizer) {
                layout.pixelBounds.set(
                    bounds.right - 45f * densityScale,
                    centerY - 11f * densityScale,
                    bounds.right - 12f * densityScale,
                    centerY + 11f * densityScale,
                )
                layout.hasPixels = true
            }
            return layout
        }

        val leftSpace = (camera.left - bounds.left - padding * 2f).coerceAtLeast(0f)
        val rightSpace = (bounds.right - camera.right - padding * 2f).coerceAtLeast(0f)
        val useLeftLane = leftSpace >= rightSpace
        val laneLeft = if (useLeftLane) bounds.left + padding else camera.right + padding
        val laneRight = if (useLeftLane) camera.left - padding else bounds.right - padding
        val laneWidth = (laneRight - laneLeft).coerceAtLeast(0f)
        val iconGap = 6f * densityScale
        val canPlaceIcon = laneWidth >= iconSizePx + iconGap + 8f * densityScale
        if (canPlaceIcon) {
            layout.iconBounds.set(laneLeft, centerY - iconSizePx / 2f, laneLeft + iconSizePx, centerY + iconSizePx / 2f)
            layout.hasIcon = true
        }
        layout.textLeft = if (layout.hasIcon) layout.iconBounds.right + iconGap else laneLeft
        val rightReserve = if (hasProgress) 9f * densityScale else 0f
        val safeRight = laneRight - rightReserve
        layout.textMaxWidth = (safeRight - layout.textLeft).coerceAtLeast(0f)
        layout.hasText = layout.textMaxWidth >= 12f * densityScale
        if (hasProgress && laneWidth >= 4f * densityScale) {
            layout.progressCenterX = laneRight - 2f * densityScale
            layout.hasProgress = true
        }

        if (showVisualizer) {
            val visualLeft = if (useLeftLane) camera.right + padding else bounds.left + padding
            val visualRight = if (useLeftLane) bounds.right - padding else camera.left - padding
            val visualWidth = (visualRight - visualLeft).coerceAtLeast(0f)
            if (visualWidth >= 15f * densityScale) {
                layout.pixelBounds.set(
                    visualLeft,
                    centerY - 10f * densityScale,
                    visualRight,
                    centerY + 10f * densityScale,
                )
                layout.hasPixels = true
            }
        }
        return layout
    }
}
