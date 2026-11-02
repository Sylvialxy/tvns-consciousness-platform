package com.example.platform.cateye

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class CatEyeSessionExporterTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun exportContainsAllRawFilesUnchangedAndExplainsCalibration() {
        val session = temp.newFolder("session")
        val notify = byteArrayOf(0x41, 0x41, 0x00, 0xFF.toByte())
        session.resolve("notify.csv").writeBytes(notify)
        session.resolve("eeg.csv").writeText("sample_index,eeg_raw\n0,-32768\n")
        session.resolve("events.csv").writeText("time_ms,event,details\n1,\"USER_STOP\",\"ok\"\n")
        val output = ByteArrayOutputStream()
        CatEyeSessionExporter.writeZip(session, output)

        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        assertEquals(setOf("notify.csv", "eeg.csv", "events.csv", "README.txt"), entries.keys)
        assertArrayEquals(notify, entries["notify.csv"])
        assertTrue(entries.getValue("eeg.csv").toString(Charsets.UTF_8).contains("-32768"))
        assertTrue(entries.getValue("README.txt").toString(Charsets.UTF_8).contains("未标定"))
    }

    @Test(expected = IllegalStateException::class)
    fun missingSourceFileCannotProduceApparentlyCompleteArchive() {
        val session = temp.newFolder("missing")
        session.resolve("eeg.csv").writeText("sample_index,eeg_raw\n")
        CatEyeSessionExporter.writeZip(session, ByteArrayOutputStream())
    }
}
