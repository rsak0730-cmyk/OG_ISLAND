package com.ogisland.app.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import com.ogisland.app.core.ExpansionStyle
import kotlin.math.pow

/** One lifecycle-aware clock for morphs, visual phases, and quality-aware frame pacing. */
class AnimationController(private val onFrame: (Long) -> Unit) {
    private data class MorphAnimation(
        val from: Float,
        val to: Float,
        val durationMs: Long,
        var startTimeMs: Long,
        val style: ExpansionStyle,
        val onUpdate: (Float) -> Unit,
        val onEnd: () -> Unit,
        var pausedAtMs: Long? = null,
    )

    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private var frameScheduled = false
    private var frameDelayMs = 32L
    private var morphAnimation: MorphAnimation? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!active) return
            val now = SystemClock.uptimeMillis()
            updateMorph(now)
            onFrame(now)
            if (active) {
                val extraDelay = (frameDelayMs - 16L).coerceAtLeast(0L)
                if (extraDelay == 0L) postFrame() else handler.postDelayed(nextFrame, extraDelay)
            }
        }
    }

    private val nextFrame = Runnable { postFrame() }

    fun setActive(shouldRun: Boolean) {
        if (active == shouldRun) return
        active = shouldRun
        val now = SystemClock.uptimeMillis()
        if (active) {
            morphAnimation?.pausedAtMs?.let { pausedAt ->
                morphAnimation?.let { animation -> animation.startTimeMs += now - pausedAt }
                morphAnimation?.pausedAtMs = null
            }
            postFrame()
        } else {
            handler.removeCallbacks(nextFrame)
            removeFrameCallback()
            morphAnimation?.pausedAtMs = now
        }
    }

    fun setFrameDelay(delayMs: Long) {
        frameDelayMs = delayMs.coerceIn(16L, 100L)
    }

    fun phase(animationSpeed: Float): Float =
        (SystemClock.uptimeMillis() / 1_000f * animationSpeed).rem(1f)

    fun animateMorph(
        from: Float,
        to: Float,
        durationMs: Long,
        style: ExpansionStyle,
        onUpdate: (Float) -> Unit,
        onEnd: () -> Unit,
    ) {
        cancelMorph()
        val now = SystemClock.uptimeMillis()
        morphAnimation = MorphAnimation(
            from = from,
            to = to,
            durationMs = durationMs.coerceAtLeast(1L),
            startTimeMs = now,
            style = style,
            onUpdate = onUpdate,
            onEnd = onEnd,
            pausedAtMs = if (active) null else now,
        )
        if (active) postFrame()
    }

    fun hasMorphAnimation(): Boolean = morphAnimation != null

    fun cancelMorph() {
        morphAnimation = null
    }

    fun dispose() {
        setActive(false)
        cancelMorph()
        handler.removeCallbacksAndMessages(null)
    }

    private fun updateMorph(now: Long) {
        val animation = morphAnimation ?: return
        if (animation.pausedAtMs != null) return
        val progress = ((now - animation.startTimeMs).toFloat() / animation.durationMs).coerceIn(0f, 1f)
        val eased = interpolate(progress, animation.style)
        animation.onUpdate(animation.from + (animation.to - animation.from) * eased)
        if (progress >= 1f && morphAnimation === animation) {
            morphAnimation = null
            animation.onEnd()
        }
    }

    private fun interpolate(progress: Float, style: ExpansionStyle): Float = when (style) {
        ExpansionStyle.ELASTIC_STRETCH, ExpansionStyle.SPRING_MORPH -> overshoot(progress, 0.8f)
        ExpansionStyle.MAGNETIC_EXPANSION -> overshoot(progress, 0.35f)
        ExpansionStyle.RIPPLE_EXPANSION -> decelerate(progress, 1.5f)
        else -> decelerate(progress, 1.3f)
    }

    private fun overshoot(progress: Float, tension: Float): Float {
        val value = progress - 1f
        return value * value * ((tension + 1f) * value + tension) + 1f
    }

    private fun decelerate(progress: Float, factor: Float): Float =
        1f - (1f - progress).pow(2f * factor)

    private fun postFrame() {
        if (!active || frameScheduled) return
        frameScheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun removeFrameCallback() {
        if (!frameScheduled) return
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        frameScheduled = false
    }

}
