package com.ogisland.app.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity
import java.util.concurrent.TimeUnit

/** Stopwatch state is persisted locally; no separate foreground service is created. */
object StopwatchEngine {
    private const val PREFS = "og_island_runtime"
    private const val KEY_RUNNING = "stopwatch_running"
    private const val KEY_START = "stopwatch_start_wall"
    private const val KEY_ELAPSED = "stopwatch_elapsed_ms"
    private const val KEY_LAPS = "stopwatch_laps"
    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private val tick = object : Runnable {
        override fun run() {
            val context = appContext ?: return
            publish(context)
            if (prefs(context).getBoolean(KEY_RUNNING, false)) {
                handler.postDelayed(this, 1_000L)
            }
        }
    }

    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        val store = prefs(app)
        if (!store.getBoolean(KEY_RUNNING, false)) {
            store.edit().putLong(KEY_START, System.currentTimeMillis()).putBoolean(KEY_RUNNING, true).apply()
        }
        schedule(app)
    }

    fun resume(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (prefs(app).getBoolean(KEY_RUNNING, false)) schedule(app) else publish(app)
    }

    fun toggle(context: Context) {
        val app = context.applicationContext
        appContext = app
        val store = prefs(app)
        val now = System.currentTimeMillis()
        if (store.getBoolean(KEY_RUNNING, false)) {
            val elapsed = store.getLong(KEY_ELAPSED, 0L) + (now - store.getLong(KEY_START, now)).coerceAtLeast(0L)
            store.edit().putLong(KEY_ELAPSED, elapsed).putBoolean(KEY_RUNNING, false).apply()
            handler.removeCallbacks(tick)
            publish(app)
        } else {
            store.edit().putLong(KEY_START, now).putBoolean(KEY_RUNNING, true).apply()
            schedule(app)
        }
    }

    fun lap(context: Context) {
        val app = context.applicationContext
        val store = prefs(app)
        val laps = store.getInt(KEY_LAPS, 0) + 1
        store.edit().putInt(KEY_LAPS, laps).apply()
        publish(app)
    }

    fun reset(context: Context) {
        val app = context.applicationContext
        handler.removeCallbacks(tick)
        prefs(app).edit().putLong(KEY_START, 0L).putLong(KEY_ELAPSED, 0L).putInt(KEY_LAPS, 0).putBoolean(KEY_RUNNING, false).apply()
        ActivityCoordinator.remove("local:stopwatch")
    }

    fun isRunning(context: Context): Boolean = prefs(context).getBoolean(KEY_RUNNING, false)

    private fun schedule(context: Context) {
        val app = context.applicationContext
        appContext = app
        handler.removeCallbacks(tick)
        publish(app)
        if (prefs(app).getBoolean(KEY_RUNNING, false)) {
            handler.postDelayed(tick, 1_000L)
        }
    }

    private fun publish(context: Context) {
        val store = prefs(context)
        val running = store.getBoolean(KEY_RUNNING, false)
        val base = store.getLong(KEY_ELAPSED, 0L)
        val elapsed = if (running) base + (System.currentTimeMillis() - store.getLong(KEY_START, System.currentTimeMillis())).coerceAtLeast(0L) else base
        val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(elapsed)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        val formatted = if (hours > 0) String.format("%d:%02d:%02d", hours, minutes, seconds) else String.format("%02d:%02d", minutes, seconds)
        val laps = store.getInt(KEY_LAPS, 0)
        if (!running && elapsed == 0L && laps == 0) {
            ActivityCoordinator.remove("local:stopwatch")
            return
        }
        ActivityCoordinator.update(
            IslandActivity(
                id = "local:stopwatch",
                kind = ActivityKind.STOPWATCH,
                title = "Stopwatch",
                detail = "$formatted · $laps laps${if (running) "" else " · Paused"}",
                isPlaying = running,
                isOngoing = running,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
