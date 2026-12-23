package com.example.platform.wristband

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File

class WristbandCsvExporter(private val context: Context) {
    fun export(files: WristbandSessionFiles, rateHz: Int = WristbandOutputSettings(context).rateHz): String {
        require(rateHz in setOf(250,125,500,1000))
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/tVNS/${files.sessionId}/${rateHz}Hz"
        val rateLabel = if (rateHz == 250) "original_250Hz" else "${rateHz}Hz"
        exportOne(files.ecgFile, relativePath, rateHz.takeUnless { it == 250 }, "${files.ecgFile.nameWithoutExtension}_${rateLabel}.csv")
        exportOne(files.eventsFile, relativePath, displayName = "${files.eventsFile.nameWithoutExtension}_${rateLabel}.csv")
        return relativePath
    }

    private fun exportOne(source: File, relativePath: String, rateHz: Int? = null, displayName: String = source.name) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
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
                if (rateHz == null && !source.name.endsWith("_ecg.csv")) source.inputStream().use { input -> input.copyTo(output) }
                else {
                    val writer = output.bufferedWriter()
                    source.reader().use { input ->
                        if(rateHz == null) WristbandCsvResampler.copyOriginal(input, writer)
                        else WristbandCsvResampler.convert(input, writer, rateHz)
                    }
                    writer.flush()
                }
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
