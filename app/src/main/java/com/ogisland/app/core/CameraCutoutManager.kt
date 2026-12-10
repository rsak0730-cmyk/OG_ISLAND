package com.ogisland.app.core

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs

/** Resolves display cutout geometry and a status-bar fallback for the camera-anchored overlay. */
object CameraCutoutManager {
    data class Position(
        val screenWidthPx: Int,
        val screenHeightPx: Int,
        val cameraCenterXPx: Int,
        val cameraCenterYPx: Int,
        val cutoutBounds: Rect?,
        val statusBarInsetTopPx: Int,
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
            runCatching {
                val metrics = manager.currentWindowMetrics
                val bounds = metrics.bounds
                val insets = metrics.windowInsets
                val cutoutRects = insets.displayCutout?.boundingRects.orEmpty()
                val cutout = cutoutRects.minByOrNull { rect ->
                    // Prefer a centered camera area near the top without assuming a circular hole.
                    abs(rect.centerX() - bounds.width() / 2) * 2 + rect.top
                }
                val topInset = insets.getInsets(WindowInsets.Type.statusBars()).top
                if (cutout != null) {
                    return Position(
                        screenWidthPx = bounds.width(),
                        screenHeightPx = bounds.height(),
                        cameraCenterXPx = cutout.centerX().coerceIn(0, bounds.width()),
                        cameraCenterYPx = cutout.centerY().coerceIn(0, bounds.height()),
                        cutoutBounds = Rect(cutout),
                        statusBarInsetTopPx = topInset,
                    )
                }
                return Position(
                    screenWidthPx = bounds.width(),
                    screenHeightPx = bounds.height(),
                    cameraCenterXPx = bounds.width() / 2,
                    cameraCenterYPx = topInset / 2,
                    cutoutBounds = null,
                    statusBarInsetTopPx = topInset,
                )
            }
        }

        val displayMetrics = DisplayMetrics()
        manager.defaultDisplay.getRealMetrics(displayMetrics)
        val statusBarId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val resourceStatusBarHeight = if (statusBarId > 0) runCatching {
            context.resources.getDimensionPixelSize(statusBarId)
        }.getOrDefault(0) else 0

        // Android 9 and 10 expose the real display cutout through the attached overlay's insets.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val topInset = rootInsets?.systemWindowInsetTop ?: resourceStatusBarHeight
            val cutout = rootInsets?.displayCutout?.boundingRects.orEmpty().minByOrNull { rect ->
                abs(rect.centerX() - displayMetrics.widthPixels / 2) * 2 + rect.top
            }
            if (cutout != null) {
                val screenCutout = Rect(cutout).apply { offset(windowOriginX, windowOriginY) }
                return Position(
                    screenWidthPx = displayMetrics.widthPixels,
                    screenHeightPx = displayMetrics.heightPixels,
                    cameraCenterXPx = screenCutout.centerX().coerceIn(0, displayMetrics.widthPixels),
                    cameraCenterYPx = screenCutout.centerY().coerceIn(0, displayMetrics.heightPixels),
                    cutoutBounds = screenCutout,
                    statusBarInsetTopPx = topInset,
                )
            }
            if (rootInsets != null) {
                return Position(
                    screenWidthPx = displayMetrics.widthPixels,
                    screenHeightPx = displayMetrics.heightPixels,
                    cameraCenterXPx = displayMetrics.widthPixels / 2,
                    cameraCenterYPx = topInset / 2,
                    cutoutBounds = null,
                    statusBarInsetTopPx = topInset,
                )
            }
        }

        return Position(
            screenWidthPx = displayMetrics.widthPixels,
            screenHeightPx = displayMetrics.heightPixels,
            cameraCenterXPx = displayMetrics.widthPixels / 2,
            cameraCenterYPx = resourceStatusBarHeight / 2,
            cutoutBounds = null,
            statusBarInsetTopPx = resourceStatusBarHeight,
        )
    }
}
