package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class LoopStopPresentationTest {
    @Test fun startRejectionHasActionableGuidanceWithoutInventingAReason() {
        val engine=HeartRateLoop(HeartRateLoopConfig())
        engine.start(0);engine.fault("基础刺激 A 失败：命令 0x12 被拒绝，结果码 3",1000);engine.stopped(1100)
        assertTrue(LoopStopPresentation.message(engine).contains("设备未返回具体原因"))
        assertFalse(LoopStopPresentation.message(engine).contains("0x12"))
        assertTrue(LoopStopPresentation.guidance(engine)!!.contains("刷新状态"))
        assertTrue(engine.stopReason.contains("0x12")) // Raw diagnostics remain intact.
    }
    @Test fun unrelatedCommandOrResultCodeDoesNotBecomeAStartRejection() {
        for(reason in listOf("命令 0x36 被拒绝，结果码 3","命令 0x12 被拒绝，结果码 30")) {
            val engine=HeartRateLoop(HeartRateLoopConfig())
            engine.start(0);engine.fault(reason,1000)
            assertNull(LoopStopPresentation.guidance(engine))
        }
    }
    @Test fun faultReasonSurvivesAcknowledgedStopAndRestartClearsConfirmation() {
        val engine=HeartRateLoop(HeartRateLoopConfig())
        engine.start(0);engine.fault("ECG 断流或连续无效",1000)
        assertFalse(engine.stopConfirmed)
        assertTrue(LoopStopPresentation.message(engine).contains("停止未确认"))
        engine.stopped(1100)
        assertEquals("因ECG 断流或连续无效结束闭环，设备已确认停止",LoopStopPresentation.message(engine))
        assertEquals("ECG 断流或连续无效",engine.endReason)
        engine.start(2000);assertFalse(engine.stopConfirmed)
    }
    @Test fun failedStopCannotClaimConfirmationUntilExplicitVerifiedRetry() {
        val engine=HeartRateLoop(HeartRateLoopConfig())
        engine.start(0);engine.stop(1000);engine.stopFailed("蓝牙超时")
        assertFalse(engine.stopConfirmed)
        assertTrue(LoopStopPresentation.message(engine).contains("停止未确认"))
        engine.confirmStopRetry()
        assertEquals("已手动结束闭环，设备已确认停止",LoopStopPresentation.message(engine))
    }
    @Test fun manualAndTotalDurationStopsHaveDifferentExplanations() {
        for(reason in listOf("手动结束","总运行时长到达")) {
            val engine=HeartRateLoop(HeartRateLoopConfig())
            engine.start(0);engine.stop(1000,reason);engine.stopped(1100)
            assertEquals(if(reason=="手动结束")"已手动结束闭环，设备已确认停止" else "总运行时长已到，设备已确认停止",LoopStopPresentation.message(engine))
        }
    }
}
