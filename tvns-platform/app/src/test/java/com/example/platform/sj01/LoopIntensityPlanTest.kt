package com.example.platform.sj01

import com.example.platform.logic.heartrate.LoopIntensityPlan
import org.junit.Assert.*
import org.junit.Test

class LoopIntensityPlanTest {
    @Test fun reducingBaseCapsSubsequentTrigger() {
        val plan = LoopIntensityPlan(1, 5, 2, 8)
        plan.confirmed(1, 3)
        assertEquals(3, plan.level(1)); assertEquals(3, plan.level(2))
    }
    @Test fun reducingTriggerCannotRestoreHigherBase() {
        val plan = LoopIntensityPlan(1, 8, 2, 5)
        plan.confirmed(2, 2)
        assertEquals(2, plan.level(1)); assertEquals(2, plan.level(2))
    }
    @Test fun explicitIncreaseOnlyChangesCurrentMode() {
        val plan = LoopIntensityPlan(1, 5, 2, 8)
        plan.confirmed(1, 2)
        plan.confirmed(2, 4)
        assertEquals(2, plan.level(1)); assertEquals(4, plan.level(2))
    }
    @Test fun duplicateStatusDoesNotEraseOtherModeSetting() {
        val plan = LoopIntensityPlan(1, 2, 2, 4)
        plan.confirmed(1, 2)
        assertEquals(4, plan.level(2))
    }
    @Test(expected = IllegalArgumentException::class) fun zeroMustUseSessionStop() {
        LoopIntensityPlan(1, 2, 2, 4).confirmed(1, 0)
    }
}
