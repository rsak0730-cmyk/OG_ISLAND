package com.ogisland.app.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity

class BatteryActivityMonitor(context: Context) {
    private val appContext = context.applicationContext
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) publish(intent)
        }
    }

    fun start() {
        if (registered) return
        registered = true
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val sticky = if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(receiver, filter)
        }
        sticky?.let(::publish)
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { appContext.unregisterReceiver(receiver) }
    }

    private fun publish(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val percent = if (level >= 0) (level * 100 / scale).coerceIn(0, 100) else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (!charging) {
            ActivityCoordinator.remove("system:charging")
            return
        }
        val state = if (status == BatteryManager.BATTERY_STATUS_FULL) "Full" else "Charging"
        val details = buildString {
            if (percent >= 0) append("$percent% · ")
            append(state)
        }
        ActivityCoordinator.update(
            IslandActivity(
                id = "system:charging",
                kind = ActivityKind.CHARGING,
                title = if (percent >= 0) "$percent%" else "Charging",
                detail = details,
                progress = if (percent >= 0) percent / 100f else null,
                isOngoing = true,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }
}
