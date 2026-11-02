package com.example.platform.cateye

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.example.platform.R
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exports one CatEye device session without changing or deleting the app's source files. */
object CatEyeSessionExporter {
    private val fileNames = listOf("notify.csv", "eeg.csv", "events.csv")

    fun writeZip(directory: File, output: OutputStream) {
        require(directory.isDirectory) { "猫眼会话目录不存在" }
        val files = fileNames.map { File(directory, it) }
        check(files.all { it.isFile }) { "猫眼采集文件不完整" }
        val completed = File(directory, "events.csv").useLines { lines ->
            lines.any { it.contains(",\"USER_STOP\",") || it.contains(",\"USER_DISCONNECT\",") || it.contains(",\"USER_END_ALL\",") }
        }
        ZipOutputStream(output).use { zip ->
            files.forEach { file ->
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write(("猫眼 EEG 会话：${directory.name}\n" +
                "文件：notify.csv 原始 BLE 通知；eeg.csv 逐点原始值；events.csv 开始、停止和重连事件。\n" +
                "${if (completed) "已找到正常停止事件。" else "没有正常停止事件：可能异常结束，数据完整性需复核。"}\n" +
                "eeg_raw 为未标定的有符号原始值，不能当作 μV；接收时间不是设备采样时间。\n" +
                "多台猫眼记录按设备分开保存；文件关联不代表硬件时钟同步。\n")
                .toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    fun export(context: Context, directory: File): String {
        val name = "CatEye_${directory.name}.zip"
        val path = "${Environment.DIRECTORY_DOWNLOADS}/${context.getString(R.string.export_folder)}/脑电采集"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, path)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("无法在下载目录创建导出文件")
        try {
            val output = resolver.openOutputStream(uri) ?: error("无法打开导出文件")
            output.use { writeZip(directory, it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return "$path/$name"
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }
}
