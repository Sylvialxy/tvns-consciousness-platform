package com.example.platform.plan

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.example.platform.R
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object RunExporter {
    fun export(context: Context, directory: File): String {
        val name = "PNS_Run_${directory.name}.zip"
        val path = "${Environment.DIRECTORY_DOWNLOADS}/${context.getString(R.string.export_folder)}/方案记录"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, path); put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("无法创建导出文件")
        try {
            ZipOutputStream(resolver.openOutputStream(uri) ?: error("无法打开导出文件")).use { zip ->
                directory.listFiles()?.filter { it.isFile && it.name in setOf("plan.json", "summary.json", "events.jsonl", "metrics.csv", "recording_links.jsonl") }
                    ?.forEach { file -> zip.putNextEntry(ZipEntry(file.name)); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry() }
                zip.putNextEntry(ZipEntry("README.txt"))
                zip.write("方案快照、实际执行事件、HRV指标与原始采集文件关联清单。原始ECG和EEG文件需另行导出；文件关联不表示硬件同步。".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return "$path/$name"
        } catch (error: Exception) { resolver.delete(uri, null, null); throw error }
    }
}
