package com.example.platform.sj01

import com.example.platform.logic.heartrate.LoopIntensityPlan
import org.junit.Assert.*
import org.junit.Test

class LoopIntensityPlanTest {
    @Test fun reductionFeedbackUsesTheFinalTargetsForBothModes() {
        val plan=LoopIntensityPlan(1,6,2,8)
        val change=plan.confirmed(2,3)!!
        assertTrue(change.reduction)
        assertEquals(3,change.baseLevel)
        assertEquals(3,change.triggerLevel)
        assertTrue(change.message.contains("A 3 档 / B 3 档"))
        assertNull(plan.confirmed(2,3)) // Repeated status must not repeat a notification.
    }
    @Test fun raisingOneModeDoesNotRestoreAnEarlierHigherTarget() {
        val plan=LoopIntensityPlan(1,6,2,8)
        plan.confirmed(2,3)
        val change=plan.confirmed(2,5)!!
        assertFalse(change.reduction)
        assertEquals(3,change.baseLevel)
        assertEquals(5,change.triggerLevel)
        assertEquals(3,plan.level(1)) // B -> A continues to use the reduced A target.
    }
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
    @Test fun zeroIsAValidTargetAndCanBeRaisedAgain() {
        val plan=LoopIntensityPlan(1,0,2,0)
        plan.confirmed(1,3)
        assertEquals(3,plan.level(1));assertEquals(0,plan.level(2))
        plan.confirmed(1,0)
        assertEquals(0,plan.level(1));assertEquals(0,plan.level(2))
        plan.confirmed(2,2)
        assertEquals(0,plan.level(1));assertEquals(2,plan.level(2))
    }
}
