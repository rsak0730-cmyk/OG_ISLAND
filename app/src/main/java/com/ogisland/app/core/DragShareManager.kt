package com.ogisland.app.core

import android.app.Activity
import android.content.ClipDescription
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.DragEvent
import android.view.View

/** Forwards only data an originating app has explicitly placed on Android's drag-and-drop clip. */
object DragShareManager {
    fun accepts(description: ClipDescription?): Boolean {
        if (description == null) return false
        val supported = listOf("text/*", "image/*", "video/*", "audio/*", "application/*", "*/*")
        return (0 until description.mimeTypeCount).any { index ->
            val actual = description.getMimeType(index)
            supported.any { ClipDescription.compareMimeTypes(actual, it) }
        }
    }

    private fun activityFrom(context: Context): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    fun shareFromDrop(view: View, event: DragEvent): Boolean {
        if (event.action != DragEvent.ACTION_DROP || !accepts(event.clipDescription)) return false
        val permissions = if (Build.VERSION.SDK_INT >= 24) {
            activityFrom(view.context)?.let { activity ->
                runCatching { activity.requestDragAndDropPermissions(event) }.getOrNull()
            }
        } else null
        return try {
            val clip = event.clipData ?: return false
            val item = clip.getItemAt(0)
            val uri = item.uri ?: item.intent?.data
            val text = item.text?.toString() ?: item.htmlText
            val mime = (0 until clip.description.mimeTypeCount)
                .asSequence()
                .map { clip.description.getMimeType(it) }
                .firstOrNull { it != "text/uri-list" }
                ?: "text/plain"
            val share = Intent(Intent.ACTION_SEND).apply {
                type = mime
                when {
                    uri != null -> {
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(view.context.contentResolver, "Shared item", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    text != null -> putExtra(Intent.EXTRA_TEXT, text)
                    else -> {
                        val firstUri = clip.getItemAt(0).uri as? Uri
                        if (firstUri != null) putExtra(Intent.EXTRA_STREAM, firstUri)
                    }
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            view.context.startActivity(Intent.createChooser(share, "Share with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        } finally {
            permissions?.release()
        }
    }
}
