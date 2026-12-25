package com.example.platform.wristband

import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object SessionBackup {
    fun dates(records: List<File>) = records.map { it.name.substringBefore('_') }
        .filter { it.length == 8 && it.all(Char::isDigit) }.groupingBy { it }.eachCount()

    fun select(records: List<File>, day: String?) =
        if (day == null) records else records.filter { it.name.startsWith(day + "_") }

    // Owns only the output stream. Never rename, move or open a source for writing.
    fun write(records: List<File>, output: OutputStream, checkpoint: (Int) -> Unit): List<String> {
        val incomplete = mutableListOf<String>()
        ZipOutputStream(output.buffered()).use { zip ->
            zip.setLevel(1)
            val buffer = ByteArray(65536)
            records.forEachIndexed { index, dir ->
                val id = dir.name
                require(id !in listOf(".", "..") && !id.contains('\\'))
                val files = dir.listFiles()?.filter { it.isFile && it.canonicalFile == File(dir.canonicalFile, it.name) }
                    ?: error("无法读取会话 $id")
                if (listOf("ecg", "events").any { kind ->
                        files.none { it.name == "session_${id}_$kind.csv" && it.length() > 0 }
                    }) incomplete.add(id)
                for (file in files) {
                    require(!file.name.contains('\\'))
                    val length = file.length()
                    val modified = file.lastModified()
                    zip.putNextEntry(ZipEntry("$id/${file.name}").apply { time = modified })
                    file.inputStream().use { input ->
                        var remaining = length
                        while (remaining > 0) {
                            checkpoint(index)
                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            check(n > 0) { "读取中断 $id" }
                            zip.write(buffer, 0, n)
                            remaining -= n
                        }
                    }
                    zip.closeEntry()
                    check(file.length() == length && file.lastModified() == modified) {
                        "会话 $id 正在变化，请结束采集后重试"
                    }
                }
                checkpoint(index + 1)
            }
            if (incomplete.isNotEmpty()) {
                zip.putNextEntry(ZipEntry("incomplete_sessions.txt"))
                zip.write(incomplete.joinToString("\n").toByteArray())
                zip.closeEntry()
            }
        }
        return incomplete
    }
}
