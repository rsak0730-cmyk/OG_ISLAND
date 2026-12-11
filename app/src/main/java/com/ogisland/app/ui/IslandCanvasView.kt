package com.ogisland.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.util.Log
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import com.ogisland.app.core.ActivityActionDispatcher
import com.ogisland.app.core.ActivityCoordinator
import com.ogisland.app.core.DragShareManager
import com.ogisland.app.core.GestureBehavior
import com.ogisland.app.core.IslandBoundsManager
import com.ogisland.app.core.IslandConfig
import com.ogisland.app.core.IslandSettings
import com.ogisland.app.core.MiniPillLayoutManager
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.ActivityPresentation
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.model.NotificationActionLabels
import com.ogisland.app.model.PixelStyle
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Canvas-rendered island shared by the live overlay and the Island Studio preview. */
class IslandCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private data class ActionHit(
        val bounds: RectF,
        val action: ActivityActionDispatcher.Action,
        val label: String? = null,
        val remoteInputActionIndex: Int? = null,
    )

    private var density = resources.displayMetrics.density
    private var scaledDensity = resources.displayMetrics.scaledDensity
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frameHandler = Handler(Looper.getMainLooper())
    private val configSource = IslandSettings(context)
    private var config: IslandConfig = configSource.snapshot()
    private var displayedActivities: List<IslandActivity> = emptyList()
    private var currentMainActivity: IslandActivity? = null
    private var secondaryActivities: List<IslandActivity> = emptyList()
    private val shapeRenderer = IslandShapeRenderer()
    private val cameraMaskRenderer = CameraMaskRenderer()
    private val contentLayoutManager = ContentLayoutManager()
    private val shapeBounds = RectF()
    private val idleGridBounds = RectF()
    private val idleLeftGridBounds = RectF()
    private val idleRightGridBounds = RectF()
    private val expandedContentLayout = ContentLayoutManager.ExpandedContentLayout()
    private val actionButtonBounds = RectF()
    private val touchableRegion = Region()
    private val touchableRegionClip = Region()
    private val touchableBounds = Rect()
    private var touchableInsetsListenerRegistered = false
    private var touchableInsetsReady = false
    private var touchableInsetsDirty = false
    private val touchableInsetsBridge = TouchableInsetsBridge { touchableRegion }
    private var activities: List<IslandActivity> = emptyList()
    private var previewMode = false
    private var selectedActivityId: String? = null
    private var expanded = false
    private var keepExpandedSpace = false
    private var quickControls = false
    private var dragHover = false
    private var screenActive = true
    private var morph = 0f
    private var lastInteractionTime = SystemClock.uptimeMillis()
    private var lastPixelStyle: PixelStyle? = null
    private var pixelTransitionStart = 0L
    private var pendingTap: Runnable? = null
    private var lastTapTime = 0L
    private var lastTapItemId: String? = null
    private var downX = 0f
    private var downY = 0f
    private var downMiniId: String? = null
    private var miniDragged = false
    private var downAction: ActionHit? = null
    private var longPressHandled = false
    private var progressSeekX: Float? = null
    private var heightChangeListener: (() -> Unit)? = null
    private var accessibilityAnnouncement = "Camera-aligned Dynamic Island"
    private var cameraCutoutBounds: RectF? = null
    private var cameraCutoutPath: Path? = null
    private var cameraPillCenterXPx: Float? = null
    private var previewPillTopPx: Float? = null
    private var expandedMiniListRequested = false
    private var miniPageStart = 0
    private val miniPageHistory = ArrayList<Int>()
    private var overflowHitBounds: RectF? = null
    private var backHitBounds: RectF? = null
    private var downMiniOverflow = false
    private var downMiniBack = false
    private var previewRenderScale = 1f
    private val actionHits = ArrayList<ActionHit>(4)
    private val miniHits = LinkedHashMap<String, RectF>()
    private var progressHit: RectF? = null
    private val animationController = AnimationController { frameTimeMs ->
        val collapseDelaySeconds = config.collapseSecondsFor(mainItem()?.kind)
        if (collapseDelaySeconds > 0 && expanded && !quickControls && !hasPersistentPriorityActivity()) {
            val deadline = collapseDelaySeconds * 1_000L
            if (frameTimeMs - lastInteractionTime >= deadline) setExpanded(false)
        }
        invalidate()
    }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = accessibilityAnnouncement
        setLayerType(LAYER_TYPE_HARDWARE, null)
        animationController.setFrameDelay(config.quality.frameDelayMs)
    }

    fun setPreviewMode(preview: Boolean) {
        previewMode = preview
        if (preview) {
            expanded = false
            keepExpandedSpace = false
            quickControls = false
            morph = 0f
            activities = emptyList()
            displayedActivities = emptyList()
            currentMainActivity = null
            secondaryActivities = emptyList()
            selectedActivityId = null
            expandedMiniListRequested = false
            miniPageStart = 0
            miniPageHistory.clear()
        }
        updateTouchableInsetsRegistration()
        syncAnimationState()
        invalidate()
    }

    fun setHeightChangeListener(listener: (() -> Unit)?) {
        heightChangeListener = listener
    }

    /** Stores cutout coordinates relative to this overlay window in physical pixels. */
    fun setCameraGeometry(cutoutBounds: Rect?, pillCenterXPx: Float? = null, cutoutPath: Path? = null) {
        cameraCutoutBounds = cutoutBounds?.let { RectF(it) }
        cameraCutoutPath = cutoutPath?.let { Path(it) }
        cameraPillCenterXPx = pillCenterXPx
        previewPillTopPx = null
        previewRenderScale = 1f
        cameraMaskRenderer.update(cameraCutoutBounds, density, cameraCutoutPath)
        touchableInsetsReady = false
        markTouchableInsetsDirty()
        requestLayout()
        invalidate()
    }

    /**
     * Maps the same display-space cutout and overlay placement into the Studio's scaled viewport.
     * All dp/sp drawing is scaled with this transform so preview proportions match the device.
     */
    fun setPreviewGeometry(
        cutoutBounds: RectF?,
        pillCenterXPx: Float,
        pillTopPx: Float,
        displayScale: Float,
        cutoutPath: Path? = null,
    ) {
        val scale = displayScale.coerceIn(0.05f, 1f)
        val bounds = cutoutBounds?.let(::RectF)
        val path = cutoutPath?.let { Path(it) }
        if (cameraCutoutBounds == bounds && cameraPillCenterXPx == pillCenterXPx &&
            previewPillTopPx == pillTopPx && previewRenderScale == scale
        ) {
            cameraCutoutPath = path
            cameraMaskRenderer.update(cameraCutoutBounds, density * previewRenderScale, cameraCutoutPath)
            return
        }
        cameraCutoutBounds = bounds
        cameraCutoutPath = path
        cameraPillCenterXPx = pillCenterXPx
        previewPillTopPx = pillTopPx
        previewRenderScale = scale
        cameraMaskRenderer.update(cameraCutoutBounds, density * previewRenderScale, cameraCutoutPath)
        requestLayout()
        invalidate()
    }

    fun refreshDisplayMetrics() {
        density = resources.displayMetrics.density
        scaledDensity = resources.displayMetrics.scaledDensity
        cameraMaskRenderer.update(cameraCutoutBounds, density * previewRenderScale, cameraCutoutPath)
        requestLayout()
        invalidate()
    }

    /** Measures compact geometry from the shared placement rules and detected camera bounds. */
    fun compactPillHeightPx(): Int = IslandBoundsManager.compactPillHeightPx(
        config.heightDp,
        cameraCutoutBounds?.height() ?: 0f,
        renderDensity(),
    )

    fun miniActivityCount(): Int = miniItems().size

    fun isMiniListExpandedForLayout(): Boolean = expandedMiniListRequested

    fun miniPageStartForLayout(): Int = miniPageStart

    fun hasMainActivityForLayout(): Boolean = mainItem() != null

    fun isExpandedForLayout(): Boolean = expanded || keepExpandedSpace || morph > 0.001f

    fun setActivities(items: List<IslandActivity>) {
        val oldId = mainItem()?.id
        val oldMiniIds = miniItems().map { it.id }
        activities = items
        displayedActivities = ActivityPresentation.groupNotifications(items)
        if (selectedActivityId != null && displayedActivities.none { it.id == selectedActivityId }) selectedActivityId = null
        val selectedIndex = displayedActivities.indexOfFirst { it.id == selectedActivityId }
        val urgentIndex = displayedActivities.indexOfFirst { it.kind == ActivityKind.CALL || it.kind == ActivityKind.ALERT || it.kind == ActivityKind.NAVIGATION }
        if (urgentIndex >= 0 && (selectedIndex < 0 || urgentIndex < selectedIndex)) selectedActivityId = displayedActivities[urgentIndex].id
        refreshPresentationSelection()
        if (oldMiniIds != miniItems().map { it.id }) {
            miniPageStart = 0
            miniPageHistory.clear()
            if (miniItems().isEmpty()) expandedMiniListRequested = false
        }
        markTouchableInsetsDirty()
        val newId = mainItem()?.id
        if (oldId != newId) {
            lastInteractionTime = SystemClock.uptimeMillis()
            lastPixelStyle = activities.firstOrNull { it.id == oldId }?.kind?.pixelStyle
            pixelTransitionStart = SystemClock.uptimeMillis()
        }
        val current = mainItem()
        accessibilityAnnouncement = current?.let { "${it.kind.label}: ${it.title}. Tap to expand." }
            ?: "OG Island idle. Tap to expand."
        contentDescription = accessibilityAnnouncement
        syncAnimationState()
        invalidate()
        heightChangeListener?.invoke()
    }

    fun applySettings() {
        config = configSource.snapshot()
        animationController.setFrameDelay(config.quality.frameDelayMs)
        lastInteractionTime = SystemClock.uptimeMillis()
        syncAnimationState()
        markTouchableInsetsDirty()
        invalidate()
        heightChangeListener?.invoke()
    }

    fun setScreenActive(active: Boolean) {
        screenActive = active
        syncAnimationState()
    }

    fun desiredWindowHeightPx(): Int = IslandBoundsManager.desiredWindowHeightPx(
        pillTopPx = pillTopInsetPx(),
        compactPillHeightPx = compactPillHeightPx(),
        cutoutBottomInWindowPx = cameraCutoutBounds?.bottom,
        miniActivityCount = miniItems().size,
        expanded = isExpandedForLayout(),
        densityScale = renderDensity(),
        miniPillsEnabled = config.miniPillsEnabled,
        expandedMiniList = expandedMiniListRequested,
        miniPageStart = miniPageStart,
    )

    private fun compactPillWidthPx(): Float = IslandBoundsManager.compactPillWidthPx(
        viewWidthPx = width.toFloat(),
        configuredWidthDp = config.widthDp,
        cameraWidthPx = cameraCutoutBounds?.width() ?: 0f,
        densityScale = renderDensity(),
    )

    private fun pillTopInsetPx(): Float = if (previewMode) previewPillTopPx ?: dp(TOP_INSET_DP) else 0f

    private fun pillCenterX(): Float = cameraPillCenterXPx ?: width / 2f

    private fun expandedContentOffsetPx(): Float = IslandBoundsManager.expandedContentOffsetPx(
        pillTopPx = pillTopInsetPx(),
        cutoutBottomInWindowPx = cameraCutoutBounds?.bottom,
        densityScale = renderDensity(),
        contentTopDp = EXPANDED_CONTENT_TOP_DP,
        cameraGapDp = CAMERA_CONTENT_GAP_DP,
    )

    private fun expandedPanelHeightPx(): Float = IslandBoundsManager.expandedPanelHeightPx(
        compactPillHeightPx = compactPillHeightPx(),
        contentOffsetPx = expandedContentOffsetPx(),
        densityScale = renderDensity(),
        panelHeightDp = EXPANDED_PANEL_HEIGHT_DP,
    )

    fun setExpanded(expand: Boolean, fromUser: Boolean = true) {
        if (previewMode) return
        if (expanded == expand && !animationController.hasMorphAnimation()) {
            if (fromUser) touchActivity()
            return
        }
        if (fromUser) touchActivity()
        if (!expand && fromUser) {
            expandedMiniListRequested = false
            miniPageStart = 0
            miniPageHistory.clear()
        }
        expanded = expand
        if (expand) quickControls = false
        keepExpandedSpace = expand || morph > 0.001f
        markTouchableInsetsDirty()
        heightChangeListener?.invoke()
        val start = morph
        val end = if (expand) 1f else 0f
        animationController.animateMorph(
            from = start,
            to = end,
            durationMs = if (expand) 400L else 340L,
            style = config.expansionStyle,
            onUpdate = { value ->
                morph = value.coerceIn(0f, 1.08f)
                markTouchableInsetsDirty()
                invalidate()
            },
            onEnd = {
                morph = end
                keepExpandedSpace = expand
                if (!expand) quickControls = false
                invalidate()
                heightChangeListener?.invoke()
                syncAnimationState()
            },
        )
        syncAnimationState()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = if (previewMode) MeasureSpec.getSize(heightMeasureSpec) else desiredWindowHeightPx()
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = mainItem()
        val compactHeight = compactPillHeightPx().toFloat()
        val expandedHeight = expandedPanelHeightPx()
        val morphProgress = morph.coerceIn(0f, 1f)
        val shapeHeight = compactHeight + (expandedHeight - compactHeight) * morphProgress
        val compactWidth = if (current == null) {
            IslandBoundsManager.minimalPillWidth(width.toFloat(), cameraCutoutBounds?.width() ?: 0f, renderDensity())
        } else {
            compactPillWidthPx()
        }
        val expandedAvailableWidth = (width.toFloat() - dp(8f)).coerceAtLeast(1f).coerceAtMost(width.toFloat())
        val expandedWidth = max(compactWidth, min(expandedAvailableWidth, dp(EXPANDED_PANEL_WIDTH_DP)))
        val shapeWidth = compactWidth + (expandedWidth - compactWidth) * morphProgress
        val top = pillTopInsetPx()
        val centerX = pillCenterX()
        val expandedCenterX = centerX.coerceIn(
            expandedWidth / 2f + dp(4f),
            width - expandedWidth / 2f - dp(4f),
        )
        val shapeCenterX = centerX + (expandedCenterX - centerX) * morphProgress
        shapeBounds.set(shapeCenterX - shapeWidth / 2f, top, shapeCenterX + shapeWidth / 2f, top + shapeHeight)
        val shape = shapeBounds
        val configuredRadius = dp(config.cornerRadiusDp.toFloat())
        val cutoutGrowth = (compactHeight - dp(config.heightDp.toFloat())).coerceAtLeast(0f)
        val compactRadius = if (cutoutGrowth > 0f) max(configuredRadius, compactHeight / 2f) else configuredRadius
        val radius = compactRadius + (dp(30f) - compactRadius) * morphProgress
        val contour = shapeRenderer.shapePath(shape, radius, cameraCutoutBounds, config, morphProgress, renderDensity())
        val phase = animationController.phase(config.animationSpeed)

        actionHits.clear()
        miniHits.clear()
        overflowHitBounds = null
        backHitBounds = null
        progressHit = null

        val frameSave = canvas.save()
        cameraMaskRenderer.clipOut(canvas)
        shapeRenderer.drawBackground(canvas, shape, contour, radius, current, config, renderDensity(), phase)
        val contentSave = canvas.save()
        canvas.clipPath(contour)
        if (morph < 0.82f) drawCompactContent(canvas, shape, current, (1f - morph / 0.82f).coerceIn(0f, 1f))
        if (morph > 0.08f) drawExpandedContent(canvas, shape, current, ((morph - 0.08f) / 0.92f).coerceIn(0f, 1f))
        if (dragHover) drawDragHint(canvas, shape, radius)
        canvas.restoreToCount(contentSave)
        shapeRenderer.drawBorder(canvas, shape, contour, config, renderDensity(), phase)
        if (config.miniPillsEnabled) drawMiniPills(canvas, shape.bottom + dp(MINI_TOP_GAP_DP), morph > 0.25f, shape.centerX())
        if (previewMode && activities.isEmpty()) drawPreviewLabel(canvas, shape)
        updateTouchableRegion(contour)
        if (touchableInsetsListenerRegistered && (!touchableInsetsReady || touchableInsetsDirty)) {
            touchableInsetsReady = true
            touchableInsetsDirty = false
            requestLayout()
        }
        canvas.restoreToCount(frameSave)
    }

    private fun updateTouchableRegion(contour: Path) {
        touchableRegion.setEmpty()
        shapeBounds.roundOut(touchableBounds)
        touchableRegionClip.set(touchableBounds)
        touchableRegion.setPath(contour, touchableRegionClip)
        miniHits.values.forEach { bounds ->
            bounds.roundOut(touchableBounds)
            touchableRegionClip.set(touchableBounds)
            touchableRegion.op(touchableRegionClip, Region.Op.UNION)
        }
        overflowHitBounds?.let { bounds ->
            bounds.roundOut(touchableBounds)
            touchableRegionClip.set(touchableBounds)
            touchableRegion.op(touchableRegionClip, Region.Op.UNION)
        }
        backHitBounds?.let { bounds ->
            bounds.roundOut(touchableBounds)
            touchableRegionClip.set(touchableBounds)
            touchableRegion.op(touchableRegionClip, Region.Op.UNION)
        }
        cameraMaskRenderer.excludeFrom(touchableRegion)
    }

    private fun drawCompactContent(canvas: Canvas, rect: RectF, item: IslandActivity?, alpha: Float) {
        if (alpha <= 0f) return
        val centerY = rect.centerY()
        val alphaValue = (alpha * 255).toInt()
        if (item == null) {
            if (config.idlePixelsEnabled) {
                drawIdlePixelBars(canvas, rect, centerY, alpha)
                val cutout = cameraCutoutBounds
                val rightPulse = cutout?.right?.plus(dp(11f)) ?: rect.centerX() + dp(47f)
                val leftPulse = cutout?.left?.minus(dp(11f)) ?: rect.centerX() + dp(47f)
                val pulseInset = dp(5f)
                val pulseX = if (rightPulse <= rect.right - pulseInset) rightPulse else leftPulse
                if (pulseX in (rect.left + pulseInset)..(rect.right - pulseInset)) {
                    paint.color = withAlpha(config.glowColor, alphaValue)
                    canvas.drawCircle(pulseX, centerY, dp(2f + 1.2f * abs(kotlin.math.sin(phase() * 2f * Math.PI).toFloat())), paint)
                }
            } else {
                drawMinimalIdleLabel(canvas, rect, centerY)
            }
            return
        }

        val layout = contentLayoutManager.compactActivity(
            bounds = rect,
            cameraBounds = cameraCutoutBounds,
            iconSizePx = dp(19f),
            hasProgress = item.progress != null,
            showVisualizer = item.progress == null && (item.kind == ActivityKind.MEDIA || item.kind == ActivityKind.CALL),
            densityScale = renderDensity(),
        )
        if (layout.hasIcon) drawActivityIcon(canvas, layout.iconBounds, item, alphaValue)
        val label = if (item.kind == ActivityKind.MEDIA) item.title else when (item.kind) {
            ActivityKind.TIMER, ActivityKind.STOPWATCH, ActivityKind.CHARGING -> item.detail.ifBlank { item.title }
            else -> item.title
        }
        if (layout.hasText) {
            drawLabel(canvas, label, layout.textLeft, centerY + dp(4f), 11f, withAlpha(Color.WHITE, alphaValue), true, layout.textMaxWidth)
        }
        if (layout.hasProgress) {
            paint.color = withAlpha(item.kind.accent, alphaValue)
            canvas.drawCircle(layout.progressCenterX, centerY, dp(2.5f), paint)
        }
        if (layout.hasPixels) {
            PixelMatrixEngine.draw(canvas, layout.pixelBounds, item.kind.pixelStyle, phase(), item.kind.accent, alpha * 0.9f)
        }
    }

    private fun drawIdlePixelBars(canvas: Canvas, rect: RectF, centerY: Float, alpha: Float) {
        val cutout = cameraCutoutBounds?.takeIf { RectF.intersects(it, rect) }
        if (cutout == null) {
            idleGridBounds.set(
                rect.centerX() - dp(28f),
                centerY - dp(12f),
                rect.centerX() + dp(20f),
                centerY + dp(12f),
            )
            PixelMatrixEngine.draw(canvas, idleGridBounds, config.pixelStyle, phase(), config.primaryColor, alpha)
            return
        }

        val edgePadding = dp(8f)
        val cameraGap = dp(4f)
        val gridTop = centerY - dp(11f)
        val gridBottom = centerY + dp(11f)
        val leftStart = rect.left + edgePadding
        val leftEnd = (cutout.left - cameraGap).coerceAtMost(rect.right - edgePadding)
        val rightStart = (cutout.right + cameraGap).coerceAtLeast(rect.left + edgePadding)
        val rightEnd = rect.right - edgePadding
        val minimumGridWidth = dp(14f)

        idleLeftGridBounds.set(leftStart, gridTop, leftEnd, gridBottom)
        idleRightGridBounds.set(rightStart, gridTop, rightEnd, gridBottom)
        if (idleLeftGridBounds.width() >= minimumGridWidth) {
            PixelMatrixEngine.draw(canvas, idleLeftGridBounds, config.pixelStyle, phase(), config.primaryColor, alpha)
        }
        if (idleRightGridBounds.width() >= minimumGridWidth) {
            PixelMatrixEngine.draw(canvas, idleRightGridBounds, config.pixelStyle, (phase() + 0.48f) % 1f, config.primaryColor, alpha)
        }
    }

    private fun drawMinimalIdleLabel(canvas: Canvas, bounds: RectF, centerY: Float) {
        val cutout = cameraCutoutBounds?.takeIf { RectF.intersects(it, bounds) }
        if (cutout == null) {
            drawLabel(canvas, "OG ISLAND", bounds.centerX(), centerY + dp(4f), 10f, Color.WHITE, true, bounds.width() - dp(28f), center = true)
            return
        }
        val sidePadding = dp(5f)
        idleLeftGridBounds.set(bounds.left + sidePadding, bounds.top, cutout.left - sidePadding, bounds.bottom)
        idleRightGridBounds.set(cutout.right + sidePadding, bounds.top, bounds.right - sidePadding, bounds.bottom)
        val lane = if (idleLeftGridBounds.width() >= idleRightGridBounds.width()) idleLeftGridBounds else idleRightGridBounds
        if (lane.width() >= dp(20f)) {
            drawLabel(canvas, "OG", lane.centerX(), centerY + dp(3.5f), 9f, Color.WHITE, true, lane.width(), center = true)
        } else if (lane.width() >= dp(3f)) {
            paint.color = withAlpha(config.glowColor, 230)
            canvas.drawCircle(lane.centerX(), centerY, dp(2f), paint)
        }
    }

    private fun drawExpandedContent(canvas: Canvas, rect: RectF, item: IslandActivity?, alpha: Float) {
        if (alpha <= 0f) return
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        val contentOffset = expandedContentOffsetPx()
        val layout = contentLayoutManager.expandedContent(expandedContentLayout, rect, contentOffset, renderDensity())
        if (quickControls && item != null) {
            drawLabel(canvas, "QUICK CONTROLS  ·  ${item.kind.label.uppercase()}", layout.safeBounds.left, layout.contentTop - dp(3f), 8f, withAlpha(config.primaryColor, a), true, layout.safeBounds.width())
        }
        if (item == null) {
            drawLabel(canvas, if (quickControls) "ISLAND CONTROLS" else "DEEP OCEAN NEON", layout.safeBounds.left, layout.contentTop + dp(9f), 11f, withAlpha(config.primaryColor, a), true, layout.safeBounds.width())
            layout.pixelBounds.set(layout.safeBounds.left, layout.contentTop + dp(23f), layout.safeBounds.right, layout.contentTop + dp(80f))
            PixelMatrixEngine.draw(canvas, layout.pixelBounds, config.pixelStyle, phase(), config.primaryColor, alpha)
            drawLabel(canvas, "Activities and settings stay on this device", layout.safeBounds.left, rect.bottom - dp(18f), 10f, withAlpha(0xFFB9C9D8.toInt(), a), false, layout.safeBounds.width())
            return
        }

        drawActivityIcon(canvas, layout.iconBounds, item, a)
        drawLabel(canvas, item.title, layout.titleLeft, layout.titleBaseline, 13f, withAlpha(Color.WHITE, a), true, layout.textMaxWidth)
        drawLabel(canvas, item.detail.ifBlank { item.kind.label }, layout.detailLeft, layout.detailBaseline, 10f, withAlpha(0xFFB5C5D5.toInt(), a), false, layout.textMaxWidth)

        val newStyle = item.kind.pixelStyle
        val oldStyle = lastPixelStyle
        val transition = ((SystemClock.uptimeMillis() - pixelTransitionStart) / 360f).coerceIn(0f, 1f)
        if (oldStyle != null && oldStyle != newStyle && transition < 1f) {
            PixelMatrixEngine.draw(canvas, layout.pixelBounds, oldStyle, phase(), item.kind.accent, alpha * (1f - transition))
        }
        PixelMatrixEngine.draw(canvas, layout.pixelBounds, newStyle, phase(), item.kind.accent, alpha * if (oldStyle == null || oldStyle == newStyle) 1f else transition)

        when (item.kind) {
            ActivityKind.MEDIA -> drawMediaDetails(canvas, item, alpha, layout)
            ActivityKind.TIMER -> drawTimerDetails(canvas, item, alpha, layout)
            ActivityKind.STOPWATCH -> drawStopwatchDetails(canvas, item, alpha, layout)
            ActivityKind.CALL -> drawNotificationDetails(canvas, item, alpha, isCall = true, layout = layout)
            ActivityKind.NOTIFICATION, ActivityKind.ALERT, ActivityKind.NAVIGATION,
            ActivityKind.DOWNLOAD, ActivityKind.FILE_TRANSFER, ActivityKind.SCREEN_RECORDING ->
                drawNotificationDetails(canvas, item, alpha, isCall = false, layout = layout)
            ActivityKind.CHARGING, ActivityKind.BLUETOOTH -> drawSystemDetails(canvas, item, alpha, layout)
        }
    }

    private fun drawMediaDetails(canvas: Canvas, item: IslandActivity, alpha: Float, layout: ContentLayoutManager.ExpandedContentLayout) {
        val track = layout.progressTrack
        paint.color = withAlpha(0xFF344354.toInt(), (alpha * 150).toInt())
        canvas.drawRoundRect(track, dp(2f), dp(2f), paint)
        val progress = item.progress?.coerceIn(0f, 1f) ?: 0f
        val currentWidth = progressSeekX?.let { (it - track.left).coerceIn(0f, track.width()) } ?: track.width() * progress
        val filled = RectF(track.left, track.top, track.left + currentWidth, track.bottom)
        paint.color = withAlpha(config.primaryColor, (alpha * 240).toInt())
        canvas.drawRoundRect(filled, dp(2f), dp(2f), paint)
        val canSeek = (item.mediaActions and PlaybackState.ACTION_SEEK_TO) != 0L
        if (canSeek && item.durationMs != null && item.durationMs > 0L) {
            progressHit = RectF(track.left - dp(4f), track.top - dp(8f), track.right + dp(4f), track.bottom + dp(8f))
        }
        val duration = item.durationMs
        if (duration != null && duration > 0L) {
            val seekTime = (duration * (currentWidth / track.width())).toLong()
            val seekText = "${formatTrackTime(seekTime)}     ${formatTrackTime(duration)}"
            drawLabel(canvas, seekText, layout.safeBounds.left, layout.progressTimeBaseline, 9f, withAlpha(0xFFB5C5D5.toInt(), (alpha * 235).toInt()), false, layout.safeBounds.width())
        }

        val controls = ArrayList<Triple<String, ActivityActionDispatcher.Action, Float>>(3)
        if ((item.mediaActions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L) {
            controls += Triple("‹‹", ActivityActionDispatcher.Action.PREVIOUS, 38f)
        }
        val supportsPlayPause = (item.mediaActions and PlaybackState.ACTION_PLAY_PAUSE) != 0L ||
            (item.isPlaying && (item.mediaActions and PlaybackState.ACTION_PAUSE) != 0L) ||
            (!item.isPlaying && (item.mediaActions and PlaybackState.ACTION_PLAY) != 0L)
        if (supportsPlayPause) {
            controls += Triple(if (item.isPlaying) "Ⅱ" else "▶", ActivityActionDispatcher.Action.PLAY_PAUSE, 46f)
        }
        if ((item.mediaActions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L) {
            controls += Triple("››", ActivityActionDispatcher.Action.NEXT, 38f)
        }
        val buttonY = layout.actionArea.centerY()
        if (controls.isEmpty()) {
            drawLabel(canvas, "Playback controls not published by this app", layout.actionArea.centerX(), buttonY + dp(3f), 9f, withAlpha(0xFF91A5B9.toInt(), (alpha * 230).toInt()), false, layout.actionArea.width(), center = true)
        } else {
            val spacing = dp(58f)
            val startX = layout.safeBounds.centerX() - (controls.size - 1) * spacing / 2f
            controls.forEachIndexed { index, (label, action, size) ->
                val x = startX + index * spacing
                val half = dp(size / 2f)
                drawTextButton(
                    canvas,
                    x,
                    buttonY,
                    label,
                    size,
                    if (action == ActivityActionDispatcher.Action.PLAY_PAUSE) config.primaryColor else item.kind.accent,
                    alpha,
                    ActionHit(RectF(x - half, buttonY - half, x + half, buttonY + half), action),
                )
            }
        }
    }

    private fun drawTimerDetails(canvas: Canvas, item: IslandActivity, alpha: Float, layout: ContentLayoutManager.ExpandedContentLayout) {
        val detailLeft = layout.safeBounds.left + dp(41f)
        val textWidth = (layout.safeBounds.width() - dp(41f)).coerceAtLeast(0f)
        if (item.detail == "Timer complete") {
            drawLabel(canvas, "Finished", detailLeft, layout.infoBaseline - dp(2f), 16f, withAlpha(Color.WHITE, (alpha * 255).toInt()), true, textWidth)
            drawActionRow(canvas, layout, alpha, listOf(ActionSpec("Dismiss", ActivityActionDispatcher.Action.CANCEL)))
            return
        }
        val centerX = layout.safeBounds.left + dp(15f)
        val centerY = layout.infoBaseline - dp(7f)
        val radius = dp(15f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2.8f)
        paint.color = withAlpha(0xFF334456.toInt(), (alpha * 210).toInt())
        canvas.drawCircle(centerX, centerY, radius, paint)
        paint.color = withAlpha(item.kind.accent, (alpha * 245).toInt())
        val sweep = ((item.progress ?: 0f).coerceIn(0f, 1f) * 360f)
        canvas.drawArc(RectF(centerX - radius, centerY - radius, centerX + radius, centerY + radius), -90f, sweep, false, paint)
        paint.style = Paint.Style.FILL
        drawLabel(canvas, item.detail.substringBefore(" ·"), detailLeft, centerY + dp(5f), 16f, withAlpha(Color.WHITE, (alpha * 255).toInt()), true, textWidth)
        drawActionRow(canvas, layout, alpha, listOf(
            ActionSpec(if (item.isPlaying) "Pause" else "Resume", ActivityActionDispatcher.Action.PLAY_PAUSE),
            ActionSpec("+1 min", ActivityActionDispatcher.Action.ADD_TIME, value = 60L),
            ActionSpec("Cancel", ActivityActionDispatcher.Action.CANCEL),
        ))
    }

    private fun drawStopwatchDetails(canvas: Canvas, item: IslandActivity, alpha: Float, layout: ContentLayoutManager.ExpandedContentLayout) {
        drawLabel(canvas, item.detail.substringBefore(" ·"), layout.safeBounds.left, layout.infoBaseline - dp(2f), 18f, withAlpha(Color.WHITE, (alpha * 255).toInt()), true, layout.safeBounds.width())
        drawActionRow(canvas, layout, alpha, listOf(
            ActionSpec(if (item.isPlaying) "Pause" else "Resume", ActivityActionDispatcher.Action.PLAY_PAUSE),
            ActionSpec("Lap", ActivityActionDispatcher.Action.LAP),
            ActionSpec("Reset", ActivityActionDispatcher.Action.RESET),
        ))
    }

    private fun drawNotificationDetails(
        canvas: Canvas,
        item: IslandActivity,
        alpha: Float,
        isCall: Boolean,
        layout: ContentLayoutManager.ExpandedContentLayout,
    ) {
        val detail = item.detail.ifBlank { item.kind.label }
        drawLabel(canvas, detail, layout.safeBounds.left, layout.infoBaseline, 10f, withAlpha(0xFFD4E0EB.toInt(), (alpha * 235).toInt()), false, layout.safeBounds.width())
        val actions = if (isCall) callActions(item) else notificationActions(item)
        drawActionRow(canvas, layout, alpha, actions)
    }

    private fun callActions(item: IslandActivity): List<ActionSpec> {
        val labels = item.actionLabels
        val answer = labels.firstOrNull { it.contains("answer", true) || it.contains("accept", true) || it.contains("pickup", true) }
        val decline = labels.firstOrNull { it.contains("decline", true) || it.contains("reject", true) || it.contains("hang up", true) }
        return buildList {
            if (answer != null) add(ActionSpec("Answer", ActivityActionDispatcher.Action.ACCEPT))
            if (decline != null) add(ActionSpec("Decline", ActivityActionDispatcher.Action.DECLINE))
            item.remoteInputActions.firstOrNull()?.let { input ->
                if (size < 3) add(ActionSpec(input.title.take(12), ActivityActionDispatcher.Action.REPLY, remoteInputActionIndex = input.actionIndex))
            }
            if (size < 2 && item.hasContentIntent) add(ActionSpec("Open", ActivityActionDispatcher.Action.OPEN))
            if (size < 2 && item.canDismiss) add(ActionSpec("Dismiss", ActivityActionDispatcher.Action.DISMISS))
        }.take(3)
    }

    private fun notificationActions(item: IslandActivity): List<ActionSpec> {
        if (item.kind == ActivityKind.SCREEN_RECORDING && item.id == "local:screen_recording") {
            return buildList {
                if (item.isOngoing) {
                    add(ActionSpec("Stop", ActivityActionDispatcher.Action.CANCEL))
                } else {
                    if (item.recordingUri != null) add(ActionSpec("Open", ActivityActionDispatcher.Action.OPEN))
                    add(ActionSpec("Dismiss", ActivityActionDispatcher.Action.DISMISS))
                }
            }
        }
        if (item.kind == ActivityKind.DOWNLOAD && item.downloadId != null) {
            return buildList {
                if (item.isOngoing) {
                    add(ActionSpec("Cancel", ActivityActionDispatcher.Action.CANCEL))
                } else {
                    if (item.hasContentIntent) add(ActionSpec("Open", ActivityActionDispatcher.Action.OPEN))
                    add(ActionSpec("Dismiss", ActivityActionDispatcher.Action.DISMISS))
                }
            }
        }
        val result = ArrayList<ActionSpec>(3)
        item.remoteInputActions.firstOrNull()?.let { input ->
            result += ActionSpec(input.title.take(12), ActivityActionDispatcher.Action.REPLY, remoteInputActionIndex = input.actionIndex)
        }
        if (item.hasContentIntent && result.size < 3) result += ActionSpec("Open", ActivityActionDispatcher.Action.OPEN)
        val markRead = item.actionLabels.firstOrNull { NotificationActionLabels.isMarkRead(it) }
        if (markRead != null && result.size < 3) {
            result += ActionSpec(markRead.take(12), ActivityActionDispatcher.Action.NAMED_ACTION, namedAction = markRead)
        }
        if (item.canDismiss && result.size < 3) result += ActionSpec("Dismiss", ActivityActionDispatcher.Action.DISMISS)
        item.actionLabels.filterNot { it == markRead }.take((3 - result.size).coerceAtLeast(0)).forEach { label ->
            result += ActionSpec(label.take(12), ActivityActionDispatcher.Action.NAMED_ACTION, namedAction = label)
        }
        return result
    }

    private fun drawSystemDetails(canvas: Canvas, item: IslandActivity, alpha: Float, layout: ContentLayoutManager.ExpandedContentLayout) {
        drawLabel(canvas, item.detail.ifBlank { item.kind.label }, layout.safeBounds.left, layout.infoBaseline + dp(2f), 11f, withAlpha(0xFFD2E3EF.toInt(), (alpha * 255).toInt()), false, layout.safeBounds.width())
        val action = if (item.kind == ActivityKind.CHARGING) ActivityActionDispatcher.Action.BATTERY_SETTINGS else ActivityActionDispatcher.Action.BLUETOOTH_SETTINGS
        drawActionRow(canvas, layout, alpha, listOf(ActionSpec(if (item.kind == ActivityKind.CHARGING) "Battery settings" else "Bluetooth settings", action)))
    }

    private data class ActionSpec(
        val label: String,
        val action: ActivityActionDispatcher.Action,
        val value: Long = 0L,
        val namedAction: String? = null,
        val remoteInputActionIndex: Int? = null,
    )

    private fun drawActionRow(canvas: Canvas, layout: ContentLayoutManager.ExpandedContentLayout, alpha: Float, specs: List<ActionSpec>) {
        if (specs.isEmpty()) return
        specs.forEachIndexed { index, spec ->
            val button = contentLayoutManager.actionButtonBounds(
                actionButtonBounds,
                layout.actionArea,
                index,
                specs.size,
                renderDensity(),
            )
            paint.style = Paint.Style.FILL
            val fillOpacity = if (index == 0) 0.20f else 0.88f
            paint.color = withAlpha(if (index == 0) config.primaryColor else 0xFF172638.toInt(), (alpha * fillOpacity).toInt().coerceIn(30, 230))
            canvas.drawRoundRect(button, dp(12f), dp(12f), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(0.8f)
            paint.color = withAlpha(if (index == 0) config.primaryColor else 0xFF4A6074.toInt(), (alpha * 140).toInt())
            canvas.drawRoundRect(button, dp(12f), dp(12f), paint)
            paint.style = Paint.Style.FILL
            drawLabel(canvas, spec.label, button.centerX(), button.centerY() + dp(3.2f), 9.5f, withAlpha(Color.WHITE, (alpha * 250).toInt()), true, button.width() - dp(8f), center = true)
            actionHits += ActionHit(RectF(button), spec.action, spec.namedAction, spec.remoteInputActionIndex)
        }
    }

    private fun drawTextButton(canvas: Canvas, centerX: Float, centerY: Float, label: String, sizeDp: Float, color: Int, alpha: Float, hit: ActionHit) {
        paint.style = Paint.Style.FILL
        val fillOpacity = if (label == "▶" || label == "Ⅱ") 0.28f else 0.12f
        paint.color = withAlpha(color, (alpha * fillOpacity).toInt().coerceIn(36, 160))
        canvas.drawCircle(centerX, centerY, dp(sizeDp / 2f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(0.8f)
        paint.color = withAlpha(color, (alpha * 180).toInt())
        canvas.drawCircle(centerX, centerY, dp(sizeDp / 2f), paint)
        paint.style = Paint.Style.FILL
        drawLabel(canvas, label, centerX, centerY + dp(4f), if (label == "▶" || label == "Ⅱ") 15f else 11f, withAlpha(Color.WHITE, (alpha * 255).toInt()), true, dp(sizeDp), center = true)
        actionHits += hit
    }

    private fun drawMiniPills(canvas: Canvas, top: Float, expandedLayout: Boolean, centerX: Float) {
        val items = miniItems()
        val expandedList = expandedMiniListRequested && expandedLayout
        val layout = MiniPillLayoutManager.layout(
            itemCount = items.size,
            viewWidthPx = width.toFloat(),
            centerXPx = centerX,
            topPx = top,
            densityScale = renderDensity(),
            expanded = expandedLayout,
            showAll = expandedList,
            pageStart = if (expandedList) miniPageStart else 0,
        )
        layout.cells.forEach { cell ->
            val bounds = cell.bounds
            val rect = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
            when (cell.kind) {
                MiniPillLayoutManager.CellKind.ACTIVITY -> {
                    val item = cell.itemIndex?.let(items::getOrNull) ?: return@forEach
                    drawMiniActivityPill(canvas, rect, item)
                    miniHits[item.id] = RectF(rect)
                }
                MiniPillLayoutManager.CellKind.MORE -> {
                    drawMiniControlPill(canvas, rect, "+${layout.measurement.overflowCount} more", isBack = false)
                    overflowHitBounds = RectF(rect)
                }
                MiniPillLayoutManager.CellKind.BACK -> {
                    drawMiniControlPill(canvas, rect, "← Back", isBack = true)
                    backHitBounds = RectF(rect)
                }
            }
        }
    }

    private fun drawMiniActivityPill(canvas: Canvas, rect: RectF, item: IslandActivity) {
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(0xFF0A1320.toInt(), 242)
        canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(0.8f)
        paint.color = withAlpha(item.kind.accent, 180)
        canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
        paint.style = Paint.Style.FILL

        val iconRect = RectF(rect.left + dp(7f), rect.centerY() - dp(7f), rect.left + dp(21f), rect.centerY() + dp(7f))
        drawActivityIcon(canvas, iconRect, item, 255)
        val hasStatusIndicator = item.isPlaying || item.isOngoing
        val miniLabel = if (item.notificationGroupSize > 1) "${item.shortLabel} ${item.notificationGroupSize}" else item.shortLabel
        val textSize = if (rect.width() < dp(88f)) 8f else 9f
        drawLabel(
            canvas,
            miniLabel,
            rect.left + dp(26f),
            rect.centerY() + dp(3.5f),
            textSize,
            Color.WHITE,
            true,
            MiniPillLayoutManager.labelMaxWidthPx(rect.width(), renderDensity(), hasStatusIndicator),
        )
        if (hasStatusIndicator) drawMiniStatusIndicator(canvas, rect, item.kind.accent)
    }

    private fun drawMiniStatusIndicator(canvas: Canvas, rect: RectF, accent: Int) {
        val centerX = rect.right - dp(7f)
        val centerY = rect.centerY()
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(accent, 235)
        canvas.drawCircle(centerX, centerY, dp(2f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(0.7f)
        paint.color = withAlpha(accent, 135)
        canvas.drawCircle(centerX, centerY, dp(3.4f), paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawMiniControlPill(canvas: Canvas, rect: RectF, label: String, isBack: Boolean) {
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(if (isBack) 0xFF172638.toInt() else 0xFF132234.toInt(), 248)
        canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(0.9f)
        paint.color = withAlpha(if (isBack) config.secondaryColor else config.primaryColor, if (isBack) 155 else 185)
        canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
        paint.style = Paint.Style.FILL
        drawLabel(canvas, label, rect.centerX(), rect.centerY() + dp(3.5f), 9f, Color.WHITE, true, rect.width() - dp(8f), center = true)
    }

    private fun drawActivityIcon(canvas: Canvas, rect: RectF, item: IslandActivity, alpha: Int) {
        val drawable = item.icon
        if (drawable != null) {
            val save = canvas.save()
            val clip = Path().apply { addRoundRect(rect, min(rect.width(), rect.height()) * 0.35f, min(rect.width(), rect.height()) * 0.35f, Path.Direction.CW) }
            canvas.clipPath(clip)
            drawable.alpha = alpha
            drawable.setBounds(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
            runCatching { drawable.draw(canvas) }
            canvas.restoreToCount(save)
            return
        }
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(item.kind.accent, alpha)
        when (item.kind) {
            ActivityKind.MEDIA -> {
                canvas.drawCircle(rect.centerX(), rect.centerY(), min(rect.width(), rect.height()) * 0.46f, paint)
                paint.color = withAlpha(Color.WHITE, alpha)
                canvas.drawCircle(rect.centerX(), rect.centerY(), min(rect.width(), rect.height()) * 0.14f, paint)
            }
            ActivityKind.TIMER, ActivityKind.STOPWATCH -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.6f)
                canvas.drawCircle(rect.centerX(), rect.centerY(), min(rect.width(), rect.height()) * 0.4f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawLine(rect.centerX(), rect.centerY(), rect.centerX(), rect.top + rect.height() * 0.22f, paint)
                canvas.drawLine(rect.centerX(), rect.centerY(), rect.right - rect.width() * 0.22f, rect.centerY(), paint)
            }
            ActivityKind.CHARGING -> {
                val bolt = Path().apply {
                    moveTo(rect.centerX() + rect.width() * 0.05f, rect.top)
                    lineTo(rect.left + rect.width() * 0.25f, rect.centerY())
                    lineTo(rect.centerX() - rect.width() * 0.05f, rect.centerY())
                    lineTo(rect.centerX() - rect.width() * 0.05f, rect.bottom)
                    lineTo(rect.right - rect.width() * 0.25f, rect.centerY())
                    lineTo(rect.centerX() + rect.width() * 0.05f, rect.centerY())
                    close()
                }
                canvas.drawPath(bolt, paint)
            }
            else -> canvas.drawRoundRect(rect, dp(4f), dp(4f), paint)
        }
        paint.style = Paint.Style.FILL
    }

    private fun drawDragHint(canvas: Canvas, rect: RectF, radius: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2f)
        paint.color = withAlpha(config.glowColor, (170 + 60 * abs(kotlin.math.sin(phase() * 2f * Math.PI).toFloat())).toInt())
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.style = Paint.Style.FILL
        drawLabel(canvas, "Drop to share", rect.centerX(), rect.bottom - dp(13f), 10f, Color.WHITE, true, rect.width() - dp(20f), center = true)
    }

    private fun drawPreviewLabel(canvas: Canvas, rect: RectF) {
        drawLabel(canvas, "LIVE PREVIEW", rect.centerX(), rect.bottom + dp(24f), 9f, withAlpha(config.primaryColor, 220), true, width - dp(18f), center = true)
        drawLabel(canvas, "The camera-aligned pill appears here", rect.centerX(), rect.bottom + dp(42f), 9f, 0xFF94A8B8.toInt(), false, width - dp(18f), center = true)
    }

    private fun drawLabel(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        textSp: Float,
        color: Int,
        bold: Boolean,
        maxWidth: Float,
        center: Boolean = false,
    ) {
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = color
        paint.textSize = textSp * scaledDensity * previewRenderScale
        paint.typeface = if (bold) android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        else android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        val display = TextUtils.ellipsize(text, android.text.TextPaint(paint), maxWidth, TextUtils.TruncateAt.END).toString()
        val drawX = if (center) x - paint.measureText(display) / 2f else x
        canvas.drawText(display, drawX, baseline, paint)
    }

    private fun displayActivities(): List<IslandActivity> = displayedActivities

    private fun mainItem(): IslandActivity? = currentMainActivity

    private fun miniItems(): List<IslandActivity> = secondaryActivities

    private fun refreshPresentationSelection() {
        currentMainActivity = displayedActivities.firstOrNull { it.id == selectedActivityId } ?: displayedActivities.firstOrNull()
        val mainId = currentMainActivity?.id
        secondaryActivities = if (mainId == null) emptyList() else displayedActivities.filter { it.id != mainId }
    }

    private fun hasPersistentPriorityActivity(): Boolean = activities.any {
        it.isPersistent && (it.kind == ActivityKind.CALL || it.kind == ActivityKind.NAVIGATION || it.kind == ActivityKind.SCREEN_RECORDING)
    }

    private fun phase(): Float = animationController.phase(config.animationSpeed)

    private fun renderDensity(): Float = density * previewRenderScale

    private fun markTouchableInsetsDirty() {
        touchableInsetsDirty = true
    }

    private fun updateTouchableInsetsRegistration() {
        if (!isAttachedToWindow) return
        if (!previewMode && !touchableInsetsListenerRegistered) {
            touchableInsetsListenerRegistered = touchableInsetsBridge.register(viewTreeObserver)
            touchableInsetsReady = false
        } else if (previewMode && touchableInsetsListenerRegistered) {
            touchableInsetsBridge.unregister()
            touchableInsetsListenerRegistered = false
        }
    }

    private fun updateTouchableInsetsRegistrationOnDetach() {
        if (!touchableInsetsListenerRegistered) return
        touchableInsetsBridge.unregister()
        touchableInsetsListenerRegistered = false
    }

    private fun syncAnimationState() {
        val hasContinuousVisuals = config.animationSpeed > 0f &&
            IslandShapeRenderer.needsContinuousFrames(config.borderStyle)
        val shouldRun = screenActive &&
            windowVisibility == VISIBLE &&
            isAttachedToWindow &&
            (hasContinuousVisuals || animationController.hasMorphAnimation())
        animationController.setActive(shouldRun)
    }

    private fun touchActivity() {
        lastInteractionTime = SystemClock.uptimeMillis()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateTouchableInsetsRegistration()
        syncAnimationState()
    }

    override fun onDetachedFromWindow() {
        updateTouchableInsetsRegistrationOnDetach()
        animationController.setActive(false)
        frameHandler.removeCallbacks(longPressRunnable)
        pendingTap?.let(frameHandler::removeCallbacks)
        pendingTap = null
        heightChangeListener = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimationState()
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.contentDescription = accessibilityAnnouncement
        info.isClickable = true
        info.isFocusable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (previewMode) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!IslandBoundsManager.containsTouchPoint(event.x, event.y, touchableRegion)) return false
                downX = event.x
                downY = event.y
                downMiniOverflow = overflowHitBounds?.contains(event.x, event.y) == true
                downMiniBack = backHitBounds?.contains(event.x, event.y) == true
                downMiniId = if (downMiniOverflow || downMiniBack) null else {
                    miniHits.entries.firstOrNull { it.value.contains(event.x, event.y) }?.key
                }
                miniDragged = false
                downAction = actionHits.firstOrNull { it.bounds.contains(event.x, event.y) }
                longPressHandled = false
                progressSeekX = null
                touchActivity()
                if (downAction == null && !downMiniOverflow && !downMiniBack) {
                    frameHandler.removeCallbacks(longPressRunnable)
                    frameHandler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downAction == null && (abs(event.x - downX) > dp(8f) || abs(event.y - downY) > dp(8f))) {
                    frameHandler.removeCallbacks(longPressRunnable)
                }
                if (downMiniId != null && abs(event.x - downX) > dp(36f) && abs(event.y - downY) < dp(28f)) {
                    ActivityCoordinator.moveActivity(downMiniId!!, if (event.x > downX) 1 else -1)
                    miniDragged = true
                    downMiniId = null
                    touchActivity()
                    invalidate()
                    return true
                }
                if (progressHit?.contains(downX, downY) == true && expanded) {
                    progressSeekX = event.x
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                frameHandler.removeCallbacks(longPressRunnable)
                downMiniOverflow = false
                downMiniBack = false
                downMiniId = null
                downAction = null
                return true
            }
            MotionEvent.ACTION_UP -> {
                frameHandler.removeCallbacks(longPressRunnable)
                val deltaX = event.x - downX
                val deltaY = event.y - downY
                if (miniDragged) return true
                if (downMiniOverflow) {
                    val hit = overflowHitBounds
                    downMiniOverflow = false
                    if (hit?.contains(event.x, event.y) == true) handleMiniOverflowTap()
                    return true
                }
                if (downMiniBack) {
                    val hit = backHitBounds
                    downMiniBack = false
                    if (hit?.contains(event.x, event.y) == true) handleMiniBackTap()
                    return true
                }
                val item = downMiniId?.let { id -> displayActivities().firstOrNull { it.id == id } } ?: mainItem()
                val seekRect = progressHit
                if (seekRect?.contains(downX, downY) == true && item?.kind == ActivityKind.MEDIA && item.durationMs != null && item.durationMs > 0L) {
                    val position = (((event.x - seekRect.left) / seekRect.width()).coerceIn(0f, 1f) * item.durationMs).toLong()
                    ActivityActionDispatcher.perform(context, item, ActivityActionDispatcher.Action.SEEK, position)
                    progressSeekX = null
                    return true
                }
                if (downAction != null) {
                    val hit = downAction!!
                    downAction = null
                    if (!hit.bounds.contains(event.x, event.y)) return true
                    ActivityActionDispatcher.perform(
                        context,
                        item,
                        hit.action,
                        namedAction = hit.label,
                        remoteInputActionIndex = hit.remoteInputActionIndex,
                    )
                    touchActivity()
                    invalidate()
                    return true
                }
                if (longPressHandled) return true
                if (abs(deltaX) > dp(42f) || abs(deltaY) > dp(42f)) {
                    pendingTap?.let(frameHandler::removeCallbacks)
                    pendingTap = null
                    val horizontal = abs(deltaX) >= abs(deltaY)
                    val behavior = if (horizontal) config.horizontalSwipeGesture else config.verticalSwipeGesture
                    val direction = when {
                        horizontal && deltaX < 0f -> 1
                        horizontal -> -1
                        deltaY > 0f -> 1
                        else -> -1
                    }
                    performGesture(behavior, direction, item)
                    return true
                }
                if (!IslandBoundsManager.containsTouchPoint(event.x, event.y, touchableRegion)) return true
                if (downMiniId != null && miniHits[downMiniId]?.contains(event.x, event.y) != true) return true
                if (downMiniId == null && miniHits.values.any { it.contains(event.x, event.y) }) return true
                val targetId = downMiniId ?: mainItem()?.id
                val now = SystemClock.uptimeMillis()
                if (pendingTap != null && lastTapItemId == targetId && now - lastTapTime <= DOUBLE_TAP_MS) {
                    pendingTap?.let(frameHandler::removeCallbacks)
                    pendingTap = null
                    if (downMiniId != null && item != null) selectActivity(item)
                    performGesture(config.doubleTapGesture, target = item)
                } else {
                    scheduleTap(targetId, downMiniId != null)
                }
                return true
            }
        }
        return true
    }

    private fun handleMiniOverflowTap() {
        pendingTap?.let(frameHandler::removeCallbacks)
        pendingTap = null
        lastTapItemId = null
        val wasExpanded = expanded && !animationController.hasMorphAnimation()
        if (!expandedMiniListRequested) {
            expandedMiniListRequested = true
            miniPageStart = 0
            miniPageHistory.clear()
            if (wasExpanded) refreshMiniListLayout() else setExpanded(true)
            announceForAccessibility("Showing the expanded activity list")
            return
        }
        val measurement = MiniPillLayoutManager.measure(
            itemCount = miniItems().size,
            expanded = true,
            showAll = true,
            pageStart = miniPageStart,
        )
        val nextPage = measurement.nextPageStart ?: return
        miniPageHistory += miniPageStart
        miniPageStart = nextPage
        refreshMiniListLayout()
        announceForAccessibility("Showing more activities")
    }

    private fun handleMiniBackTap() {
        if (!expandedMiniListRequested || miniPageHistory.isEmpty()) return
        pendingTap?.let(frameHandler::removeCallbacks)
        pendingTap = null
        lastTapItemId = null
        miniPageStart = miniPageHistory.removeAt(miniPageHistory.lastIndex)
        refreshMiniListLayout()
        announceForAccessibility("Returned to the previous activity page")
    }

    private fun refreshMiniListLayout() {
        markTouchableInsetsDirty()
        requestLayout()
        invalidate()
        heightChangeListener?.invoke()
    }

    private val longPressRunnable = Runnable {
        longPressHandled = true
        val target = downMiniId?.let { id -> displayActivities().firstOrNull { it.id == id } } ?: mainItem()
        if (downMiniId != null && target != null) selectActivity(target)
        performGesture(config.longPressGesture, target = target)
    }

    private fun scheduleTap(itemId: String?, mini: Boolean) {
        pendingTap?.let(frameHandler::removeCallbacks)
        lastTapTime = SystemClock.uptimeMillis()
        lastTapItemId = itemId
        val behavior = config.tapGesture
        val runnable = Runnable {
            pendingTap = null
            val target = itemId?.let { id -> displayActivities().firstOrNull { it.id == id } } ?: mainItem()
            if (mini && target != null) selectActivity(target)
            performGesture(behavior, target = target)
        }
        pendingTap = runnable
        frameHandler.postDelayed(runnable, DOUBLE_TAP_MS)
    }

    private fun selectActivity(activity: IslandActivity) {
        if (selectedActivityId == activity.id) return
        lastPixelStyle = mainItem()?.kind?.pixelStyle
        selectedActivityId = activity.id
        refreshPresentationSelection()
        if (expandedMiniListRequested) {
            miniPageStart = 0
            miniPageHistory.clear()
        }
        markTouchableInsetsDirty()
        pixelTransitionStart = SystemClock.uptimeMillis()
        heightChangeListener?.invoke()
        invalidate()
    }

    private fun performGesture(behavior: GestureBehavior, direction: Int = 0, target: IslandActivity? = mainItem()) {
        touchActivity()
        when (behavior) {
            GestureBehavior.NONE -> Unit
            GestureBehavior.TOGGLE_EXPANSION -> setExpanded(!expanded)
            GestureBehavior.OPEN_ACTIVITY -> {
                if (target != null) ActivityActionDispatcher.perform(context, target, ActivityActionDispatcher.Action.OPEN)
                else launchStudio()
            }
            GestureBehavior.QUICK_CONTROLS -> {
                if (!expanded) setExpanded(true)
                quickControls = true
                invalidate()
                announceForAccessibility("Quick controls")
            }
            GestureBehavior.SWITCH_ACTIVITY -> switchActivity(if (direction == 0) 1 else direction)
            GestureBehavior.EXPAND_COLLAPSE -> setExpanded(if (direction == 0) !expanded else direction > 0)
        }
    }

    private fun switchActivity(direction: Int) {
        val displayed = displayActivities()
        if (displayed.isEmpty()) return
        val current = displayed.indexOfFirst { it.id == (selectedActivityId ?: mainItem()?.id) }.coerceAtLeast(0)
        val next = (current + direction + displayed.size) % displayed.size
        lastPixelStyle = mainItem()?.kind?.pixelStyle
        selectedActivityId = displayed[next].id
        refreshPresentationSelection()
        markTouchableInsetsDirty()
        pixelTransitionStart = SystemClock.uptimeMillis()
        touchActivity()
        invalidate()
        heightChangeListener?.invoke()
    }

    private fun launchStudio() {
        runCatching {
            context.startActivity(Intent(context, com.ogisland.app.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onDragEvent(event: DragEvent): Boolean {
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                if (!DragShareManager.accepts(event.clipDescription)) return false
                dragHover = true
                setExpanded(true)
                invalidate()
                return true
            }
            DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_LOCATION -> {
                dragHover = DragShareManager.accepts(event.clipDescription)
                invalidate()
                return dragHover
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                dragHover = false
                invalidate()
                return true
            }
            DragEvent.ACTION_DROP -> {
                dragHover = false
                val shared = DragShareManager.shareFromDrop(this, event)
                if (shared) announceForAccessibility("Share sheet opened")
                invalidate()
                return shared
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                dragHover = false
                invalidate()
                return true
            }
        }
        return super.onDragEvent(event)
    }

    private fun dp(value: Float): Float = value * density * previewRenderScale

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun blend(first: Int, second: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(first) + (Color.red(second) - Color.red(first)) * t).toInt(),
            (Color.green(first) + (Color.green(second) - Color.green(first)) * t).toInt(),
            (Color.blue(first) + (Color.blue(second) - Color.blue(first)) * t).toInt(),
        )
    }

    private fun formatTrackTime(milliseconds: Long): String {
        val seconds = milliseconds.coerceAtLeast(0L) / 1_000L
        return String.format("%d:%02d", seconds / 60L, seconds % 60L)
    }

    companion object {
        private const val TOP_INSET_DP = 2f
        private const val CAMERA_CONTENT_GAP_DP = 8f
        private const val EXPANDED_CONTENT_TOP_DP = 15f
        private const val EXPANDED_PANEL_HEIGHT_DP = 150f
        private const val EXPANDED_PANEL_WIDTH_DP = 348f
        private const val MINI_HEIGHT_DP = 28f
        private const val MINI_TOP_GAP_DP = 8f
        private const val MINI_ROW_GAP_DP = 5f
        private const val LONG_PRESS_MS = 520L
        private const val DOUBLE_TAP_MS = 290L
    }
}

/**
 * Best-effort bridge to Android's hidden internal-insets callback. The public SDK deliberately
 * omits this API, so reflection keeps this project buildable against the supported SDK. Android
 * may restrict it at runtime; callers must not treat region pass-through as verified behavior.
 */
private class TouchableInsetsBridge(
    private val touchableRegion: () -> Region,
) {
    private data class Registration(
        val observer: ViewTreeObserver,
        val listener: Any,
        val removeMethod: Method,
    )

    private var registration: Registration? = null
    private var warningLogged = false

    fun register(observer: ViewTreeObserver): Boolean {
        if (registration != null) return true
        if (!observer.isAlive) return false

        return try {
            val listenerType = Class.forName(INTERNAL_INSETS_LISTENER)
            val infoType = Class.forName(INTERNAL_INSETS_INFO)
            val addMethod = ViewTreeObserver::class.java.getMethod(ADD_LISTENER_METHOD, listenerType)
            val removeMethod = ViewTreeObserver::class.java.getMethod(REMOVE_LISTENER_METHOD, listenerType)
            val setTouchableInsetsMethod = infoType.getMethod("setTouchableInsets", Int::class.javaPrimitiveType!!)
            val touchableRegionField = infoType.getField("touchableRegion")
            val listener = Proxy.newProxyInstance(
                listenerType.classLoader,
                arrayOf(listenerType),
            ) { proxy, method, args ->
                when (method.name) {
                    "onComputeInternalInsets" -> {
                        val info = args?.firstOrNull()
                        if (info != null) {
                            try {
                                setTouchableInsetsMethod.invoke(info, TOUCHABLE_INSETS_REGION)
                                (touchableRegionField.get(info) as? Region)?.set(touchableRegion())
                            } catch (failure: Exception) {
                                warnOnce("Android rejected the overlay touch-region callback; pass-through is not guaranteed.", failure)
                            }
                        }
                        null
                    }
                    "equals" -> proxy === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "OG Island touch-region callback"
                    else -> null
                }
            }
            addMethod.invoke(observer, listener)
            registration = Registration(observer, listener, removeMethod)
            true
        } catch (failure: Exception) {
            warnOnce("Android does not expose the overlay touch-region callback; pass-through is not guaranteed.", failure)
            false
        } catch (failure: LinkageError) {
            warnOnce("Android does not expose the overlay touch-region callback; pass-through is not guaranteed.", failure)
            false
        }
    }

    fun unregister() {
        val active = registration ?: return
        registration = null
        if (!active.observer.isAlive) return
        try {
            active.removeMethod.invoke(active.observer, active.listener)
        } catch (failure: Exception) {
            warnOnce("Unable to remove the overlay touch-region callback cleanly.", failure)
        }
    }

    private fun warnOnce(message: String, failure: Throwable) {
        if (warningLogged) return
        warningLogged = true
        Log.w(LOG_TAG, message, failure)
    }

    private companion object {
        private const val LOG_TAG = "OGIslandTouchRegion"
        private const val INTERNAL_INSETS_LISTENER = "android.view.ViewTreeObserver\$OnComputeInternalInsetsListener"
        private const val INTERNAL_INSETS_INFO = "android.view.ViewTreeObserver\$InternalInsetsInfo"
        private const val ADD_LISTENER_METHOD = "addOnComputeInternalInsetsListener"
        private const val REMOVE_LISTENER_METHOD = "removeOnComputeInternalInsetsListener"
        // InternalInsetsInfo.TOUCHABLE_INSETS_REGION in Android; hidden from the public SDK.
        private const val TOUCHABLE_INSETS_REGION = 3
    }
}
