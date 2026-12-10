package com.ogisland.app.service

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Read-only, grant-based access to OG Island's own screen-recording files. */
class ScreenRecordingFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = recordingFile(uri)
        val columns = projection?.map { it }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { column ->
                when (column) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> file.length()
                    else -> null
                }
            })
        }
    }

    override fun getType(uri: Uri): String = "video/mp4"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Recording files are read-only")
        val file = recordingFile(uri)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun recordingFile(uri: Uri): File {
        val app = context?.applicationContext ?: throw FileNotFoundException("Provider is not attached")
        if (uri.authority != authority(app) || uri.pathSegments.size != 2 || uri.pathSegments[0] != "recordings") {
            throw FileNotFoundException("Invalid recording URI")
        }
        val name = uri.pathSegments[1]
        if (name != File(name).name || !name.endsWith(".mp4", ignoreCase = true)) {
            throw FileNotFoundException("Invalid recording name")
        }
        val directory = app.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            ?: throw FileNotFoundException("Movies storage is unavailable")
        val canonicalDirectory = directory.canonicalFile
        val file = File(canonicalDirectory, name).canonicalFile
        if (file.parentFile != canonicalDirectory || !file.isFile) throw FileNotFoundException("Recording does not exist")
        return file
    }

    companion object {
        fun uriFor(context: Context, file: File): Uri = Uri.Builder()
            .scheme("content")
            .authority(authority(context.applicationContext))
            .appendPath("recordings")
            .appendPath(file.name)
            .build()

        private fun authority(context: Context) = "${context.packageName}.recordings"
    }
}
