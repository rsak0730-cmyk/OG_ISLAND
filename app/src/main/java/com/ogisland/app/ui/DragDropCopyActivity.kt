package com.ogisland.app.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast

/** Optional text destination shown alongside compatible apps in the drag/share chooser. */
class DragDropCopyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.toString()?.takeIf(String::isNotBlank)
        if (text == null) {
            Toast.makeText(this, "No text to copy", Toast.LENGTH_SHORT).show()
        } else {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("OG Island drop", text))
            Toast.makeText(this, "Text copied", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
