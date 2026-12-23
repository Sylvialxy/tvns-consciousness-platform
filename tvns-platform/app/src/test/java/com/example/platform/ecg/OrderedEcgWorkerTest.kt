package com.example.platform.ecg

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class OrderedEcgWorkerTest {
    @Test fun blockedPreviewDoesNotDelayControlAndOverloadBreaksContinuity() {
        val preview = OrderedEcgWorker("slow", 2) { throw it }
        val control = OrderedEcgWorker("control") { throw it }
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val seen = mutableListOf<Pair<Int,Boolean>>()
        preview.submit { started.countDown(); release.await(5,TimeUnit.SECONDS) }
        try {
            assertTrue(started.await(2,TimeUnit.SECONDS))
            for (i in 1..4) preview.submit { gap ->
                seen.add(i to gap)
                if (i == 4) done.countDown()
            }
            control.submit { delivered.countDown() }
            assertTrue(delivered.await(2,TimeUnit.SECONDS))
        } finally { release.countDown() }
        assertTrue(done.await(2,TimeUnit.SECONDS))
        assertEquals(listOf(3 to true, 4 to false),seen)
    }

    @Test fun analysisFailureMarksNextPacketOnly() {
        val worker = OrderedEcgWorker("fault") {}
        val seen = mutableListOf<Boolean>()
        val done = CountDownLatch(1)
        worker.submit { error("test failure") }
        worker.submit { seen.add(it) }
        worker.submit { seen.add(it); done.countDown() }
        assertTrue(done.await(2,TimeUnit.SECONDS))
        assertEquals(listOf(true,false),seen)
    }
}
