package com.ogisland.app.core

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.webkit.URLUtil
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity
import java.util.UUID

/**
 * Tracks only downloads explicitly started by the user through OG Island. Android's public
 * DownloadManager performs the transfer; we never read arbitrary files or other apps' downloads.
 */
class DownloadManagerActivityMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private val poll = object : Runnable {
        override fun run() {
            if (!started) return
            refresh(appContext)
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    fun start() {
        if (started) return
        started = true
        refresh(appContext)
        handler.postDelayed(poll, POLL_INTERVAL_MS)
    }

    fun stop() {
        started = false
        handler.removeCallbacks(poll)
        ActivityCoordinator.removeWhere { it.downloadId != null }
    }

    companion object {
        private const val PREFS = "og_island_downloads"
        private const val KEY_TRACKED_IDS = "tracked_ids"
        private const val DOWNLOAD_TITLE_PREFIX = "OG Island · "
        private const val OWNED_DESCRIPTION = "Downloaded by OG Island"
        private const val POLL_INTERVAL_MS = 1_500L
        private val lock = Any()

        fun isHttpsUrl(value: String): Boolean = runCatching {
            val uri = java.net.URI(value.trim())
            uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null &&
                (uri.port == -1 || uri.port in 1..65_535)
        }.getOrDefault(false)

        /** Returns the platform download ID, or null for invalid URLs or a failed enqueue. */
        fun enqueue(context: Context, value: String): Long? {
            val app = context.applicationContext
            val url = value.trim()
            if (!isHttpsUrl(url)) return null
            return runCatching {
                val displayName = URLUtil.guessFileName(url, null, null)
                    .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
                    .trim('.', ' ')
                    .take(100)
                    .ifBlank { "download.bin" }
                val uniqueSuffix = "${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}"
                val extensionAt = displayName.lastIndexOf('.').takeIf { it > 0 && it < displayName.lastIndex }
                val fileName = if (extensionAt == null) {
                    "$displayName-$uniqueSuffix"
                } else {
                    "${displayName.substring(0, extensionAt)}-$uniqueSuffix${displayName.substring(extensionAt)}"
                }
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle("$DOWNLOAD_TITLE_PREFIX$displayName")
                    .setDescription(OWNED_DESCRIPTION)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, fileName)
                val id = manager(app).enqueue(request)
                track(app, id)
                refresh(app)
                id
            }.getOrNull()
        }

        /** Filters the system DownloadManager notification when it belongs to one of our tracked IDs. */
        fun isOwnDownloadNotification(context: Context, packageName: String, title: String, text: String): Boolean {
            if (packageName != "com.android.providers.downloads" && packageName != "com.android.providers.downloads.ui") return false
            val content = "$title $text"
            val visibleTitle = title.trim()
            val hasOwnedMarker = visibleTitle.startsWith(DOWNLOAD_TITLE_PREFIX, ignoreCase = true) ||
                content.contains(OWNED_DESCRIPTION, ignoreCase = true)
            if (!hasOwnedMarker || visibleTitle.isBlank()) return false
            val app = context.applicationContext
            val downloadManager = runCatching { manager(app) }.getOrNull() ?: return false
            return trackedIds(app).any { id ->
                val cursor = runCatching { downloadManager.query(DownloadManager.Query().setFilterById(id)) }.getOrNull()
                    ?: return@any false
                cursor.use { it.moveToFirst() && it.getColumnString(DownloadManager.COLUMN_TITLE).equals(visibleTitle, ignoreCase = true) }
            }
        }

        /** Refreshes state for only app-enqueued IDs. */
        fun refresh(context: Context) {
            val app = context.applicationContext
            val downloadManager = runCatching { manager(app) }.getOrNull() ?: return
            trackedIds(app).forEach { id ->
                val cursor = runCatching { downloadManager.query(DownloadManager.Query().setFilterById(id)) }.getOrNull()
                if (cursor == null) return@forEach
                cursor.use {
                    if (!it.moveToFirst()) {
                        untrack(app, id)
                        ActivityCoordinator.remove(activityId(id))
                        return@use
                    }
                    val rawTitle = it.getColumnString(DownloadManager.COLUMN_TITLE)
                    val title = rawTitle.removePrefix(DOWNLOAD_TITLE_PREFIX).ifBlank { "Download $id" }
                    val status = it.getColumnInt(DownloadManager.COLUMN_STATUS)
                    val reason = it.getColumnInt(DownloadManager.COLUMN_REASON)
                    val downloaded = it.getColumnLong(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0L)
                    val total = it.getColumnLong(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val isOngoing = status == DownloadManager.STATUS_PENDING ||
                        status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PAUSED
                    val progress = if (total > 0L) (downloaded.toDouble() / total).toFloat().coerceIn(0f, 1f) else null
                    val detail = when (status) {
                        DownloadManager.STATUS_PENDING -> "Queued"
                        DownloadManager.STATUS_RUNNING -> "Downloading · ${formatBytes(downloaded)}${total.takeIf { it > 0L }?.let { " of ${formatBytes(it)}" }.orEmpty()}"
                        DownloadManager.STATUS_PAUSED -> "Paused · ${formatBytes(downloaded)}${total.takeIf { it > 0L }?.let { " of ${formatBytes(it)}" }.orEmpty()}"
                        DownloadManager.STATUS_SUCCESSFUL -> "Complete · ${formatBytes(downloaded)}"
                        DownloadManager.STATUS_FAILED -> "Failed · code $reason"
                        else -> "Download status unavailable"
                    }
                    ActivityCoordinator.update(
                        IslandActivity(
                            id = activityId(id),
                            kind = ActivityKind.DOWNLOAD,
                            title = title.take(96),
                            detail = detail.take(128),
                            sourcePackage = app.packageName,
                            progress = progress,
                            downloadId = id,
                            isOngoing = isOngoing,
                            hasContentIntent = status == DownloadManager.STATUS_SUCCESSFUL,
                            canDismiss = !isOngoing,
                        ),
                    )
                }
            }
        }

        /** Open only completed files from OG Island's app-owned DownloadManager requests. */
        fun open(context: Context, id: Long): Boolean {
            val app = context.applicationContext
            val downloadManager = runCatching { manager(app) }.getOrNull() ?: return false
            val uri = runCatching { downloadManager.getUriForDownloadedFile(id) }.getOrNull() ?: return false
            val mime = runCatching { downloadManager.getMimeTypeForDownloadedFile(id) }.getOrNull() ?: "*/*"
            return runCatching {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(Intent.createChooser(view, "Open downloaded file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }

        /** Cancels active transfers; completed files are left intact when their pill is dismissed. */
        fun cancelOrDismiss(context: Context, id: Long): Boolean {
            val app = context.applicationContext
            val downloadManager = runCatching { manager(app) }.getOrNull() ?: return false
            val cursor = runCatching { downloadManager.query(DownloadManager.Query().setFilterById(id)) }.getOrNull()
            var status: Int? = null
            cursor?.use {
                if (it.moveToFirst()) status = it.getColumnInt(DownloadManager.COLUMN_STATUS)
            }
            val removed = when (status) {
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED ->
                    runCatching { downloadManager.remove(id) > 0 }.getOrDefault(false)
                null -> false
                else -> true
            }
            if (!removed) return false
            untrack(app, id)
            ActivityCoordinator.remove(activityId(id))
            return true
        }

        private fun manager(context: Context): DownloadManager =
            context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        private fun activityId(id: Long) = "download:$id"

        private fun track(context: Context, id: Long) = synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_TRACKED_IDS, emptySet()).orEmpty().toMutableSet()
            ids += id.toString()
            prefs.edit().putStringSet(KEY_TRACKED_IDS, ids).apply()
        }

        private fun untrack(context: Context, id: Long) = synchronized(lock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_TRACKED_IDS, emptySet()).orEmpty().toMutableSet()
            ids.remove(id.toString())
            prefs.edit().putStringSet(KEY_TRACKED_IDS, ids).apply()
        }

        private fun trackedIds(context: Context): List<Long> = synchronized(lock) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet(KEY_TRACKED_IDS, emptySet()).orEmpty()
                .mapNotNull(String::toLongOrNull)
        }

        private fun formatBytes(value: Long): String = when {
            value >= 1_000_000_000L -> "%.1f GB".format(value / 1_000_000_000f)
            value >= 1_000_000L -> "%.1f MB".format(value / 1_000_000f)
            value >= 1_000L -> "%.0f KB".format(value / 1_000f)
            else -> "$value B"
        }

        private fun android.database.Cursor.getColumnString(name: String): String =
            getString(getColumnIndexOrThrow(name)).orEmpty()

        private fun android.database.Cursor.getColumnInt(name: String): Int =
            getInt(getColumnIndexOrThrow(name))

        private fun android.database.Cursor.getColumnLong(name: String): Long =
            getLong(getColumnIndexOrThrow(name))
    }
}
