package com.ogisland.app.core

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Resolves display cutout geometry and the shared camera-anchored overlay placement. */
object CameraCutoutManager {
    data class Position(
        val screenWidthPx: Int,
        val screenHeightPx: Int,
        val cameraCenterXPx: Int,
        val cameraCenterYPx: Int,
        val cutoutBounds: Rect?,
        val statusBarInsetTopPx: Int,
    )

    /** Exact screen-space placement used by both the overlay window and the Studio preview. */
    data class OverlayPlacement(
        val windowWidthPx: Int,
        val windowXFromCenterPx: Int,
        val windowTopPx: Int,
        val windowLeftPx: Int,
        val pillCenterXPx: Float,
        val cutoutBoundsInWindow: Rect?,
    )

    @Suppress("DEPRECATION")
    fun resolve(
        context: Context,
        rootInsets: WindowInsets? = null,
        windowOriginX: Int = 0,
        windowOriginY: Int = 0,
    ): Position {
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metricsPosition = runCatching {
                // The maximum metrics describe the full display even when the activity is in
                // split-screen; the overlay and Studio preview must use the same device geometry.
                val metrics = manager.maximumWindowMetrics
                val bounds = metrics.bounds
                val width = bounds.width().coerceAtLeast(1)
                val height = bounds.height().coerceAtLeast(1)
                val insets = metrics.windowInsets
                val cutout = selectCameraCutout(insets.displayCutout?.boundingRects.orEmpty(), width, height)
                    ?.let { Rect(it).apply { offset(bounds.left, bounds.top) } }
                val topInset = insets.getInsets(WindowInsets.Type.statusBars()).top
                Position(
                    screenWidthPx = width,
                    screenHeightPx = height,
                    cameraCenterXPx = cutout?.centerX()?.coerceIn(0, width) ?: width / 2,
                    cameraCenterYPx = cutout?.centerY()?.coerceIn(0, height) ?: topInset / 2,
                    cutoutBounds = cutout,
                    statusBarInsetTopPx = topInset,
                )
            }.getOrNull()
            if (metricsPosition != null) {
                val insetSource = rootInsets?.takeIf { it.displayCutout != null }
                if (metricsPosition.cutoutBounds != null || insetSource == null) return metricsPosition

                // Some vendor builds expose the cutout on the attached root inset but omit it from
                // WindowMetrics. Keep the display dimensions from maximum metrics and use that
                // inset geometry as a fallback.
                val fallbackCutout = selectCameraCutout(
                    insetSource.displayCutout?.boundingRects.orEmpty(),
                    metricsPosition.screenWidthPx,
                    metricsPosition.screenHeightPx,
                )?.let { Rect(it).apply { offset(windowOriginX, windowOriginY) } }
                if (fallbackCutout != null) {
                    return metricsPosition.copy(
                        cameraCenterXPx = fallbackCutout.centerX().coerceIn(0, metricsPosition.screenWidthPx),
                        cameraCenterYPx = fallbackCutout.centerY().coerceIn(0, metricsPosition.screenHeightPx),
                        cutoutBounds = fallbackCutout,
                        statusBarInsetTopPx = statusBarInsetTop(insetSource),
                    )
                }
                return metricsPosition
            }
        }

        val displayMetrics = DisplayMetrics()
        manager.defaultDisplay.getRealMetrics(displayMetrics)
        val width = displayMetrics.widthPixels.coerceAtLeast(1)
        val height = displayMetrics.heightPixels.coerceAtLeast(1)
        val resourceStatusBarHeight = statusBarResourceHeight(context)

        // Android 9 and 10 expose display cutout bounds on the attached view's root insets.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val topInset = rootInsets?.let(::statusBarInsetTop) ?: resourceStatusBarHeight
            val cutout = selectCameraCutout(rootInsets?.displayCutout?.boundingRects.orEmpty(), width, height)
                ?.let { Rect(it).apply { offset(windowOriginX, windowOriginY) } }
            if (cutout != null) {
                return Position(
                    screenWidthPx = width,
                    screenHeightPx = height,
                    cameraCenterXPx = cutout.centerX().coerceIn(0, width),
                    cameraCenterYPx = cutout.centerY().coerceIn(0, height),
                    cutoutBounds = cutout,
                    statusBarInsetTopPx = topInset,
                )
            }
            if (rootInsets != null) {
                return Position(
                    screenWidthPx = width,
                    screenHeightPx = height,
                    cameraCenterXPx = width / 2,
                    cameraCenterYPx = topInset / 2,
                    cutoutBounds = null,
                    statusBarInsetTopPx = topInset,
                )
            }
        }

        return Position(
            screenWidthPx = width,
            screenHeightPx = height,
            cameraCenterXPx = width / 2,
            cameraCenterYPx = resourceStatusBarHeight / 2,
            cutoutBounds = null,
            statusBarInsetTopPx = resourceStatusBarHeight,
        )
    }

    fun resolveOverlayPlacement(position: Position, config: IslandConfig, density: Float): OverlayPlacement {
        val safeDensity = density.coerceAtLeast(0.1f)
        val screenWidth = position.screenWidthPx.coerceAtLeast(1)
        val screenHeight = position.screenHeightPx.coerceAtLeast(1)
        val normalWindowWidth = overlayWindowWidthPx(
            screenWidth,
            safeDensity,
            position.cutoutBounds?.width() ?: 0,
        )
        val cutoutWidth = (position.cutoutBounds?.width() ?: 0).toFloat()
        val pillWidth = min(
            max(config.widthDp * safeDensity, cutoutWidth + 32f * safeDensity),
            (screenWidth - 12f * safeDensity).coerceAtLeast(1f),
        )
        val compactHeight = ceil(
            max(
                config.heightDp * safeDensity,
                (position.cutoutBounds?.height() ?: 0).toFloat() + 12f * safeDensity,
            ),
        ).toInt()
        val requestedCenterX = position.cameraCenterXPx + (config.horizontalOffsetDp * safeDensity).toInt()
        val normalMinCenter = normalWindowWidth / 2
        val normalMaxCenter = screenWidth - normalWindowWidth / 2
        val needsFullWidthWindow = normalWindowWidth == screenWidth ||
            requestedCenterX < normalMinCenter || requestedCenterX > normalMaxCenter
        val windowWidth = if (needsFullWidthWindow) screenWidth else normalWindowWidth
        val windowX = if (needsFullWidthWindow) {
            0
        } else {
            requestedCenterX - screenWidth / 2
        }
        val windowLeft = screenWidth / 2 + windowX - windowWidth / 2
        val pillCenter = if (needsFullWidthWindow) {
            requestedCenterX.toFloat().coerceIn(pillWidth / 2f, screenWidth - pillWidth / 2f) - windowLeft
        } else {
            windowWidth / 2f
        }
        val requestedTop = position.cameraCenterYPx - compactHeight / 2 +
            (config.verticalOffsetDp * safeDensity).toInt()
        val lastVisibleTop = (screenHeight - compactHeight).coerceAtLeast(0)
        val windowTop = requestedTop.coerceIn(0, lastVisibleTop)
        val localCutout = position.cutoutBounds?.let { Rect(it).apply { offset(-windowLeft, -windowTop) } }

        return OverlayPlacement(
            windowWidthPx = windowWidth,
            windowXFromCenterPx = windowX,
            windowTopPx = windowTop,
            windowLeftPx = windowLeft,
            pillCenterXPx = pillCenter,
            cutoutBoundsInWindow = localCutout,
        )
    }

    private fun overlayWindowWidthPx(screenWidthPx: Int, density: Float, cutoutWidthPx: Int): Int {
        val minWidth = (240f * density).toInt()
        val available = (screenWidthPx - (16f * density).toInt()).coerceAtLeast(minWidth)
        val baseWidth = min((360f * density).toInt(), available)
        val cutoutWidthWithPillMargins = cutoutWidthPx + (44f * density).toInt()
        return min(screenWidthPx, max(baseWidth, cutoutWidthWithPillMargins)).coerceAtLeast(1)
    }

    private fun selectCameraCutout(rectangles: List<Rect>, screenWidthPx: Int, screenHeightPx: Int): Rect? =
        rectangles.minByOrNull { rect ->
            if (screenWidthPx > screenHeightPx) {
                // In landscape, a portrait camera notch commonly rotates to a side edge.
                val leftEdgeScore = abs(rect.left) * 2 + abs(rect.centerY() - screenHeightPx / 2)
                val rightEdgeScore = abs(screenWidthPx - rect.right) * 2 + abs(rect.centerY() - screenHeightPx / 2)
                min(leftEdgeScore, rightEdgeScore)
            } else {
                // In portrait, prefer the camera-like cutout nearest the horizontal top center.
                abs(rect.centerX() - screenWidthPx / 2) * 2 + abs(rect.top)
            }
        }

    @Suppress("DEPRECATION")
    private fun statusBarInsetTop(insets: WindowInsets): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            insets.getInsets(WindowInsets.Type.statusBars()).top
        } else {
            insets.systemWindowInsetTop
        }

    private fun statusBarResourceHeight(context: Context): Int {
        val statusBarId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (statusBarId > 0) runCatching {
            context.resources.getDimensionPixelSize(statusBarId)
        }.getOrDefault(0) else 0
    }
}
