package com.ogisland.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.ogisland.app.core.ActivityActionDispatcher
import com.ogisland.app.core.ActivityCoordinator
import com.ogisland.app.core.BorderStyle
import com.ogisland.app.core.DragShareManager
import com.ogisland.app.core.ExpansionStyle
import com.ogisland.app.core.GestureBehavior
import com.ogisland.app.core.GlassFinish
import com.ogisland.app.core.IslandConfig
import com.ogisland.app.core.IslandSettings
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.ActivityPresentation
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.model.NotificationActionLabels
import com.ogisland.app.model.PixelStyle
import kotlin.math.abs
import kotlin.math.ceil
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
    private val matrix = Matrix()
    private val frameHandler = Handler(Looper.getMainLooper())
    private val configSource = IslandSettings(context)
    private var config: IslandConfig = configSource.snapshot()
    private var activities: List<IslandActivity> = emptyList()
    private var previewMode = false
    private var selectedActivityId: String? = null
    private var expanded = false
    private var keepExpandedSpace = false
    private var quickControls = false
    private var dragHover = false
    private var screenActive = true
    private var morph = 0f
    private var morphAnimator: ValueAnimator? = null
    private var animationRunning = false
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
    private var cameraPillCenterXPx: Float? = null
    private var previewPillTopPx: Float? = null
    private var previewRenderScale = 1f
    private val actionHits = ArrayList<ActionHit>(4)
    private val miniHits = LinkedHashMap<String, RectF>()
    private var progressHit: RectF? = null

    private val animationFrame = object : Runnable {
        override fun run() {
            if (!animationRunning || !screenActive || windowVisibility != VISIBLE || !isAttachedToWindow) {
                animationRunning = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val collapseDelaySeconds = config.collapseSecondsFor(mainItem()?.kind)
            if (collapseDelaySeconds > 0 && expanded && !quickControls && !hasPersistentPriorityActivity()) {
                val deadline = collapseDelaySeconds * 1_000L
                if (now - lastInteractionTime >= deadline) setExpanded(false)
            }
            invalidate()
            frameHandler.postDelayed(this, config.quality.frameDelayMs)
        }
    }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = accessibilityAnnouncement
        setLayerType(LAYER_TYPE_HARDWARE, null)
        startFrames()
    }

    fun setPreviewMode(preview: Boolean) {
        previewMode = preview
        if (preview) {
            expanded = false
            morph = 0f
            activities = emptyList()
        }
        invalidate()
    }

    fun setHeightChangeListener(listener: (() -> Unit)?) {
        heightChangeListener = listener
    }

    /** Stores cutout coordinates relative to this overlay window in physical pixels. */
    fun setCameraGeometry(cutoutBounds: Rect?, pillCenterXPx: Float? = null) {
        cameraCutoutBounds = cutoutBounds?.let { RectF(it) }
        cameraPillCenterXPx = pillCenterXPx
        previewPillTopPx = null
        previewRenderScale = 1f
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
    ) {
        val scale = displayScale.coerceIn(0.05f, 1f)
        val bounds = cutoutBounds?.let(::RectF)
        if (cameraCutoutBounds == bounds && cameraPillCenterXPx == pillCenterXPx &&
            previewPillTopPx == pillTopPx && previewRenderScale == scale
        ) return
        cameraCutoutBounds = bounds
        cameraPillCenterXPx = pillCenterXPx
        previewPillTopPx = pillTopPx
        previewRenderScale = scale
        requestLayout()
        invalidate()
    }

    fun refreshDisplayMetrics() {
        density = resources.displayMetrics.density
        scaledDensity = resources.displayMetrics.scaledDensity
        requestLayout()
        invalidate()
    }

    /** Preserves user sizing while ensuring the cutout itself is covered by the black-glass body. */
    fun compactPillHeightPx(): Int {
        val cutoutHeight = cameraCutoutBounds?.height() ?: 0f
        return ceil(max(dp(config.heightDp.toFloat()), cutoutHeight + dp(CAMERA_VERTICAL_PADDING_DP * 2f))).toInt()
    }

    fun setActivities(items: List<IslandActivity>) {
        val oldId = mainItem()?.id
        activities = items
        val displayed = displayActivities()
        if (selectedActivityId != null && displayed.none { it.id == selectedActivityId }) selectedActivityId = null
        val selectedIndex = displayed.indexOfFirst { it.id == selectedActivityId }
        val urgentIndex = displayed.indexOfFirst { it.kind == ActivityKind.CALL || it.kind == ActivityKind.ALERT || it.kind == ActivityKind.NAVIGATION }
        if (urgentIndex >= 0 && (selectedIndex < 0 || urgentIndex < selectedIndex)) selectedActivityId = displayed[urgentIndex].id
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
        invalidate()
        heightChangeListener?.invoke()
    }

    fun applySettings() {
        config = configSource.snapshot()
        lastInteractionTime = SystemClock.uptimeMillis()
        invalidate()
        heightChangeListener?.invoke()
    }

    fun setScreenActive(active: Boolean) {
        screenActive = active
        if (active) startFrames() else stopFrames()
    }

    fun desiredWindowHeightPx(): Int {
        val expandedNow = expanded || keepExpandedSpace || morph > 0.001f
        val mainHeight = if (expandedNow) expandedPanelHeightPx() else compactPillHeightPx().toFloat()
        val miniCount = if (config.miniPillsEnabled) miniItems().size else 0
        val rows = if (miniCount == 0) 0 else if (expandedNow) ceil(miniCount.coerceAtMost(6) / 3f).toInt() else 1
        val miniHeight = if (rows > 0) dp(rows * MINI_HEIGHT_DP + (rows - 1) * MINI_ROW_GAP_DP + MINI_TOP_GAP_DP) else 0f
        return ceil(pillTopInsetPx() + mainHeight + miniHeight + dp(BOTTOM_SPACE_DP)).toInt().coerceAtLeast(dp(48f).toInt())
    }

    private fun compactPillWidthPx(): Float {
        val cutoutWidth = cameraCutoutBounds?.width() ?: 0f
        val cameraAwareWidth = max(dp(config.widthDp.toFloat()), cutoutWidth + dp(CAMERA_SIDE_EXTENSION_DP * 2f))
        val availableWidth = (width.toFloat() - dp(12f)).coerceAtLeast(1f).coerceAtMost(width.toFloat())
        return min(cameraAwareWidth, availableWidth)
    }

    private fun pillTopInsetPx(): Float = if (previewMode) previewPillTopPx ?: dp(TOP_INSET_DP) else 0f

    private fun pillCenterX(): Float = cameraPillCenterXPx ?: width / 2f

    private fun expandedContentOffsetPx(): Float {
        val cutoutBottom = cameraCutoutBounds?.bottom ?: return 0f
        val contentTopBeforeCutout = pillTopInsetPx() + dp(EXPANDED_CONTENT_TOP_DP)
        val safeContentTop = cutoutBottom + dp(CAMERA_CONTENT_GAP_DP)
        return (safeContentTop - contentTopBeforeCutout).coerceAtLeast(0f)
    }

    private fun expandedPanelHeightPx(): Float =
        max(compactPillHeightPx().toFloat(), dp(EXPANDED_PANEL_HEIGHT_DP) + expandedContentOffsetPx())

    fun setExpanded(expand: Boolean, fromUser: Boolean = true) {
        if (previewMode) return
        if (expanded == expand && morphAnimator?.isRunning != true) {
            if (fromUser) touchActivity()
            return
        }
        if (fromUser) touchActivity()
        expanded = expand
        if (expand) quickControls = false
        keepExpandedSpace = expand || morph > 0.001f
        heightChangeListener?.invoke()
        morphAnimator?.cancel()
        val start = morph
        val end = if (expand) 1f else 0f
        val duration = if (expand) 400L else 340L
        val interpolator = when (config.expansionStyle) {
            ExpansionStyle.ELASTIC_STRETCH, ExpansionStyle.SPRING_MORPH -> OvershootInterpolator(0.8f)
            ExpansionStyle.MAGNETIC_EXPANSION -> OvershootInterpolator(0.35f)
            ExpansionStyle.RIPPLE_EXPANSION -> DecelerateInterpolator(1.5f)
            else -> DecelerateInterpolator(1.3f)
        }
        morphAnimator = ValueAnimator.ofFloat(start, end).apply {
            this.duration = duration
            this.interpolator = interpolator
            addUpdateListener {
                morph = (it.animatedValue as Float).coerceIn(0f, 1.08f)
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    morph = end
                    keepExpandedSpace = expand
                    if (!expand) quickControls = false
                    invalidate()
                    heightChangeListener?.invoke()
                }
            })
            start()
        }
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
        val shapeHeight = compactHeight + (expandedHeight - compactHeight) * morph.coerceIn(0f, 1f)
        val compactWidth = compactPillWidthPx()
        val expandedAvailableWidth = (width.toFloat() - dp(8f)).coerceAtLeast(1f).coerceAtMost(width.toFloat())
        val expandedWidth = max(compactWidth, min(expandedAvailableWidth, dp(EXPANDED_PANEL_WIDTH_DP)))
        val morphProgress = morph.coerceIn(0f, 1f)
        val shapeWidth = compactWidth + (expandedWidth - compactWidth) * morphProgress
        val top = pillTopInsetPx()
        val centerX = pillCenterX()
        val expandedCenterX = centerX.coerceIn(
            expandedWidth / 2f + dp(4f),
            width - expandedWidth / 2f - dp(4f),
        )
        val shapeCenterX = centerX + (expandedCenterX - centerX) * morphProgress
        val shape = RectF(shapeCenterX - shapeWidth / 2f, top, shapeCenterX + shapeWidth / 2f, top + shapeHeight)
        val configuredRadius = dp(config.cornerRadiusDp.toFloat())
        val cutoutGrowth = (compactHeight - dp(config.heightDp.toFloat())).coerceAtLeast(0f)
        val compactRadius = if (cutoutGrowth > 0f) max(configuredRadius, compactHeight / 2f) else configuredRadius
        val radius = compactRadius + (dp(30f) - compactRadius) * morph.coerceIn(0f, 1f)

        actionHits.clear()
        miniHits.clear()
        progressHit = null

        // Keep the physical display cutout visibly clear. The pill body wraps around it
        // instead of painting a solid capsule over the camera or drawing text through it.
        val cameraSave = canvas.save()
        cameraCutoutBounds?.takeIf { RectF.intersects(it, shape) }?.let { cutout ->
            val cameraMask = RectF(cutout).apply { inset(-dp(1.5f), -dp(1.5f)) }
            val cameraPath = buildCameraCutoutPath(cutout, cameraMask)
            canvas.clipOutPath(cameraPath)
        }
        drawGlass(canvas, shape, radius, current)
        drawBorder(canvas, shape, radius)
        if (morph < 0.82f) drawCompactContent(canvas, shape, current, (1f - morph / 0.82f).coerceIn(0f, 1f))
        if (morph > 0.08f) drawExpandedContent(canvas, shape, current, ((morph - 0.08f) / 0.92f).coerceIn(0f, 1f))
        if (dragHover) drawDragHint(canvas, shape, radius)
        canvas.restoreToCount(cameraSave)
        if (config.miniPillsEnabled) drawMiniPills(canvas, shape.bottom + dp(MINI_TOP_GAP_DP), morph > 0.25f, shape.centerX())
        if (previewMode && activities.isEmpty()) drawPreviewLabel(canvas, shape)
    }

    private fun drawGlass(canvas: Canvas, rect: RectF, radius: Float, activity: IslandActivity?) {
        val theme = config.theme
        val activityColor = activity?.let { blend(config.primaryColor, it.kind.accent, 0.12f) }
        val base = activityColor ?: theme.surface
        val alpha = (config.transparency * 255f).toInt().coerceIn(90, 255)
        val dark = if (config.glassFinish == GlassFinish.SMOKED) blend(base, Color.BLACK, 0.42f) else base
        val topColor = withAlpha(blend(dark, Color.WHITE, if (config.glassFinish == GlassFinish.SMOKED) 0.025f else 0.07f), alpha)
        val bottomColor = withAlpha(blend(dark, Color.BLACK, if (config.glassFinish == GlassFinish.SMOKED) 0.48f else 0.28f), alpha)
        paint.style = Paint.Style.FILL
        paint.shader = when (config.glassFinish) {
            GlassFinish.IRIDESCENT -> LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(topColor, withAlpha(config.primaryColor, alpha), withAlpha(config.secondaryColor, alpha), bottomColor),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
            else -> LinearGradient(rect.left, rect.top, rect.right, rect.bottom, topColor, bottomColor, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null

        val save = canvas.save()
        val clip = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.clipPath(clip)
        when (config.glassFinish) {
            GlassFinish.FROSTED -> {
                paint.shader = LinearGradient(
                    rect.left, rect.top, rect.left, rect.top + rect.height() * 0.54f,
                    intArrayOf(withAlpha(Color.WHITE, (34 * config.glowIntensity).toInt()), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
                )
                canvas.drawRect(rect, paint)
                paint.shader = null
                paint.color = withAlpha(Color.WHITE, (15 + 24 * config.glowIntensity).toInt())
                canvas.drawRoundRect(
                    RectF(rect.left + radius * 0.72f, rect.top + dp(2f), rect.right - radius * 0.72f, rect.top + dp(4f)),
                    dp(2f), dp(2f), paint,
                )
            }
            GlassFinish.IRIDESCENT -> {
                paint.shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    intArrayOf(
                        withAlpha(Color.WHITE, (24 * config.glowIntensity).toInt()),
                        withAlpha(config.glowColor, (52 * config.glowIntensity).toInt()),
                        withAlpha(config.secondaryColor, (34 * config.glowIntensity).toInt()),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.38f, 0.72f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(rect, paint)
                paint.shader = null
                paint.color = withAlpha(Color.WHITE, (30 * config.glowIntensity).toInt())
                val sheen = RectF(rect.left + radius * 0.8f, rect.top + dp(2f), rect.right - radius * 0.8f, rect.top + dp(3.5f))
                canvas.drawRoundRect(sheen, dp(2f), dp(2f), paint)
            }
            GlassFinish.LIQUID -> {
                val position = phase()
                val highlightX = rect.left + rect.width() * (0.18f + 0.64f * position)
                paint.shader = RadialGradient(
                    highlightX,
                    rect.top + rect.height() * 0.28f,
                    rect.width() * 0.8f,
                    intArrayOf(
                        withAlpha(Color.WHITE, (70 * config.glowIntensity).toInt()),
                        withAlpha(config.glowColor, (45 * config.glowIntensity).toInt()),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.34f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(rect, paint)
                paint.shader = null
                val streakLeft = highlightX - rect.width() * 0.15f
                paint.shader = LinearGradient(
                    streakLeft, rect.top, streakLeft + rect.width() * 0.3f, rect.top,
                    intArrayOf(Color.TRANSPARENT, withAlpha(Color.WHITE, (42 * config.glowIntensity).toInt()), Color.TRANSPARENT),
                    null,
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(RectF(rect.left, rect.top + dp(2f), rect.right, rect.top + dp(4f)), paint)
                paint.shader = null
            }
            GlassFinish.CRYSTAL -> {
                val leftFacet = Path().apply {
                    moveTo(rect.left, rect.top)
                    lineTo(rect.left + rect.width() * 0.45f, rect.top)
                    lineTo(rect.left + rect.width() * 0.27f, rect.bottom)
                    lineTo(rect.left, rect.bottom)
                    close()
                }
                val centerFacet = Path().apply {
                    moveTo(rect.left + rect.width() * 0.45f, rect.top)
                    lineTo(rect.right, rect.top + rect.height() * 0.24f)
                    lineTo(rect.right - rect.width() * 0.18f, rect.bottom)
                    lineTo(rect.left + rect.width() * 0.27f, rect.bottom)
                    close()
                }
                paint.color = withAlpha(config.primaryColor, (25 * config.glowIntensity).toInt())
                canvas.drawPath(leftFacet, paint)
                paint.color = withAlpha(config.secondaryColor, (28 * config.glowIntensity).toInt())
                canvas.drawPath(centerFacet, paint)
                paint.color = withAlpha(Color.WHITE, (24 * config.glowIntensity).toInt())
                canvas.drawLine(rect.left + dp(5f), rect.top + dp(3f), rect.right - dp(8f), rect.top + dp(3f), paint)
                paint.color = withAlpha(Color.WHITE, (15 * config.glowIntensity).toInt())
                canvas.drawLine(rect.left + rect.width() * 0.28f, rect.bottom - dp(2f), rect.right - dp(12f), rect.bottom - dp(2f), paint)
            }
            GlassFinish.SMOKED -> {
                paint.shader = LinearGradient(
                    rect.left, rect.top, rect.left, rect.bottom,
                    intArrayOf(withAlpha(Color.WHITE, (18 * config.glowIntensity).toInt()), Color.TRANSPARENT, withAlpha(Color.BLACK, 36)),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(rect, paint)
                paint.shader = null
            }
        }
        canvas.restoreToCount(save)
        paint.shader = null
        paint.style = Paint.Style.FILL
    }

    private fun drawBorder(canvas: Canvas, rect: RectF, radius: Float) {
        val now = SystemClock.uptimeMillis() / 1_000f * config.animationSpeed
        val phase = now % 1f
        val basePath = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        val pathMeasure = PathMeasure(basePath, true)
        val length = pathMeasure.length.coerceAtLeast(1f)
        val style = config.borderStyle
        val primary = config.primaryColor
        val secondary = config.secondaryColor
        val glow = config.glowColor
        val violet = 0xFF9D72FF.toInt()
        val breath = 0.48f + 0.52f * kotlin.math.sin(now * 1.7f).toFloat().let { (it + 1f) * 0.5f }
        val borderAlpha = (138 + (90 * config.glowIntensity * breath)).toInt().coerceIn(0, 255)

        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(config.borderWidthDp + 3f)
        paint.color = withAlpha(blend(glow, violet, 0.34f), (7 + 25 * config.glowIntensity * breath).toInt())
        canvas.drawPath(basePath, paint)
        paint.strokeWidth = dp(config.borderWidthDp)
        if (style == BorderStyle.NEON_SWIMMER) {
            val gradient = SweepGradient(
                rect.centerX(),
                rect.centerY(),
                intArrayOf(
                    withAlpha(primary, borderAlpha),
                    withAlpha(secondary, borderAlpha),
                    withAlpha(violet, (borderAlpha * 0.78f).toInt()),
                    withAlpha(secondary, borderAlpha),
                    withAlpha(primary, borderAlpha),
                ),
                null,
            )
            matrix.setRotate(phase * 360f, rect.centerX(), rect.centerY())
            gradient.setLocalMatrix(matrix)
            paint.shader = gradient
            canvas.drawPath(basePath, paint)
            paint.shader = null
        } else {
            paint.color = withAlpha(primary, (68 + 70 * config.glowIntensity).toInt())
            canvas.drawPath(basePath, paint)
        }

        when (style) {
            BorderStyle.BREATHING_GLOW -> {
                paint.strokeWidth = dp(config.borderWidthDp + 0.5f)
                paint.color = withAlpha(glow, (60 + 170 * config.glowIntensity * breath).toInt())
                canvas.drawPath(basePath, paint)
            }
            BorderStyle.FLOWING_LIGHT, BorderStyle.AURORA_FLOW, BorderStyle.LIQUID_BORDER,
            BorderStyle.LIQUID_REFLECTION -> {
                val colors = if (style == BorderStyle.AURORA_FLOW || style == BorderStyle.LIQUID_BORDER) {
                    intArrayOf(withAlpha(primary, borderAlpha), withAlpha(secondary, borderAlpha), withAlpha(glow, borderAlpha), withAlpha(primary, borderAlpha))
                } else {
                    intArrayOf(withAlpha(primary, 35), withAlpha(glow, borderAlpha), withAlpha(secondary, 35), withAlpha(primary, 35))
                }
                val gradient = SweepGradient(rect.centerX(), rect.centerY(), colors, null)
                matrix.setRotate(phase * 360f, rect.centerX(), rect.centerY())
                gradient.setLocalMatrix(matrix)
                paint.shader = gradient
                paint.strokeWidth = dp(config.borderWidthDp + if (style == BorderStyle.LIQUID_BORDER) 0.7f else 0f)
                canvas.drawPath(basePath, paint)
                paint.shader = null
                if (style == BorderStyle.LIQUID_REFLECTION) drawReflection(canvas, rect, radius, phase)
            }
            else -> {
                paint.color = withAlpha(primary, (90 + 90 * config.glowIntensity).toInt())
                canvas.drawPath(basePath, paint)
            }
        }

        when (style) {
            BorderStyle.NEON_SWIMMER -> drawRunners(canvas, pathMeasure, length, phase, primary, 1, false)
            BorderStyle.PIXEL_RUNNER -> drawRunners(canvas, pathMeasure, length, phase, glow, 7, true)
            BorderStyle.DUAL_ENERGY -> {
                drawRunners(canvas, pathMeasure, length, phase, primary, 2, false)
                drawRunners(canvas, pathMeasure, length, (1f - phase), secondary, 2, false)
            }
            BorderStyle.SPARK_TRAIL -> drawRunners(canvas, pathMeasure, length, phase, glow, 5, false)
            BorderStyle.ENERGY_PULSE -> drawEnergyPulse(canvas, pathMeasure, length, phase, primary, secondary)
            BorderStyle.LIQUID_BORDER -> drawRunners(canvas, pathMeasure, length, phase, glow, 3, false)
            else -> Unit
        }
        paint.style = Paint.Style.FILL
        paint.shader = null
    }

    private fun drawRunners(
        canvas: Canvas,
        measure: PathMeasure,
        length: Float,
        phase: Float,
        color: Int,
        count: Int,
        pixels: Boolean,
    ) {
        for (index in 0 until count) {
            val fraction = (phase + index.toFloat() / count) % 1f
            val distance = length * fraction
            val position = FloatArray(2)
            measure.getPosTan(distance, position, null)
            val fade = if (count <= 1) 1f else 1f - index.toFloat() / count * 0.72f
            paint.color = withAlpha(color, (230 * fade).toInt())
            if (pixels) {
                val size = dp(2.5f)
                canvas.drawRect(position[0] - size, position[1] - size, position[0] + size, position[1] + size, paint)
            } else {
                val radius = dp(if (index == 0) 2.6f else 1.7f)
                canvas.drawCircle(position[0], position[1], radius, paint)
            }
        }
    }

    private fun drawEnergyPulse(canvas: Canvas, measure: PathMeasure, length: Float, phase: Float, first: Int, second: Int) {
        val start = length * phase
        val end = start + length * 0.11f
        val segment = Path()
        if (end <= length) measure.getSegment(start, end, segment, true) else {
            measure.getSegment(start, length, segment, true)
            measure.getSegment(0f, end - length, segment, true)
        }
        paint.color = withAlpha(first, 220)
        paint.strokeWidth = dp(config.borderWidthDp + 1.2f)
        canvas.drawPath(segment, paint)
        paint.color = withAlpha(second, 90)
        paint.strokeWidth = dp(config.borderWidthDp + 3.2f)
        canvas.drawPath(segment, paint)
    }

    private fun drawReflection(canvas: Canvas, rect: RectF, radius: Float, phase: Float) {
        val save = canvas.save()
        val clip = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.clipPath(clip)
        val sweepX = rect.left - rect.width() * 0.35f + rect.width() * 1.7f * phase
        paint.shader = LinearGradient(
            sweepX - dp(25f), rect.top,
            sweepX + dp(25f), rect.bottom,
            intArrayOf(Color.TRANSPARENT, withAlpha(Color.WHITE, 34), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(rect, paint)
        paint.shader = null
        canvas.restoreToCount(save)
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
                val save = canvas.save()
                cameraCutoutBounds?.let { cutout ->
                    canvas.clipOutRect(RectF(cutout).apply { inset(-dp(3f), -dp(3f)) })
                }
                drawLabel(canvas, "OG ISLAND", rect.centerX(), centerY + dp(4f), 10f, Color.WHITE, true, rect.width() - dp(28f))
                canvas.restoreToCount(save)
            }
            return
        }

        val iconSize = dp(19f)
        val cutout = cameraCutoutBounds?.takeIf { RectF.intersects(it, rect) }
        val label = if (item.kind == ActivityKind.MEDIA) item.title else when (item.kind) {
            ActivityKind.TIMER, ActivityKind.STOPWATCH, ActivityKind.CHARGING -> item.detail.ifBlank { item.title }
            else -> item.title
        }

        if (cutout != null) {
            // Reserve the camera as the visual centre. Place the compact activity content
            // entirely in the wider side lane so labels never cross the lens/notch.
            val sidePadding = dp(9f)
            val leftSpace = (cutout.left - rect.left - sidePadding * 2f).coerceAtLeast(0f)
            val rightSpace = (rect.right - cutout.right - sidePadding * 2f).coerceAtLeast(0f)
            val useLeftLane = leftSpace >= rightSpace
            val laneLeft = if (useLeftLane) rect.left + sidePadding else cutout.right + sidePadding
            val laneRight = if (useLeftLane) cutout.left - sidePadding else rect.right - sidePadding
            val laneWidth = (laneRight - laneLeft).coerceAtLeast(0f)
            val iconBounds = RectF(laneLeft, centerY - iconSize / 2f, laneLeft + iconSize, centerY + iconSize / 2f)
            if (laneWidth >= iconSize + dp(8f)) drawActivityIcon(canvas, iconBounds, item, alphaValue)
            val textLeft = iconBounds.right + dp(6f)
            val available = (laneRight - textLeft).coerceAtLeast(0f)
            if (available >= dp(18f)) {
                drawLabel(canvas, label, textLeft, centerY + dp(4f), 10f, withAlpha(Color.WHITE, alphaValue), true, available)
            }
        } else {
            val iconBounds = RectF(rect.left + dp(12f), centerY - iconSize / 2f, rect.left + dp(12f) + iconSize, centerY + iconSize / 2f)
            drawActivityIcon(canvas, iconBounds, item, alphaValue)
            val textLeft = iconBounds.right + dp(8f)
            val progressWidth = item.progress?.let { dp(25f) } ?: 0f
            val textRight = rect.right - dp(13f) - progressWidth
            val available = (textRight - textLeft).coerceAtLeast(dp(24f))
            drawLabel(canvas, label, textLeft, centerY + dp(4f), 11f, withAlpha(Color.WHITE, alphaValue), true, available)
            if (item.progress != null) {
                val x = rect.right - dp(13f)
                paint.color = withAlpha(item.kind.accent, alphaValue)
                canvas.drawCircle(x, centerY, dp(2.5f), paint)
            } else if (item.kind == ActivityKind.MEDIA || item.kind == ActivityKind.CALL) {
                val matrixBounds = RectF(rect.right - dp(45f), centerY - dp(11f), rect.right - dp(12f), centerY + dp(11f))
                drawPixelMatrixAvoidingCamera(canvas, matrixBounds, item.kind.pixelStyle, phase(), item.kind.accent, alpha * 0.9f)
            }
        }
    }

    private fun drawIdlePixelBars(canvas: Canvas, rect: RectF, centerY: Float, alpha: Float) {
        val cutout = cameraCutoutBounds?.takeIf { RectF.intersects(it, rect) }
        if (cutout == null) {
            val grid = RectF(rect.centerX() - dp(28f), centerY - dp(12f), rect.centerX() + dp(20f), centerY + dp(12f))
            PixelMatrixEngine.draw(canvas, grid, config.pixelStyle, phase(), config.primaryColor, alpha)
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

        if (leftEnd - leftStart >= minimumGridWidth) {
            PixelMatrixEngine.draw(
                canvas,
                RectF(leftStart, gridTop, leftEnd, gridBottom),
                config.pixelStyle,
                phase(),
                config.primaryColor,
                alpha,
            )
        }
        if (rightEnd - rightStart >= minimumGridWidth) {
            PixelMatrixEngine.draw(
                canvas,
                RectF(rightStart, gridTop, rightEnd, gridBottom),
                config.pixelStyle,
                (phase() + 0.48f) % 1f,
                config.primaryColor,
                alpha,
            )
        }
    }

    private fun drawPixelMatrixAvoidingCamera(
        canvas: Canvas,
        bounds: RectF,
        style: PixelStyle,
        phase: Float,
        color: Int,
        intensity: Float,
    ) {
        val cutout = cameraCutoutBounds
        if (cutout == null || !RectF.intersects(bounds, cutout)) {
            PixelMatrixEngine.draw(canvas, bounds, style, phase, color, intensity)
            return
        }
        val save = canvas.save()
        canvas.clipOutRect(RectF(cutout).apply { inset(-dp(2f), -dp(2f)) })
        PixelMatrixEngine.draw(canvas, bounds, style, phase, color, intensity)
        canvas.restoreToCount(save)
    }

    private fun drawExpandedContent(canvas: Canvas, rect: RectF, item: IslandActivity?, alpha: Float) {
        if (alpha <= 0f) return
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        val contentOffset = expandedContentOffsetPx()
        val contentTop = rect.top + dp(EXPANDED_CONTENT_TOP_DP) + contentOffset
        if (quickControls && item != null) {
            drawLabel(canvas, "QUICK CONTROLS  ·  ${item.kind.label.uppercase()}", rect.left + dp(18f), contentTop - dp(3f), 8f, withAlpha(config.primaryColor, a), true, rect.width() - dp(36f))
        }
        if (item == null) {
            drawLabel(canvas, if (quickControls) "ISLAND CONTROLS" else "DEEP OCEAN NEON", rect.left + dp(18f), contentTop + dp(9f), 11f, withAlpha(config.primaryColor, a), true, rect.width() - dp(36f))
            val matrixBounds = RectF(rect.left + dp(18f), contentTop + dp(23f), rect.right - dp(18f), contentTop + dp(80f))
            PixelMatrixEngine.draw(canvas, matrixBounds, config.pixelStyle, phase(), config.primaryColor, alpha)
            drawLabel(canvas, "Activities and settings stay on this device", rect.left + dp(18f), rect.bottom - dp(18f), 10f, withAlpha(0xFFB9C9D8.toInt(), a), false, rect.width() - dp(36f))
            return
        }

        val iconBounds = RectF(rect.left + dp(17f), contentTop, rect.left + dp(47f), contentTop + dp(30f))
        drawActivityIcon(canvas, iconBounds, item, a)
        drawLabel(canvas, item.title, rect.left + dp(57f), contentTop + dp(12f), 13f, withAlpha(Color.WHITE, a), true, rect.width() - dp(83f))
        drawLabel(canvas, item.detail.ifBlank { item.kind.label }, rect.left + dp(57f), contentTop + dp(28f), 10f, withAlpha(0xFFB5C5D5.toInt(), a), false, rect.width() - dp(83f))

        val pixelBounds = RectF(rect.right - dp(74f), contentTop + dp(34f), rect.right - dp(15f), contentTop + dp(65f))
        val newStyle = item.kind.pixelStyle
        val oldStyle = lastPixelStyle
        val transition = ((SystemClock.uptimeMillis() - pixelTransitionStart) / 360f).coerceIn(0f, 1f)
        if (oldStyle != null && oldStyle != newStyle && transition < 1f) {
            PixelMatrixEngine.draw(canvas, pixelBounds, oldStyle, phase(), item.kind.accent, alpha * (1f - transition))
        }
        PixelMatrixEngine.draw(canvas, pixelBounds, newStyle, phase(), item.kind.accent, alpha * if (oldStyle == null || oldStyle == newStyle) 1f else transition)

        when (item.kind) {
            ActivityKind.MEDIA -> drawMediaDetails(canvas, rect, item, alpha, contentOffset)
            ActivityKind.TIMER -> drawTimerDetails(canvas, rect, item, alpha, contentOffset)
            ActivityKind.STOPWATCH -> drawStopwatchDetails(canvas, rect, item, alpha, contentOffset)
            ActivityKind.CALL -> drawNotificationDetails(canvas, rect, item, alpha, isCall = true, contentOffset = contentOffset)
            ActivityKind.NOTIFICATION, ActivityKind.ALERT, ActivityKind.NAVIGATION,
            ActivityKind.DOWNLOAD, ActivityKind.FILE_TRANSFER, ActivityKind.SCREEN_RECORDING ->
                drawNotificationDetails(canvas, rect, item, alpha, isCall = false, contentOffset = contentOffset)
            ActivityKind.CHARGING, ActivityKind.BLUETOOTH -> drawSystemDetails(canvas, rect, item, alpha, contentOffset)
        }
    }

    private fun drawMediaDetails(canvas: Canvas, rect: RectF, item: IslandActivity, alpha: Float, contentOffset: Float) {
        val left = rect.left + dp(18f)
        val right = rect.right - dp(18f)
        val track = RectF(left, rect.top + dp(78f) + contentOffset, right, rect.top + dp(81f) + contentOffset)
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
            drawLabel(canvas, seekText, left, rect.top + dp(99f) + contentOffset, 9f, withAlpha(0xFFB5C5D5.toInt(), (alpha * 235).toInt()), false, rect.width() - dp(36f))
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
        val buttonY = rect.bottom - dp(23f)
        if (controls.isEmpty()) {
            drawLabel(canvas, "Playback controls not published by this app", rect.centerX(), buttonY + dp(3f), 9f, withAlpha(0xFF91A5B9.toInt(), (alpha * 230).toInt()), false, rect.width() - dp(30f), center = true)
        } else {
            val spacing = dp(58f)
            val startX = rect.centerX() - (controls.size - 1) * spacing / 2f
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

    private fun drawTimerDetails(canvas: Canvas, rect: RectF, item: IslandActivity, alpha: Float, contentOffset: Float) {
        if (item.detail == "Timer complete") {
            drawLabel(canvas, "Finished", rect.left + dp(59f), rect.top + dp(68f) + contentOffset, 16f, withAlpha(Color.WHITE, (alpha * 255).toInt()), true, rect.width() - dp(75f))
            drawActionRow(canvas, rect, alpha, listOf(ActionSpec("Dismiss", ActivityActionDispatcher.Action.CANCEL)))
            return
        }
        val centerX = rect.left + dp(33f)
        val centerY = rect.top + dp(63f) + contentOffset
        val radius = dp(15f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2.8f)
        paint.color = withAlpha(0xFF334456.toInt(), (alpha * 210).toInt())
        canvas.drawCircle(centerX, centerY, radius, paint)
        paint.color = withAlpha(item.kind.accent, (alpha * 245).toInt())
        val sweep = ((item.progress ?: 0f).coerceIn(0f, 1f) * 360f)
        canvas.drawArc(RectF(centerX - radius, centerY - radius, centerX + radius, centerY + radius), -90f, sweep, false, paint)
        paint.style = Paint.Style.FILL
        drawLabel(canvas, item.detail.substringBefore(" ·"), rect.left + dp(59f), centerY + dp(5f), 16f, withAlpha(Color.WHITE, (alpha * 255).toInt()), true, rect.width() - dp(75f))
        drawActionRow(canvas, rect, alpha, listOf(
            ActionSpec(if (item.isPlaying) "Pause" else "Resume", ActivityActionDispatcher.Action.PLAY_PAUSE),
            ActionSpec("+1 min", ActivityActionDispatcher.Action.ADD_TIME, value = 60L),
            ActionSpec("Cancel", ActivityActionDispatcher.Action.CANCEL),
        ))
    }

    private fun drawStopwatchDetails(canvas: Canvas, rect: RectF, item: IslandActivity, alpha: Float, contentOffset: Float) {
        drawLabel(canvas, item.detail.substringBefore(" ·"), rect.left + dp(18f), rect.top + dp(68f) + contentOffset, 18f, withAlpha(Color.WHITE, (alpha * 255).toInt()), true, rect.width() - dp(36f))
        drawActionRow(canvas, rect, alpha, listOf(
            ActionSpec(if (item.isPlaying) "Pause" else "Resume", ActivityActionDispatcher.Action.PLAY_PAUSE),
            ActionSpec("Lap", ActivityActionDispatcher.Action.LAP),
            ActionSpec("Reset", ActivityActionDispatcher.Action.RESET),
        ))
    }

    private fun drawNotificationDetails(
        canvas: Canvas,
        rect: RectF,
        item: IslandActivity,
        alpha: Float,
        isCall: Boolean,
        contentOffset: Float,
    ) {
        val infoTop = rect.top + dp(70f) + contentOffset
        val detail = item.detail.ifBlank { item.kind.label }
        drawLabel(canvas, detail, rect.left + dp(18f), infoTop, 10f, withAlpha(0xFFD4E0EB.toInt(), (alpha * 235).toInt()), false, rect.width() - dp(36f))
        val actions = if (isCall) callActions(item) else notificationActions(item)
        drawActionRow(canvas, rect, alpha, actions)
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

    private fun drawSystemDetails(canvas: Canvas, rect: RectF, item: IslandActivity, alpha: Float, contentOffset: Float) {
        drawLabel(canvas, item.detail.ifBlank { item.kind.label }, rect.left + dp(18f), rect.top + dp(72f) + contentOffset, 11f, withAlpha(0xFFD2E3EF.toInt(), (alpha * 255).toInt()), false, rect.width() - dp(36f))
        val action = if (item.kind == ActivityKind.CHARGING) ActivityActionDispatcher.Action.BATTERY_SETTINGS else ActivityActionDispatcher.Action.BLUETOOTH_SETTINGS
        drawActionRow(canvas, rect, alpha, listOf(ActionSpec(if (item.kind == ActivityKind.CHARGING) "Battery settings" else "Bluetooth settings", action)))
    }

    private data class ActionSpec(
        val label: String,
        val action: ActivityActionDispatcher.Action,
        val value: Long = 0L,
        val namedAction: String? = null,
        val remoteInputActionIndex: Int? = null,
    )

    private fun drawActionRow(canvas: Canvas, rect: RectF, alpha: Float, specs: List<ActionSpec>) {
        if (specs.isEmpty()) return
        val usableWidth = rect.width() - dp(28f)
        val gap = dp(7f)
        val buttonWidth = ((usableWidth - gap * (specs.size - 1)) / specs.size).coerceAtMost(dp(112f))
        val totalWidth = buttonWidth * specs.size + gap * (specs.size - 1)
        val start = rect.centerX() - totalWidth / 2f
        val top = rect.bottom - dp(36f)
        specs.forEachIndexed { index, spec ->
            val left = start + index * (buttonWidth + gap)
            val button = RectF(left, top, left + buttonWidth, rect.bottom - dp(9f))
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
        val totalCount = miniItems().size
        val capacity = if (expandedLayout) 6 else 3
        val visibleLimit = if (totalCount > capacity) capacity - 1 else capacity
        val items = miniItems().take(visibleLimit)
        val cellCount = items.size + if (totalCount > items.size) 1 else 0
        if (cellCount == 0) return
        val columns = 3
        val rows = ceil(cellCount / columns.toFloat()).toInt()
        val gap = dp(6f)
        val widthLimit = width - dp(18f)
        val chipWidth = min(dp(112f), (widthLimit - gap * (columns - 1)) / columns)
        for (index in 0 until cellCount) {
            val row = index / columns
            val col = index % columns
            val left = centerX - (chipWidth * columns + gap * (columns - 1)) / 2f + col * (chipWidth + gap)
            val y = top + row * dp(MINI_HEIGHT_DP + MINI_ROW_GAP_DP)
            val rect = RectF(left, y, left + chipWidth, y + dp(MINI_HEIGHT_DP))
            val item = items.getOrNull(index)
            if (item != null) {
                paint.style = Paint.Style.FILL
                paint.color = withAlpha(0xFF0A1320.toInt(), 238)
                canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(0.8f)
                paint.color = withAlpha(item.kind.accent, 170)
                canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
                paint.style = Paint.Style.FILL
                val iconRect = RectF(rect.left + dp(7f), rect.centerY() - dp(7f), rect.left + dp(21f), rect.centerY() + dp(7f))
                drawActivityIcon(canvas, iconRect, item, 255)
                val miniLabel = if (item.notificationGroupSize > 1) "${item.shortLabel} ${item.notificationGroupSize}" else item.shortLabel
                drawLabel(canvas, miniLabel, rect.left + dp(26f), rect.centerY() + dp(3.5f), 9f, Color.WHITE, true, rect.width() - dp(32f))
                if (item.isPlaying || item.isOngoing) {
                    paint.color = item.kind.accent
                    canvas.drawCircle(rect.right - dp(6f), rect.top + dp(6f), dp(2f), paint)
                }
                miniHits[item.id] = RectF(rect)
            } else {
                val hidden = totalCount - items.size
                paint.style = Paint.Style.FILL
                paint.color = withAlpha(0xFF132234.toInt(), 245)
                canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(0.8f)
                paint.color = withAlpha(config.primaryColor, 150)
                canvas.drawRoundRect(rect, dp(14f), dp(14f), paint)
                paint.style = Paint.Style.FILL
                drawLabel(canvas, "+$hidden more", rect.centerX(), rect.centerY() + dp(3.5f), 9f, Color.WHITE, true, rect.width() - dp(8f), center = true)
                displayActivities().firstOrNull { candidate -> candidate.id != mainItem()?.id && items.none { it.id == candidate.id } }
                    ?.let { miniHits[it.id] = RectF(rect) }
            }
        }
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

    /**
     * DisplayCutout exposes a bounding rectangle, not the manufacturer's exact cutout path.
     * On top-edge notches (such as the Galaxy A14 5G Infinity-V), use a top-open,
     * tapered waterdrop mask. For inset punch-hole cameras, retain a rounded oval mask.
     */
    private fun buildCameraCutoutPath(original: RectF, mask: RectF): Path {
        val path = Path()
        val topEdgeTolerance = dp(3f)
        val isTopEdgeNotch = original.top <= topEdgeTolerance
        if (!isTopEdgeNotch) {
            path.addRoundRect(
                mask,
                mask.width() / 2f,
                mask.height() / 2f,
                Path.Direction.CW,
            )
            return path
        }

        val width = mask.width().coerceAtLeast(1f)
        val height = mask.height().coerceAtLeast(1f)
        val left = mask.left
        val right = mask.right
        val top = mask.top
        val bottom = mask.bottom
        val center = mask.centerX()

        // Infinity-V / waterdrop profile: wide at the display edge and tapered
        // into a softly rounded tip, matching the camera notch instead of an oval.
        path.moveTo(left, top)
        path.lineTo(left + width * 0.16f, top + height * 0.08f)
        path.cubicTo(
            left + width * 0.22f, top + height * 0.62f,
            center - width * 0.20f, bottom,
            center, bottom,
        )
        path.cubicTo(
            center + width * 0.20f, bottom,
            right - width * 0.22f, top + height * 0.62f,
            right - width * 0.16f, top + height * 0.08f,
        )
        path.lineTo(right, top)
        path.close()
        return path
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

    private fun displayActivities(): List<IslandActivity> = ActivityPresentation.groupNotifications(activities)

    private fun mainItem(): IslandActivity? {
        val displayed = displayActivities()
        return displayed.firstOrNull { it.id == selectedActivityId } ?: displayed.firstOrNull()
    }

    private fun miniItems(): List<IslandActivity> {
        val main = mainItem()
        return displayActivities().filter { it.id != main?.id }
    }

    private fun hasPersistentPriorityActivity(): Boolean = activities.any {
        it.isPersistent && (it.kind == ActivityKind.CALL || it.kind == ActivityKind.NAVIGATION || it.kind == ActivityKind.SCREEN_RECORDING)
    }

    private fun phase(): Float = (SystemClock.uptimeMillis() / 1_000f * config.animationSpeed) % 1f

    private fun touchActivity() {
        lastInteractionTime = SystemClock.uptimeMillis()
    }

    private fun startFrames() {
        if (animationRunning || !isAttachedToWindow && windowToken == null) return
        animationRunning = true
        frameHandler.removeCallbacks(animationFrame)
        frameHandler.post(animationFrame)
    }

    private fun stopFrames() {
        animationRunning = false
        frameHandler.removeCallbacks(animationFrame)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startFrames()
    }

    override fun onDetachedFromWindow() {
        stopFrames()
        morphAnimator?.cancel()
        frameHandler.removeCallbacks(longPressRunnable)
        pendingTap?.let(frameHandler::removeCallbacks)
        pendingTap = null
        heightChangeListener = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && screenActive) startFrames() else stopFrames()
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
                downX = event.x
                downY = event.y
                downMiniId = miniHits.entries.firstOrNull { it.value.contains(event.x, event.y) }?.key
                miniDragged = false
                downAction = actionHits.firstOrNull { it.bounds.contains(event.x, event.y) }
                longPressHandled = false
                progressSeekX = null
                touchActivity()
                if (downAction == null) {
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
                return true
            }
            MotionEvent.ACTION_UP -> {
                frameHandler.removeCallbacks(longPressRunnable)
                val deltaX = event.x - downX
                val deltaY = event.y - downY
                if (miniDragged) return true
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
        private const val CAMERA_VERTICAL_PADDING_DP = 6f
        private const val CAMERA_SIDE_EXTENSION_DP = 16f
        private const val CAMERA_CONTENT_GAP_DP = 8f
        private const val EXPANDED_CONTENT_TOP_DP = 15f
        private const val BOTTOM_SPACE_DP = 4f
        private const val EXPANDED_PANEL_HEIGHT_DP = 150f
        private const val EXPANDED_PANEL_WIDTH_DP = 348f
        private const val MINI_HEIGHT_DP = 28f
        private const val MINI_TOP_GAP_DP = 8f
        private const val MINI_ROW_GAP_DP = 5f
        private const val LONG_PRESS_MS = 520L
        private const val DOUBLE_TAP_MS = 290L
    }
}
