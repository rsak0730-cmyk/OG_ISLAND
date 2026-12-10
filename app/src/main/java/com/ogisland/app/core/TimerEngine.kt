package com.ogisland.app.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.ogisland.app.R
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.ui.MainActivity
import java.util.concurrent.TimeUnit

/** A single persisted timer driven from monotonic app ticks while the island service is alive. */
object TimerEngine {
    private const val PREFS = "og_island_runtime"
    private const val KEY_END = "timer_end_wall"
    private const val KEY_REMAINING = "timer_remaining_ms"
    private const val KEY_TOTAL = "timer_total_ms"
    private const val KEY_LABEL = "timer_label"
    private const val KEY_PAUSED = "timer_paused"
    private const val KEY_COMPLETED_AT = "timer_completed_at"
    private const val TIMER_CHANNEL = "og_island_timer_alerts"
    private const val TIMER_NOTIFICATION_ID = 4311
    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            val context = appContext ?: return
            publish(context)
            if (isActive(context)) handler.postDelayed(this, 1_000L) else ticking = false
        }
    }

    fun start(context: Context, durationSeconds: Long, label: String = "Timer") {
        val app = context.applicationContext
        appContext = app
        val seconds = durationSeconds.coerceIn(1L, TimeUnit.HOURS.toSeconds(24))
        val duration = TimeUnit.SECONDS.toMillis(seconds)
        prefs(app).edit()
            .putLong(KEY_END, System.currentTimeMillis() + duration)
            .putLong(KEY_REMAINING, duration)
            .putLong(KEY_TOTAL, duration)
            .putString(KEY_LABEL, label.ifBlank { "Timer" })
            .putBoolean(KEY_PAUSED, false)
            .remove(KEY_COMPLETED_AT)
            .apply()
        schedule(app)
    }

    fun resume(context: Context) {
        appContext = context.applicationContext
        if (isActive(context)) schedule(context.applicationContext) else publish(context.applicationContext)
    }

    fun toggle(context: Context) {
        val app = context.applicationContext
        appContext = app
        val store = prefs(app)
        if (!store.contains(KEY_END)) return
        if (store.getBoolean(KEY_PAUSED, false)) {
            val remaining = store.getLong(KEY_REMAINING, 0L).coerceAtLeast(0L)
            store.edit().putLong(KEY_END, System.currentTimeMillis() + remaining).putBoolean(KEY_PAUSED, false).apply()
            schedule(app)
        } else {
            val remaining = (store.getLong(KEY_END, 0L) - System.currentTimeMillis()).coerceAtLeast(0L)
            store.edit().putLong(KEY_REMAINING, remaining).putBoolean(KEY_PAUSED, true).apply()
            stopTick()
            publish(app)
        }
    }

    fun addTime(context: Context, seconds: Long = 60L) {
        val app = context.applicationContext
        appContext = app
        val store = prefs(app)
        if (!store.contains(KEY_END)) return
        val delta = TimeUnit.SECONDS.toMillis(seconds.coerceIn(1L, 3_600L))
        if (store.getBoolean(KEY_PAUSED, false)) {
            val remaining = store.getLong(KEY_REMAINING, 0L) + delta
            store.edit().putLong(KEY_REMAINING, remaining).putLong(KEY_TOTAL, store.getLong(KEY_TOTAL, 0L) + delta).apply()
        } else {
            val end = store.getLong(KEY_END, 0L) + delta
            store.edit().putLong(KEY_END, end).putLong(KEY_TOTAL, store.getLong(KEY_TOTAL, 0L) + delta).apply()
        }
        schedule(app)
    }

    fun cancel(context: Context) {
        stopTick()
        prefs(context).edit().remove(KEY_END).remove(KEY_REMAINING).remove(KEY_TOTAL).remove(KEY_LABEL).remove(KEY_PAUSED).remove(KEY_COMPLETED_AT).apply()
        runCatching { (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(TIMER_NOTIFICATION_ID) }
        ActivityCoordinator.remove("local:timer")
    }

    fun reset(context: Context) {
        val store = prefs(context)
        val total = store.getLong(KEY_TOTAL, 0L)
        if (total <= 0L) return
        store.edit()
            .putLong(KEY_END, System.currentTimeMillis() + total)
            .putLong(KEY_REMAINING, total)
            .putBoolean(KEY_PAUSED, false)
            .apply()
        schedule(context.applicationContext)
    }

    fun isActive(context: Context): Boolean = prefs(context).contains(KEY_END)

    private fun schedule(context: Context) {
        appContext = context.applicationContext
        if (!ticking) {
            ticking = true
            handler.removeCallbacks(tick)
            handler.post(tick)
        } else {
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    private fun stopTick() {
        handler.removeCallbacks(tick)
        ticking = false
    }

    private fun publish(context: Context) {
        val store = prefs(context)
        if (!store.contains(KEY_END)) {
            ActivityCoordinator.remove("local:timer")
            return
        }
        val paused = store.getBoolean(KEY_PAUSED, false)
        val remaining = if (paused) store.getLong(KEY_REMAINING, 0L).coerceAtLeast(0L)
        else (store.getLong(KEY_END, 0L) - System.currentTimeMillis()).coerceAtLeast(0L)
        if (remaining == 0L) {
            complete(context, store.getString(KEY_LABEL, "Timer") ?: "Timer")
            return
        }
        val total = store.getLong(KEY_TOTAL, remaining).coerceAtLeast(1L)
        val seconds = TimeUnit.MILLISECONDS.toSeconds(remaining + 999L)
        val minutes = seconds / 60L
        val remainder = seconds % 60L
        val label = store.getString(KEY_LABEL, "Timer") ?: "Timer"
        val progress = ((total - remaining).toFloat() / total).coerceIn(0f, 1f)
        ActivityCoordinator.update(
            IslandActivity(
                id = "local:timer",
                kind = ActivityKind.TIMER,
                title = label,
                detail = String.format("%d:%02d%s", minutes, remainder, if (paused) " · Paused" else ""),
                progress = progress,
                isPlaying = !paused,
                isOngoing = true,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun complete(context: Context, label: String) {
        val app = context.applicationContext
        val completedAt = System.currentTimeMillis()
        prefs(app).edit()
            .remove(KEY_END)
            .remove(KEY_REMAINING)
            .remove(KEY_TOTAL)
            .remove(KEY_PAUSED)
            .putLong(KEY_COMPLETED_AT, completedAt)
            .apply()
        ActivityCoordinator.update(
            IslandActivity(
                id = "local:timer",
                kind = ActivityKind.TIMER,
                title = label,
                detail = "Timer complete",
                progress = 1f,
                isOngoing = false,
                updatedAtMs = completedAt,
            ),
        )
        postCompletionNotification(app, label)
        handler.postDelayed({
            val store = prefs(app)
            if (store.getLong(KEY_COMPLETED_AT, 0L) == completedAt && !store.contains(KEY_END)) {
                store.edit().remove(KEY_COMPLETED_AT).remove(KEY_LABEL).apply()
                ActivityCoordinator.remove("local:timer")
            }
        }, 10_000L)
    }

    private fun postCompletionNotification(context: Context, label: String) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(
                    NotificationChannel(TIMER_CHANNEL, "Timer alerts", NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
            val openIntent = PendingIntent.getActivity(
                context,
                2,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(context, TIMER_CHANNEL)
                .setSmallIcon(R.drawable.ic_island_status)
                .setContentTitle("Timer complete")
                .setContentText(label)
                .setContentIntent(openIntent)
                .setCategory(Notification.CATEGORY_ALARM)
                .setAutoCancel(true)
                .build()
            manager.notify(TIMER_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Android 13+ can deny notification display; the island completion state still appears.
        } catch (_: RuntimeException) {
            // Keep timer completion resilient if the notification service is unavailable.
        }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
