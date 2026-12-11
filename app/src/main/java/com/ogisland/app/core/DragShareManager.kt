package com.ogisland.app.core

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.DragEvent
import android.view.View
import android.widget.Toast
import com.ogisland.app.ui.DragDropCopyActivity

/** Converts Android's explicit drag ClipData into a complete, type-aware destination chooser. */
object DragShareManager {
    private val releaseHandler = Handler(Looper.getMainLooper())
    private val heldPermissions = LinkedHashSet<android.view.DragAndDropPermissions>()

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
        val clip = event.clipData ?: return false
        if (clip.itemCount == 0) return false
        val hostActivity = activityFrom(view.context)
        val permissions = if (Build.VERSION.SDK_INT >= 24) {
            hostActivity?.let { activity -> runCatching { activity.requestDragAndDropPermissions(event) }.getOrNull() }
        } else null

        return try {
            val uris = ArrayList<Uri>()
            val texts = ArrayList<String>()
            for (index in 0 until clip.itemCount) {
                val item = clip.getItemAt(index)
                val uri = item.uri ?: item.intent?.data
                if (uri != null && uri !in uris) uris += uri
                item.text?.toString()?.takeIf(String::isNotBlank)?.let(texts::add)
                item.htmlText?.takeIf(String::isNotBlank)?.let { html ->
                    if (item.text.isNullOrBlank()) texts += html
                }
            }
            if (uris.isEmpty() && texts.isEmpty()) {
                permissions?.release()
                Toast.makeText(view.context, "This item has no shareable text or content URI", Toast.LENGTH_LONG).show()
                return false
            }
            if (uris.isNotEmpty() && permissions == null) {
                // Android grants URI drag access to Activities, not service-backed application-overlay Views.
                // Reject instead of launching a chooser that would open with an expired/unavailable grant.
                Toast.makeText(view.context, "Android did not provide temporary file access for this overlay drop", Toast.LENGTH_LONG).show()
                return false
            }

            val mimeType = commonMimeType(clip.description)
            val shareIntent = when {
                uris.size > 1 -> Intent(Intent.ACTION_SEND_MULTIPLE)
                else -> Intent(Intent.ACTION_SEND)
            }.apply {
                type = mimeType
                if (uris.size > 1) putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                else uris.firstOrNull()?.let { putExtra(Intent.EXTRA_STREAM, it) }
                if (texts.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, texts.joinToString("\n"))
                clipData = ClipData(clip)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Choose a destination")
            val initialIntents = ArrayList<Intent>()
            uris.singleOrNull()?.let { uri ->
                initialIntents += Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mimeType)
                    clipData = ClipData(clip)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            texts.joinToString("\n").takeIf(String::isNotBlank)?.let { text ->
                initialIntents += Intent(view.context, DragDropCopyActivity::class.java)
                    .setAction(Intent.ACTION_PROCESS_TEXT)
                    .putExtra(Intent.EXTRA_TEXT, text)
            }
            if (initialIntents.isNotEmpty()) {
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, initialIntents.toTypedArray())
            }
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            view.context.startActivity(chooser)
            permissions?.let(::holdPermissionBriefly)
            true
        } catch (_: Exception) {
            permissions?.release()
            Toast.makeText(view.context, "Android could not open a destination for this item", Toast.LENGTH_LONG).show()
            false
        }
    }

    /** Reliable picker-based share route for files when an overlay drag cannot receive URI grants. */
    fun shareUris(context: Context, uris: List<Uri>, mimeType: String = "*/*"): Boolean {
        val uniqueUris = uris.distinct()
        if (uniqueUris.isEmpty()) return false
        return try {
            val multiple = uniqueUris.size > 1
            val shareIntent = Intent(if (multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                if (multiple) putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uniqueUris))
                else putExtra(Intent.EXTRA_STREAM, uniqueUris.first())
                val clip = ClipData.newUri(context.contentResolver, "OG Island files", uniqueUris.first())
                uniqueUris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Share selected files")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            Toast.makeText(context, "Android could not share the selected file", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun commonMimeType(description: ClipDescription): String {
        val mimeTypes = (0 until description.mimeTypeCount)
            .map(description::getMimeType)
            .filterNot { it == "text/uri-list" }
            .distinct()
        val specificTypes = mimeTypes.filter { '/' in it && !it.endsWith("/*") }.distinct()
        return when {
            specificTypes.size > 1 -> "*/*"
            specificTypes.isNotEmpty() -> specificTypes.first()
            else -> mimeTypes.firstOrNull() ?: "*/*"
        }
    }

    private fun holdPermissionBriefly(permission: android.view.DragAndDropPermissions) {
        synchronized(heldPermissions) { heldPermissions += permission }
        releaseHandler.postDelayed({
            synchronized(heldPermissions) { heldPermissions.remove(permission) }
            runCatching { permission.release() }
        }, PERMISSION_HOLD_MS)
    }

    private const val PERMISSION_HOLD_MS = 5 * 60 * 1_000L
}
