package com.ogisland.app.core

import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Computes overlay host dimensions, camera-relative placement, and path-derived island hit eligibility. */
object IslandBoundsManager {
    data class Placement(
        val windowWidthPx: Int,
        val windowHeightPx: Int,
        val windowXFromCenterPx: Int,
        val windowTopPx: Int,
        val windowLeftPx: Int,
        val pillCenterXPx: Float,
        val pillWidthPx: Float,
        val pillHeightPx: Int,
        val cutoutBoundsInWindow: Rect?,
        val cutoutPathInWindow: Path? = null,
    )

    fun resolve(
        display: CameraGeometryManager.Position,
        config: IslandConfig,
        miniActivityCount: Int,
        hasMainActivity: Boolean,
        expanded: Boolean,
        expandedMiniList: Boolean = false,
        miniPageStart: Int = 0,
    ): Placement {
        val density = display.density.coerceAtLeast(0.1f)
        val screenWidth = display.screenWidthPx.coerceAtLeast(1)
        val screenHeight = display.screenHeightPx.coerceAtLeast(1)
        val safeLeft = display.safeInsetLeftPx.coerceIn(0, screenWidth)
        val safeRight = display.safeInsetRightPx.coerceIn(0, screenWidth - safeLeft)
        val safeBottom = (screenHeight - display.safeInsetBottomPx.coerceAtLeast(0)).coerceAtLeast(1)
        val safeDisplayWidth = (screenWidth - safeLeft - safeRight).coerceAtLeast(1)
        val cutoutWidth = (display.cutoutBounds?.width() ?: 0).toFloat()
        val cutoutHeight = (display.cutoutBounds?.height() ?: 0).toFloat()
        val screenAvailableWidth = (safeDisplayWidth - 12f * density).coerceAtLeast(1f)
        val configuredPillWidth = compactPillWidthPx(
            viewWidthPx = safeDisplayWidth.toFloat(),
            configuredWidthDp = config.widthDp,
            cameraWidthPx = cutoutWidth,
            densityScale = density,
        )
        val pillWidth = if (hasMainActivity) {
            configuredPillWidth
        } else {
            minimalPillWidth(safeDisplayWidth.toFloat(), cutoutWidth, density)
        }
        val pillHeight = compactPillHeightPx(config.heightDp, cutoutHeight, density)

        val compactTouchWidth = pillWidth + 12f * density
        val miniMeasurement = if (config.miniPillsEnabled) {
            MiniPillLayoutManager.measure(
                itemCount = miniActivityCount,
                expanded = expanded,
                showAll = expandedMiniList,
                pageStart = miniPageStart,
            )
        } else {
            MiniPillLayoutManager.measure(itemCount = 0, expanded = expanded)
        }
        val visibleMiniCells = miniMeasurement.cells.size
        val miniColumns = min(visibleMiniCells, MiniPillLayoutManager.COLUMN_COUNT)
        val miniRowWidth = if (miniColumns > 0) {
            val horizontalInsets = 2f * MiniPillLayoutManager.HORIZONTAL_INSET_DP * density
            val miniGap = MiniPillLayoutManager.CHIP_GAP_DP * density
            val miniChipWidth = min(
                MiniPillLayoutManager.MAX_CHIP_WIDTH_DP * density,
                (screenAvailableWidth - horizontalInsets - miniGap * (miniColumns - 1)) /
                    miniColumns.coerceAtLeast(1),
            ).coerceAtLeast(0.1f)
            miniChipWidth * miniColumns + miniGap * (miniColumns - 1) + horizontalInsets
        } else {
            0f
        }
        val expandedTouchWidth = if (expanded) 356f * density else 0f
        val desiredWindowWidth = max(compactTouchWidth, max(miniRowWidth, expandedTouchWidth))
        val windowWidth = min(safeDisplayWidth.toFloat(), desiredWindowWidth).toInt().coerceAtLeast(1)

        val requestedCenterX = display.cameraCenterXPx + (config.horizontalOffsetDp * density).toInt()
        val requestedLeft = requestedCenterX - windowWidth / 2
        val maximumWindowLeft = (screenWidth - safeRight - windowWidth).coerceAtLeast(safeLeft)
        val windowLeft = requestedLeft.coerceIn(safeLeft, maximumWindowLeft)
        val actualPillWidth = min(pillWidth, (windowWidth - 12f * density).coerceAtLeast(1f))
        val pillCenter = (requestedCenterX - windowLeft).toFloat().coerceIn(
            actualPillWidth / 2f,
            windowWidth - actualPillWidth / 2f,
        )
        val windowX = windowLeft + windowWidth / 2 - screenWidth / 2

        val requestedTop = display.cameraCenterYPx - pillHeight / 2 +
            (config.verticalOffsetDp * density).toInt()
        var windowTop = requestedTop.coerceIn(0, safeBottom)
        var windowHeight = heightForWindowTop(
            display = display,
            windowTopPx = windowTop,
            compactPillHeightPx = pillHeight,
            miniActivityCount = miniActivityCount,
            expanded = expanded,
            densityScale = density,
            miniPillsEnabled = config.miniPillsEnabled,
            expandedMiniList = expandedMiniList,
            miniPageStart = miniPageStart,
        )

        // The camera-safe expansion offset depends on the cutout's local Y coordinate. Recompute
        // height after clamping the top so the WindowManager host and the view measure identically.
        var iterations = 0
        val maximumIterations = (safeBottom + 1).coerceAtMost(4_096)
        while (iterations < maximumIterations) {
            val maximumTop = (safeBottom - windowHeight).coerceAtLeast(0)
            val nextTop = requestedTop.coerceIn(0, maximumTop)
            val nextHeight = heightForWindowTop(
                display = display,
                windowTopPx = nextTop,
                compactPillHeightPx = pillHeight,
                miniActivityCount = miniActivityCount,
                expanded = expanded,
                densityScale = density,
                miniPillsEnabled = config.miniPillsEnabled,
                expandedMiniList = expandedMiniList,
                miniPageStart = miniPageStart,
            )
            if (nextTop == windowTop && nextHeight == windowHeight) break
            windowTop = nextTop
            windowHeight = nextHeight
            iterations++
        }
        if (iterations == maximumIterations) {
            // An exceptionally short display cannot fit the expanded panel; pin it at the top
            // rather than allowing a bottom-clamped coordinate to oscillate around the cutout.
            windowTop = 0
        }
        windowHeight = heightForWindowTop(
            display = display,
            windowTopPx = windowTop,
            compactPillHeightPx = pillHeight,
            miniActivityCount = miniActivityCount,
            expanded = expanded,
            densityScale = density,
            miniPillsEnabled = config.miniPillsEnabled,
            expandedMiniList = expandedMiniList,
            miniPageStart = miniPageStart,
        )

        val localCutout = display.cutoutBounds?.let { Rect(it).apply { offset(-windowLeft, -windowTop) } }
        val localCutoutPath = display.cutoutPath?.let { source ->
            Path(source).apply { offset(-windowLeft.toFloat(), -windowTop.toFloat()) }
        }
        return Placement(
            windowWidthPx = windowWidth,
            windowHeightPx = windowHeight,
            windowXFromCenterPx = windowX,
            windowTopPx = windowTop,
            windowLeftPx = windowLeft,
            pillCenterXPx = pillCenter,
            pillWidthPx = actualPillWidth,
            pillHeightPx = pillHeight,
            cutoutBoundsInWindow = localCutout,
            cutoutPathInWindow = localCutoutPath,
        )
    }

    /** Same compact width rule is used by placement and by the live/Studio Canvas view. */
    fun compactPillWidthPx(
        viewWidthPx: Float,
        configuredWidthDp: Int,
        cameraWidthPx: Float,
        densityScale: Float,
    ): Float {
        val density = densityScale.coerceAtLeast(0.1f)
        val width = viewWidthPx.coerceAtLeast(1f)
        val cameraAware = max(configuredWidthDp * density, cameraWidthPx + 32f * density)
        val available = (width - 12f * density).coerceAtLeast(1f).coerceAtMost(width)
        return min(cameraAware, available)
    }

    /** Same compact height rule is used by placement and by the live/Studio Canvas view. */
    fun compactPillHeightPx(configuredHeightDp: Int, cameraHeightPx: Float, densityScale: Float): Int {
        val density = densityScale.coerceAtLeast(0.1f)
        return ceil(max(configuredHeightDp * density, cameraHeightPx + 12f * density)).toInt()
    }

    /** Shared display-to-Studio scale for camera bounds, path, and camera-attached pill placement. */
    fun previewScale(viewportWidthPx: Float, displayWidthPx: Int): Float =
        (viewportWidthPx / displayWidthPx.coerceAtLeast(1)).coerceIn(0.05f, 1f)

    fun previewCoordinate(displayCoordinatePx: Float, scale: Float): Float = displayCoordinatePx * scale

    fun expandedContentOffsetPx(
        pillTopPx: Float,
        cutoutBottomInWindowPx: Float?,
        densityScale: Float,
        contentTopDp: Float = 15f,
        cameraGapDp: Float = 8f,
    ): Float {
        val density = densityScale.coerceAtLeast(0.1f)
        if (cutoutBottomInWindowPx == null) return 0f
        val contentTopBeforeCutout = pillTopPx + contentTopDp * density
        val safeContentTop = cutoutBottomInWindowPx + cameraGapDp * density
        return (safeContentTop - contentTopBeforeCutout).coerceAtLeast(0f)
    }

    fun expandedPanelHeightPx(
        compactPillHeightPx: Int,
        contentOffsetPx: Float,
        densityScale: Float,
        panelHeightDp: Float = 150f,
    ): Float {
        val density = densityScale.coerceAtLeast(0.1f)
        return max(compactPillHeightPx.toFloat(), panelHeightDp * density + contentOffsetPx)
    }

    /** Shared sizing contract for placement, WindowManager.LayoutParams, and Canvas measurement. */
    fun desiredWindowHeightPx(
        pillTopPx: Float,
        compactPillHeightPx: Int,
        cutoutBottomInWindowPx: Float?,
        miniActivityCount: Int,
        expanded: Boolean,
        densityScale: Float,
        miniPillsEnabled: Boolean,
        expandedMiniList: Boolean = false,
        miniPageStart: Int = 0,
    ): Int {
        val density = densityScale.coerceAtLeast(0.1f)
        val contentOffset = if (expanded) {
            expandedContentOffsetPx(pillTopPx, cutoutBottomInWindowPx, density)
        } else {
            0f
        }
        val mainHeight = if (expanded) {
            expandedPanelHeightPx(compactPillHeightPx, contentOffset, density)
        } else {
            compactPillHeightPx.toFloat()
        }
        val count = if (miniPillsEnabled) miniActivityCount.coerceAtLeast(0) else 0
        val rows = MiniPillLayoutManager.measure(
            itemCount = count,
            expanded = expanded,
            showAll = expandedMiniList,
            pageStart = miniPageStart,
        ).rowCount
        val miniStripHeight = if (rows > 0) {
            (rows * MiniPillLayoutManager.CHIP_HEIGHT_DP +
                (rows - 1) * MiniPillLayoutManager.ROW_GAP_DP +
                MiniPillLayoutManager.STRIP_TOP_GAP_DP) * density
        } else {
            0f
        }
        return ceil(pillTopPx + mainHeight + miniStripHeight + 4f * density)
            .toInt()
            .coerceAtLeast((48f * density).toInt())
    }

    fun minimalPillWidth(viewWidthPx: Float, cutoutWidthPx: Float, densityScale: Float): Float {
        val density = densityScale.coerceAtLeast(0.1f)
        val width = viewWidthPx.coerceAtLeast(1f)
        val cameraAware = max(82f * density, cutoutWidthPx + 32f * density)
        val available = (width - 12f * density).coerceAtLeast(1f).coerceAtMost(width)
        return min(cameraAware, available)
    }

    /** Input hit eligibility follows the same path-derived Android region published by the view. */
    fun containsTouchPoint(x: Float, y: Float, touchableRegion: Region): Boolean =
        x.isFinite() && y.isFinite() && touchableRegion.contains(x.toInt(), y.toInt())

    private fun heightForWindowTop(
        display: CameraGeometryManager.Position,
        windowTopPx: Int,
        compactPillHeightPx: Int,
        miniActivityCount: Int,
        expanded: Boolean,
        densityScale: Float,
        miniPillsEnabled: Boolean,
        expandedMiniList: Boolean,
        miniPageStart: Int,
    ): Int = desiredWindowHeightPx(
        pillTopPx = 0f,
        compactPillHeightPx = compactPillHeightPx,
        cutoutBottomInWindowPx = display.cutoutBounds?.bottom?.toFloat()?.minus(windowTopPx),
        miniActivityCount = miniActivityCount,
        expanded = expanded,
        densityScale = densityScale,
        miniPillsEnabled = miniPillsEnabled,
        expandedMiniList = expandedMiniList,
        miniPageStart = miniPageStart,
    )
}
