package com.ogisland.app.core

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity

internal object PlaybackPositionEstimator {
    fun estimate(positionMs: Long, updateTimeMs: Long, nowElapsedMs: Long, speed: Float, advancing: Boolean): Long? {
        if (positionMs < 0L) return null
        if (!advancing || updateTimeMs <= 0L || !speed.isFinite() || speed <= 0f) return positionMs
        val elapsed = (nowElapsedMs - updateTimeMs).coerceAtLeast(0L)
        return (positionMs.toDouble() + elapsed.toDouble() * speed).toLong().coerceAtLeast(0L)
    }
}

/** Uses only user-authorized active MediaSessions; it never captures or analyses audio. */
class MediaSessionMonitor(
    private val context: Context,
    private val listenerComponent: ComponentName,
) {
    companion object {
        private const val POSITION_REFRESH_MS = 1_000L
        @Volatile private var activeMonitor: MediaSessionMonitor? = null

        fun dispatch(activityId: String, command: MediaCommand, positionMs: Long? = null): Boolean =
            activeMonitor?.perform(activityId, command, positionMs) ?: false
    }

    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val controllers = LinkedHashMap<String, MediaController>()
    private val callbacks = LinkedHashMap<String, MediaController.Callback>()
    private var listening = false
    private val positionTicker = object : Runnable {
        override fun run() {
            if (!listening) return
            controllers.values.toList().forEach(::refreshPlaybackPosition)
            mainHandler.postDelayed(this, POSITION_REFRESH_MS)
        }
    }

    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
        refresh(sessions.orEmpty())
    }

    fun start() {
        if (listening) return
        listening = true
        activeMonitor = this
        runCatching {
            manager.addOnActiveSessionsChangedListener(sessionListener, listenerComponent, mainHandler)
            refresh(manager.getActiveSessions(listenerComponent))
            mainHandler.removeCallbacks(positionTicker)
            mainHandler.postDelayed(positionTicker, POSITION_REFRESH_MS)
        }.onFailure {
            // Notification access can be revoked while the process is alive.
            stop()
        }
    }

    fun stop() {
        if (!listening) return
        listening = false
        mainHandler.removeCallbacks(positionTicker)
        runCatching { manager.removeOnActiveSessionsChangedListener(sessionListener) }
        callbacks.forEach { (key, callback) -> controllers[key]?.unregisterCallback(callback) }
        callbacks.clear()
        controllers.clear()
        ActivityCoordinator.removeWhere { it.kind == ActivityKind.MEDIA }
        if (activeMonitor === this) activeMonitor = null
    }

    private fun refresh(sessions: List<MediaController>) {
        if (!listening) return
        val next = sessions.associateBy(::activityId)
        val removed = controllers.keys - next.keys
        removed.forEach { id ->
            callbacks.remove(id)?.let { callback -> controllers[id]?.unregisterCallback(callback) }
            controllers.remove(id)
            ActivityCoordinator.remove(id)
        }
        next.forEach { (id, controller) ->
            if (controllers[id] !== controller) {
                callbacks.remove(id)?.let { oldCallback -> controllers[id]?.unregisterCallback(oldCallback) }
                controllers[id] = controller
                val callback = object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) = publish(controller)
                    override fun onPlaybackStateChanged(state: PlaybackState?) = publish(controller)
                    override fun onSessionDestroyed() {
                        ActivityCoordinator.remove(id)
                        controllers.remove(id)
                        callbacks.remove(id)
                    }
                }
                callbacks[id] = callback
                runCatching { controller.registerCallback(callback, mainHandler) }
            }
            publish(controller)
        }
    }

    private fun publish(controller: MediaController) {
        val id = activityId(controller)
        val metadata = controller.metadata
        val state = controller.playbackState
        val stateCode = state?.state ?: PlaybackState.STATE_NONE
        if (metadata == null || stateCode == PlaybackState.STATE_NONE || stateCode == PlaybackState.STATE_STOPPED) {
            ActivityCoordinator.remove(id)
            return
        }
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.takeIf(String::isNotBlank)
            ?: controller.packageName.substringAfterLast('.').replaceFirstChar(Char::uppercase)
        val artist = listOfNotNull(
            metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf(String::isNotBlank),
            metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)?.takeIf(String::isNotBlank),
        ).joinToString(" · ")
        val duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0L }
        val position = state?.let { playback ->
            PlaybackPositionEstimator.estimate(
                positionMs = playback.position,
                updateTimeMs = playback.lastPositionUpdateTime,
                nowElapsedMs = SystemClock.elapsedRealtime(),
                speed = playback.playbackSpeed,
                advancing = stateCode == PlaybackState.STATE_PLAYING,
            )?.let { estimate -> duration?.let { estimate.coerceAtMost(it) } ?: estimate }
        }
        val progress = if (duration != null && position != null) (position.toFloat() / duration).coerceIn(0f, 1f) else null
        val artwork = metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
        val icon = artwork?.let { BitmapDrawable(appContext.resources, it) }
            ?: runCatching { appContext.packageManager.getApplicationIcon(controller.packageName) }.getOrNull()
        val playing = stateCode == PlaybackState.STATE_PLAYING || stateCode == PlaybackState.STATE_BUFFERING
        ActivityCoordinator.update(
            IslandActivity(
                id = id,
                kind = ActivityKind.MEDIA,
                title = title,
                detail = artist.ifBlank { if (playing) "Now playing" else "Paused" },
                sourcePackage = controller.packageName,
                icon = icon,
                progress = progress,
                positionMs = position,
                durationMs = duration,
                isPlaying = playing,
                mediaActions = state?.actions ?: 0L,
                isOngoing = playing,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun refreshPlaybackPosition(controller: MediaController) {
        val state = controller.playbackState ?: return
        if (state.state != PlaybackState.STATE_PLAYING) return
        val id = activityId(controller)
        val current = ActivityCoordinator.snapshot().firstOrNull { it.id == id } ?: return
        val duration = current.durationMs ?: return
        val position = PlaybackPositionEstimator.estimate(
            positionMs = state.position,
            updateTimeMs = state.lastPositionUpdateTime,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            speed = state.playbackSpeed,
            advancing = true,
        )?.coerceAtMost(duration) ?: return
        val progress = (position.toFloat() / duration).coerceIn(0f, 1f)
        if (position == current.positionMs && progress == current.progress) return
        ActivityCoordinator.update(
            current.copy(
                positionMs = position,
                progress = progress,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun perform(activityId: String, command: MediaCommand, positionMs: Long?): Boolean {
        val controller = controllers[activityId] ?: return false
        val controls = controller.transportControls
        return runCatching {
            when (command) {
                MediaCommand.PLAY -> controls.play()
                MediaCommand.PAUSE -> controls.pause()
                MediaCommand.NEXT -> controls.skipToNext()
                MediaCommand.PREVIOUS -> controls.skipToPrevious()
                MediaCommand.SEEK -> controls.seekTo(positionMs ?: return false)
            }
            true
        }.getOrDefault(false)
    }

    private fun activityId(controller: MediaController): String =
        "media:${controller.packageName}:${controller.sessionToken.hashCode()}"
}

enum class MediaCommand { PLAY, PAUSE, NEXT, PREVIOUS, SEEK }
