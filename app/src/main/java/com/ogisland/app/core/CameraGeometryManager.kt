package com.ogisland.app.core

import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.DisplayMetrics
import android.view.DisplayCutout
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.min

/** Reads camera geometry exclusively from Android display-cutout and inset APIs. */
object CameraGeometryManager {
    data class Position(
        val screenWidthPx: Int,
        val screenHeightPx: Int,
        val cameraCenterXPx: Int,
        val cameraCenterYPx: Int,
        val cutoutBounds: Rect?,
        val statusBarInsetTopPx: Int,
        val density: Float,
        val safeInsetLeftPx: Int = 0,
        val safeInsetRightPx: Int = 0,
        val safeInsetBottomPx: Int = 0,
        /** Public Android cutout stencil in display coordinates, clipped to the selected camera bounds. */
        val cutoutPath: Path? = null,
    ) {
        val isLandscape: Boolean get() = screenWidthPx > screenHeightPx
        val cutoutWidthDp: Float get() = (cutoutBounds?.width() ?: 0) / density.coerceAtLeast(0.1f)
        val cutoutHeightDp: Float get() = (cutoutBounds?.height() ?: 0) / density.coerceAtLeast(0.1f)
    }

    /** Numeric cutout candidate used to choose the front camera from Android's reported rectangles. */
    data class CutoutCandidate(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerX: Int get() = (left + right) / 2
        val centerY: Int get() = (top + bottom) / 2
        val isEmpty: Boolean get() = right <= left || bottom <= top
    }

    @Suppress("DEPRECATION")
    fun resolve(
        context: Context,
        rootInsets: WindowInsets? = null,
        windowOriginX: Int = 0,
        windowOriginY: Int = 0,
    ): Position {
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = context.resources.displayMetrics.density.coerceAtLeast(0.1f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metricsPosition = runCatching {
                // Maximum metrics keep camera geometry stable in split-screen and match the overlay.
                val metrics = manager.maximumWindowMetrics
                val bounds = metrics.bounds
                val width = bounds.width().coerceAtLeast(1)
                val height = bounds.height().coerceAtLeast(1)
                val insets = metrics.windowInsets
                val cutout = selectCameraCutout(insets.displayCutout?.boundingRects.orEmpty(), width, height)
                    ?.let { Rect(it).apply { offset(bounds.left, bounds.top) } }
                val cutoutPath = publicCutoutPath(insets.displayCutout, cutout)
                val topInset = insets.getInsets(WindowInsets.Type.statusBars()).top
                val safeInsets = insets.getInsets(WindowInsets.Type.systemBars())
                Position(
                    screenWidthPx = width,
                    screenHeightPx = height,
                    cameraCenterXPx = cutout?.centerX()?.coerceIn(0, width) ?: width / 2,
                    cameraCenterYPx = cutout?.centerY()?.coerceIn(0, height) ?: topInset / 2,
                    cutoutBounds = cutout,
                    statusBarInsetTopPx = topInset,
                    density = density,
                    safeInsetLeftPx = safeInsets.left,
                    safeInsetRightPx = safeInsets.right,
                    safeInsetBottomPx = safeInsets.bottom,
                    cutoutPath = cutoutPath,
                )
            }.getOrNull()
            if (metricsPosition != null) {
                val insetSource = rootInsets?.takeIf { it.displayCutout != null }
                if (metricsPosition.cutoutBounds != null || insetSource == null) return metricsPosition

                // Some vendor builds publish cutout data only on the attached root insets.
                val fallbackCutout = selectCameraCutout(
                    insetSource.displayCutout?.boundingRects.orEmpty(),
                    metricsPosition.screenWidthPx,
                    metricsPosition.screenHeightPx,
                )?.let { Rect(it).apply { offset(windowOriginX, windowOriginY) } }
                if (fallbackCutout != null) {
                    val rootSafeInsets = insetSource.getInsets(WindowInsets.Type.systemBars())
                    return metricsPosition.copy(
                        cameraCenterXPx = fallbackCutout.centerX().coerceIn(0, metricsPosition.screenWidthPx),
                        cameraCenterYPx = fallbackCutout.centerY().coerceIn(0, metricsPosition.screenHeightPx),
                        cutoutBounds = fallbackCutout,
                        statusBarInsetTopPx = statusBarInsetTop(insetSource),
                        safeInsetLeftPx = rootSafeInsets.left,
                        safeInsetRightPx = rootSafeInsets.right,
                        safeInsetBottomPx = rootSafeInsets.bottom,
                        cutoutPath = publicCutoutPath(insetSource.displayCutout, fallbackCutout),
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
        val resourceNavigationBarHeight = navigationBarResourceHeight(context)

        // Android 9 and 10 expose cutout bounds on the attached view's root insets.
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
                    density = density,
                    safeInsetLeftPx = rootInsets?.systemWindowInsetLeft ?: 0,
                    safeInsetRightPx = rootInsets?.systemWindowInsetRight ?: 0,
                    safeInsetBottomPx = rootInsets?.systemWindowInsetBottom ?: 0,
                    cutoutPath = publicCutoutPath(rootInsets?.displayCutout, cutout),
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
                    density = density,
                    safeInsetLeftPx = rootInsets.systemWindowInsetLeft,
                    safeInsetRightPx = rootInsets.systemWindowInsetRight,
                    safeInsetBottomPx = rootInsets.systemWindowInsetBottom,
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
            density = density,
            safeInsetBottomPx = resourceNavigationBarHeight,
        )
    }

    private fun selectCameraCutout(rectangles: List<Rect>, screenWidthPx: Int, screenHeightPx: Int): Rect? =
        selectCameraCandidate(
            rectangles.map { CutoutCandidate(it.left, it.top, it.right, it.bottom) },
            screenWidthPx,
            screenHeightPx,
        )?.let { Rect(it.left, it.top, it.right, it.bottom) }

    /** Stable, pure front-cutout selection so placement does not depend on a device coordinate. */
    internal fun selectCameraCandidate(
        rectangles: List<CutoutCandidate>,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): CutoutCandidate? = rectangles.asSequence()
        .filterNot { it.isEmpty }
        .filter { it.right > 0 && it.bottom > 0 && it.left < screenWidthPx && it.top < screenHeightPx }
        .minByOrNull { rect ->
            if (screenWidthPx > screenHeightPx) {
                val verticalCenterDistance = abs(rect.centerY - screenHeightPx / 2)
                val leftEdgeScore = abs(rect.left) * 2 + verticalCenterDistance
                val rightEdgeScore = abs(screenWidthPx - rect.right) * 2 + verticalCenterDistance
                min(leftEdgeScore, rightEdgeScore)
            } else {
                abs(rect.centerX - screenWidthPx / 2) * 2 + abs(rect.top)
            }
        }

    /**
     * Android 15 exposes the vendor's actual cutout stencil. Keep only the selected camera shape;
     * older releases and vendor implementations without a path fall back to the reported bounds.
     */
    private fun publicCutoutPath(displayCutout: DisplayCutout?, cameraBounds: Rect?): Path? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM || displayCutout == null || cameraBounds == null) {
            return null
        }
        val reportedPath = runCatching { displayCutout.cutoutPath }.getOrNull() ?: return null
        return runCatching {
            val clip = Path().apply {
                addRect(RectF(cameraBounds), Path.Direction.CW)
            }
            Path(reportedPath).let { selectedPath ->
                if (selectedPath.op(clip, Path.Op.INTERSECT) && !selectedPath.isEmpty) selectedPath else null
            }
        }.getOrNull()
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

    private fun navigationBarResourceHeight(context: Context): Int {
        val navigationBarId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (navigationBarId > 0) runCatching {
            context.resources.getDimensionPixelSize(navigationBarId)
        }.getOrDefault(0) else 0
    }
}
