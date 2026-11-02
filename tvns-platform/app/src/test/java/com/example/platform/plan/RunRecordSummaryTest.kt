package com.example.platform.plan

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RunRecordSummaryTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun malformedFilesRemainVisibleForReview() {
        val directory = temp.newFolder("broken")
        File(directory, "summary.json").writeText("not json")
        val record = RunRecordSummary.read(directory)
        assertEquals("记录待核对", record.title)
        assertEquals("记录待核对", record.resultLabel)
        assertEquals("停止待核对", record.stopLabel)
        assertTrue(record.needsReview)
    }
    @Test fun completedRunRequiresConfirmedStop() {
        val directory = temp.newFolder("run")
        File(directory, "summary.json").writeText("""{"result":"COMPLETED","stopConfirmed":false,"startedAt":"2026-10-27T09:48:56Z","subjectCode":"P01"}""")
        val record = RunRecordSummary.read(directory)
        assertEquals("P01", record.subject)
        assertEquals("2026-10-27 17:48:56", record.time())
        assertEquals("已完成", record.resultLabel)
        assertTrue(record.needsReview)
        assertEquals("停止未确认", record.stopLabel)
    }
    @Test fun acquisitionLinksDeduplicateAndSkipMalformedLines() {
        val directory = temp.newFolder("linked")
        val line = """{"links":{"ecgDirectory":"/ecg/a","eeg":[{"address":"A","directory":"/eeg/a"}]}}"""
        File(directory, "recording_links.jsonl").writeText(line + "\ninvalid\n" + line)
        val record = RunRecordSummary.read(directory)
        assertEquals(setOf("/ecg/a"), record.ecg)
        assertEquals(setOf("A" to "/eeg/a"), record.eeg)
    }
    @Test fun ongoingRunIsNotPresentedAsFailedStop() {
        val directory = temp.newFolder("active")
        File(directory, "summary.json").writeText("""{"result":"IN_PROGRESS","stopConfirmed":null}""")
        val record = RunRecordSummary.read(directory)
        assertEquals("执行中待确认", record.stopLabel)
        assertFalse(record.needsReview)
    }
}
