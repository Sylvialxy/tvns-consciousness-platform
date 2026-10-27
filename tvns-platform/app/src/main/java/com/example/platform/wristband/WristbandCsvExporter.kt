package com.example.platform.wristband

import android.content.ContentValues
import android.content.Context
import com.example.platform.R
import android.os.Environment
import android.provider.MediaStore
import java.io.File

class WristbandCsvExporter(private val context: Context) {
    fun export(files: WristbandSessionFiles): String {
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/${context.getString(R.string.export_folder)}/${files.sessionId}"
        exportOne(files.ecgFile, relativePath)
        exportOne(files.eventsFile, relativePath)
        return relativePath
    }

    private fun exportOne(source: File, relativePath: String) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, source.name)
            put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ) { "无法在下载目录创建 ${source.name}" }

        try {
            resolver.openOutputStream(uri, "w").use { output ->
                checkNotNull(output) { "无法打开导出文件 ${source.name}" }
                source.inputStream().use { input -> input.copyTo(output) }
            }
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }, null, null)
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }
}
