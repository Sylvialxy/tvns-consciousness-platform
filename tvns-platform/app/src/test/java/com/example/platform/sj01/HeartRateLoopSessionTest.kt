package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HeartRateLoopSessionTest {
    @Test fun hardwareModeOverrideKeepsOutputUntilExplicitStop() = runBlocking {
        var stops = 0
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun startConfirmed() { error("手动接管后不应自动启动") }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig()), endpoint,
            this, { 100000L }, { _, _, _ -> }, {})
        session.start()
        session.hardwareModeChanged(3)
        session.tick()
        assertEquals(0, stops)
        assertEquals(HeartRateLoopPhase.MANUAL, session.engine.phase)
        session.stop()
        assertEquals(1, stops)
        assertTrue(session.closed)
    }
    @Test fun baseStartFailureStopsAndDoesNotCollectBaseline() = runBlocking {
        var stops = 0
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() { error("A 启动失败") }
            override suspend fun startConfirmed() { error("不应启动 B") }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(continuousBase = true)),
            endpoint, this, { 0L }, { _, _, _ -> }, {})
        session.start()
        assertTrue(session.closed)
        assertEquals(1, stops)
        assertEquals(0, session.engine.baselineProgressSeconds)
        assertEquals(HeartRateLoopPhase.ERROR, session.engine.phase)
    }
    @Test fun continuousBaseRunsBeforeBaselineAndReturnsAfterTrigger() = runBlocking {
        var now = 0L
        val commands = mutableListOf<String>()
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() { commands += "A" }
            override suspend fun startConfirmed() { commands += "B" }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { commands += "stop" }
            override fun release() { commands += "release" }
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(
            baselineSeconds = 30, continuousBase = true)), endpoint, this,
            { now }, { _, _, _ -> }, {})
        session.start()
        assertEquals(listOf("A"), commands)
        assertEquals(HeartRateLoopPhase.BASELINE, session.engine.phase)
        for (i in 1..40) {
            now = i * 1000L
            session.sample(TriggerEcgSample(i.toLong(), now, if (i <= 31) 70.0 else 85.0, null))
            session.tick()
        }
        assertEquals(listOf("A", "B", "A"), commands)
        assertEquals(HeartRateLoopPhase.COOLDOWN, session.engine.phase)
        session.stop()
        assertEquals(listOf("A", "B", "A", "stop", "release"), commands)
    }

    @Test fun stoppingPendingBaseCannotAcceptItsLateAcknowledgement() = runBlocking {
        val ack = CompletableDeferred<Unit>()
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() { ack.await() }
            override suspend fun startConfirmed() { error("不应启动 B") }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() {}
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(continuousBase = true)),
            endpoint, this, { 0L }, { _, _, _ -> }, {})
        session.start()
        assertEquals(HeartRateLoopPhase.PREPARING, session.engine.phase)
        session.stop()
        ack.complete(Unit); yield()
        assertTrue(session.closed)
        assertEquals(HeartRateLoopPhase.STOPPED, session.engine.phase)
    }

    @Test fun failedReturnToBaseStopsWholeSession() = runBlocking {
        var now = 0L
        var bases = 0
        var stops = 0
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() { if (++bases > 1) error("切换被拒绝") }
            override suspend fun startConfirmed() {}
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(
            baselineSeconds = 30, continuousBase = true)), endpoint, this,
            { now }, { _, _, _ -> }, {})
        session.start()
        for (i in 1..40) {
            now = i * 1000L
            session.sample(TriggerEcgSample(i.toLong(), now, if (i <= 31) 70.0 else 85.0, null))
            session.tick()
        }
        assertEquals(1, stops)
        assertEquals(HeartRateLoopPhase.ERROR, session.engine.phase)
    }
    @Test fun stopWhileStartIsPendingDoesNotAcceptLateStartAsRunning() = runBlocking {
        var now = 0L
        val acknowledgement = CompletableDeferred<Unit>()
        var stops = 0
        val events = mutableListOf<String>()
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun startConfirmed() { acknowledgement.await() }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30)),
            endpoint, this, { now }, { event, _, _ -> events += event }, {})
        session.start()
        for (i in 1..35) {
            now = i * 1000L
            session.sample(TriggerEcgSample(i.toLong(), now, if (i <= 31) 70.0 else 85.0, null))
        }
        assertEquals(HeartRateLoopPhase.STARTING, session.engine.phase)
        session.stop()
        acknowledgement.complete(Unit)
        yield()
        assertEquals(1, stops)
        assertTrue(session.closed)
        assertEquals(HeartRateLoopPhase.STOPPED, session.engine.phase)
    }
    @Test fun failedStopRemainsUnknownAndDoesNotEnterCooldown() = runBlocking {
        var now = 0L
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun startConfirmed() {}
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { error("蓝牙断开") }
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30)),
            endpoint, this, { now }, { _, _, _ -> }, {})
        session.start()
        session.stop()
        assertEquals(HeartRateLoopPhase.ERROR, session.engine.phase)
        assertTrue(session.engine.detail.contains("未知"))
    }
    @Test fun logFailurePreventsAnyStartAndRequestsStop() = runBlocking {
        var starts = 0
        var stops = 0
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun startConfirmed() { starts++ }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig()), endpoint, this,
            { 0 }, { _, _, _ -> error("磁盘已满") }, {})
        session.start()
        assertEquals(0, starts)
        assertEquals(1, stops)
        assertTrue(session.closed)
    }
    @Test fun fakeDeviceExecutesFullStartAndConfirmedStopSequence() = runBlocking {
        var now = 0L
        val commands = mutableListOf<String>()
        val events = mutableListOf<String>()
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun startConfirmed() { commands += "start" }
            override fun cancelPendingStart() { commands += "cancel" }
            override suspend fun stopConfirmed() { commands += "stop" }
            override fun release() { commands += "release" }
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30)),
            endpoint, this, { now }, { e, _, _ -> events += e }, {})
        session.start()
        for (i in 1..40) {
            now = i * 1000L
            session.sample(TriggerEcgSample(i.toLong(), now, if (i <= 31) 70.0 else 85.0, null))
            session.tick()
        }
        assertEquals(1, commands.count { it == "start" })
        assertEquals(1, commands.count { it == "stop" })
        assertEquals(HeartRateLoopPhase.COOLDOWN, session.engine.phase)
        assertTrue(events.indexOf("TRIGGER_DECISION") < events.indexOf("START_ACK"))
        assertTrue(events.indexOf("STOP_REQUEST") < events.indexOf("STOP_ACK"))
        session.stop()
        assertTrue(session.closed)
        assertEquals(1, commands.count { it == "release" })
    }
    @Test fun rejectedStartRequestsStopAndReportsError() = runBlocking {
        var now = 0L
        var stops = 0
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun startConfirmed() { error("设备拒绝启动") }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val session = HeartRateLoopSession(HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30)),
            endpoint, this, { now }, { _, _, _ -> }, {})
        session.start()
        for (i in 1..35) {
            now = i * 1000L
            session.sample(TriggerEcgSample(i.toLong(), now, if (i <= 31) 70.0 else 85.0, null))
        }
        assertTrue(session.closed)
        assertEquals(1, stops)
        assertEquals(HeartRateLoopPhase.ERROR, session.engine.phase)
    }
}
