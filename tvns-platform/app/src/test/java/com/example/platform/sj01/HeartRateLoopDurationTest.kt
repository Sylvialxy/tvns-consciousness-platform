package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HeartRateLoopDurationTest {
    @Test fun timeoutReportsStageWithoutExtendingDeadline() {
        val first = HeartRateLoop(HeartRateLoopConfig()) { "未收到腕表心电包" }
        first.start(0)
        first.tick(12001)
        assertTrue(first.stopReason.contains("首帧超时"))
        assertTrue(first.stopReason.contains("未收到腕表心电包"))
        val next = HeartRateLoop(HeartRateLoopConfig())
        next.start(0)
        next.sample(TriggerEcgSample(1,1000,null,null,"等待窗口"),1000)
        next.tick(4001)
        assertTrue(next.stopReason.contains("分析帧中断"))
    }
    @Test fun ninetySecondBReturnsToAUnlessTotalDeadlineArrivesFirst() = runBlocking {
        for (total in listOf(180, 120)) {
            var now=0L
            val commands=mutableListOf<Pair<String,Long>>()
            val endpoint=object:HeartRateLoopEndpoint {
                override suspend fun baseConfirmed() { commands += "A" to now }
                override suspend fun startConfirmed() { commands += "B" to now }
                override fun cancelPendingStart() {}
                override suspend fun stopConfirmed() { commands += "stop" to now }
                override fun release() {}
            }
            val engine=HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30,sustainSeconds=1,
                stimulationSeconds=90,continuousBase=true,totalSeconds=total))
            val session=HeartRateLoopSession(engine,endpoint,this,{now},{_,_,_->},{})
            session.start()
            for(i in 1..total) {
                now=i*1000L
                session.sample(TriggerEcgSample(i.toLong(),now,if(i<=31)70.0 else 90.0,null))
                session.tick()
                val bStart=commands.firstOrNull { it.first=="B" }?.second
                if(bStart!=null && now==bStart+61000) assertEquals(HeartRateLoopPhase.STIMULATING,engine.phase)
            }
            val bStart=commands.single { it.first=="B" }.second
            assertEquals(total*1000L,commands.single { it.first=="stop" }.second)
            if(total==180) assertEquals(bStart+90000,commands.last { it.first=="A" }.second)
            else assertEquals(1,commands.count { it.first=="A" })
            assertTrue(session.closed)
            assertEquals(HeartRateLoopPhase.STOPPED,engine.phase)
        }
    }

    @Test(expected=IllegalArgumentException::class) fun bCannotExceedTotalDuration() {
        HeartRateLoopConfig(stimulationSeconds=121,totalSeconds=120)
    }

    @Test(expected=IllegalArgumentException::class) fun bDurationMustBePositive() {
        HeartRateLoopConfig(stimulationSeconds=0)
    }

    @Test fun twoCyclesAreRecordedBeforeTotalTimeStopsEvenDuringB() = runBlocking {
        var now = 0L
        val commands = mutableListOf<String>()
        val events = mutableListOf<String>()
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() { commands += "A" }
            override suspend fun startConfirmed() { commands += "B" }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { commands += "stop" }
            override fun release() { commands += "release" }
        }
        val engine = HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30, sustainSeconds=1,
            stimulationSeconds=5, cooldownSeconds=1, recoverySeconds=1, continuousBase=true, totalSeconds=50))
        val session = HeartRateLoopSession(engine, endpoint, this, { now }, { e, _, _ -> events += e }, {})
        session.start()
        for(i in 1..50) {
            now = i * 1000L
            val hr = when(i) { in 32..35, in 47..50 -> 90.0; else -> 70.0 }
            session.sample(TriggerEcgSample(i.toLong(), now, hr, null))
            session.tick()
        }
        assertEquals(listOf("A","B","A","B","stop","release"), commands)
        assertEquals(2, engine.triggerCount)
        assertEquals(2, engine.successfulTriggers)
        assertEquals(2, events.count { it == "TRIGGER_DECISION" })
        assertEquals(2, events.count { it == "START_ACK" })
        assertTrue(events.contains("TOTAL_DURATION_REACHED"))
        assertTrue(session.closed)
        assertEquals(HeartRateLoopPhase.STOPPED, engine.phase)
    }

    @Test fun totalClockStartsAtFirstBaseAckAndSurvivesManualTakeover() = runBlocking {
        var now = 0L
        val baseAck = CompletableDeferred<Unit>()
        var stops = 0
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() { baseAck.await() }
            override suspend fun startConfirmed() {}
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val engine = HeartRateLoop(HeartRateLoopConfig(continuousBase=true,totalSeconds=60))
        val session = HeartRateLoopSession(engine,endpoint,this,{now},{_,_,_->},{})
        session.start()
        now = 5000; baseAck.complete(Unit); yield()
        assertEquals(65000L, engine.totalDeadlineMs)
        session.hardwareModeChanged(3)
        now = 64999; session.tick(); assertEquals(0, stops)
        now = 65000; session.tick(); assertEquals(1, stops)
        assertEquals(HeartRateLoopPhase.STOPPED,engine.phase)
    }

    @Test fun deadlineCancelsPendingReturnAndLateAckCannotRestartLoop() = runBlocking {
        var now = 0L
        var baseCalls = 0
        var stops = 0
        val returnAck = CompletableDeferred<Unit>()
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() { if(++baseCalls > 1) returnAck.await() }
            override suspend fun startConfirmed() {}
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val engine = HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30, sustainSeconds=1,
            stimulationSeconds=1, continuousBase=true,totalSeconds=40))
        val session=HeartRateLoopSession(engine,endpoint,this,{now},{_,_,_->},{})
        session.start()
        for(i in 1..35) {
            now=i*1000L
            session.sample(TriggerEcgSample(i.toLong(),now,if(i<=31)70.0 else 90.0,null)); session.tick()
        }
        assertEquals(HeartRateLoopPhase.RETURNING,engine.phase)
        now=40000;session.tick()
        returnAck.complete(Unit);yield()
        assertEquals(1,stops)
        assertEquals(HeartRateLoopPhase.STOPPED,engine.phase)
        assertTrue(session.closed)
    }

    @Test fun deadlineWhileWaitingForBDoesNotCountLateAckAsSuccess() = runBlocking {
        var now=0L
        var stops=0
        val ack=CompletableDeferred<Unit>()
        val events=mutableListOf<String>()
        val endpoint=object:HeartRateLoopEndpoint {
            override suspend fun baseConfirmed() {}
            override suspend fun startConfirmed() { ack.await() }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val engine=HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30,sustainSeconds=1,continuousBase=true,totalSeconds=35))
        val session=HeartRateLoopSession(engine,endpoint,this,{now},{e,_,_->events+=e},{})
        session.start()
        for(i in 1..34) {
            now=i*1000L
            session.sample(TriggerEcgSample(i.toLong(),now,if(i<=31)70.0 else 90.0,null));session.tick()
        }
        assertEquals(HeartRateLoopPhase.STARTING,engine.phase)
        now=35000;session.tick();ack.complete(Unit);yield()
        assertEquals(1,engine.triggerCount)
        assertEquals(0,engine.successfulTriggers)
        assertFalse(events.contains("START_ACK"))
        assertEquals(1,stops)
        assertTrue(session.closed)
    }
}
