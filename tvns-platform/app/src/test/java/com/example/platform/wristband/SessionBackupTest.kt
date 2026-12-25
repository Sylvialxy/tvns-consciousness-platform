package com.example.platform.wristband

import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionBackupTest {
    @get:Rule val temp = TemporaryFolder()

    private fun session(id: String) = temp.newFolder(id).apply {
        for (suffix in listOf("ecg.csv","events.csv","notifications.bin"))
            File(this,"session_${id}_$suffix").writeBytes(byteArrayOf(0,1,-1) + id.toByteArray())
    }

    @Test fun allPagesAndFilteredDatePreserveBytes() {
        val all = (1..94).map { session(if (it <= 82) "20261223_$it" else "20261214_$it") }
        check(SessionBackup.dates(all)["20261214"] == 12)
        for (day in listOf(null,"20261214")) {
            val records = SessionBackup.select(all,day)
            check(records.size == if (day == null) 94 else 12)
            val files = records.flatMap { it.listFiles()!!.asList() }.associateWith { it.readBytes() }
            val output = temp.newFile()
            check(SessionBackup.write(records,output.outputStream()) {}.isEmpty())
            ZipFile(output).use { zip ->
                check(zip.size() == files.size)
                for ((f,bytes) in files) {
                    val entry = zip.getEntry("${f.parentFile.name}/${f.name}")
                    check(zip.getInputStream(entry).use { it.readBytes() }.contentEquals(bytes))
                    check(f.readBytes().contentEquals(bytes))
                }
            }
        }
    }

    @Test fun missingFilesAreReported() {
        val dir = temp.newFolder("20261214_1")
        val file = File(dir,"session_20261214_1_ecg.csv")
        file.writeText("original")
        val zip = temp.newFile()
        check(SessionBackup.write(listOf(dir),zip.outputStream()) {} == listOf(dir.name))
        ZipFile(zip).use { check(it.getEntry("incomplete_sessions.txt") != null) }
        check(file.readText()=="original")
    }

    @Test fun interruptedBackupLeavesOriginalsUntouched() {
        val dir = session("20261214_1")
        val before = dir.listFiles()!!.associateWith { it.readBytes() }
        val result = runCatching {
            SessionBackup.write(listOf(dir),ByteArrayOutputStream()) { error("interrupted") }
        }
        check(result.isFailure && before.all { (file,data) -> file.readBytes().contentEquals(data) })
    }
}
