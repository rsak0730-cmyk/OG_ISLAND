package com.ogisland.app.core

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity

/** Reads connected profiles only. It does not scan or enumerate nearby devices. */
class BluetoothActivityMonitor(context: Context) {
    private val appContext = context.applicationContext
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED,
                BluetoothAdapter.ACTION_STATE_CHANGED -> refresh()
            }
        }
    }

    fun start() {
        if (registered) return
        registered = true
        if (Build.VERSION.SDK_INT >= 31 && appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            registered = false
            ActivityCoordinator.remove("system:bluetooth")
            return
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            else appContext.registerReceiver(receiver, filter)
            refresh()
        } catch (_: SecurityException) {
            registered = false
            ActivityCoordinator.remove("system:bluetooth")
        }
    }

    fun stop() {
        if (registered) {
            registered = false
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        ActivityCoordinator.remove("system:bluetooth")
    }

    @Suppress("DEPRECATION")
    fun refresh() {
        if (Build.VERSION.SDK_INT >= 31 && appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            ActivityCoordinator.remove("system:bluetooth")
            return
        }
        try {
            val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val devices = listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, BluetoothProfile.GATT)
                .flatMap { profile -> manager.getConnectedDevices(profile) }
                .distinctBy { it.address }
            val device = devices.firstOrNull()
            if (device == null) {
                ActivityCoordinator.remove("system:bluetooth")
                return
            }
            val name = runCatching { device.name }.getOrNull()?.takeIf(String::isNotBlank) ?: "Connected device"
            val battery = if (Build.VERSION.SDK_INT >= 33) {
                runCatching {
                    device.javaClass.getMethod("getBatteryLevel").invoke(device) as? Int
                }.getOrNull()?.takeIf { it in 0..100 }
            } else null
            val detail = battery?.let { "Connected · $it% battery" } ?: "Connected"
            ActivityCoordinator.update(
                IslandActivity(
                    id = "system:bluetooth",
                    kind = ActivityKind.BLUETOOTH,
                    title = name,
                    detail = detail,
                    isOngoing = true,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        } catch (_: SecurityException) {
            ActivityCoordinator.remove("system:bluetooth")
        } catch (_: RuntimeException) {
            ActivityCoordinator.remove("system:bluetooth")
        }
    }
}
