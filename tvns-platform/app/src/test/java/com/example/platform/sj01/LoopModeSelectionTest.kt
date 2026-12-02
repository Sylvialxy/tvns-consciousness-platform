package com.example.platform.sj01

import com.example.platform.logic.heartrate.LoopModeSelection
import org.junit.Assert.*
import org.junit.Test

class LoopModeSelectionTest {
    private fun mode(id:Int,freq:Double=20.0,flags:Int=0)=Sj01Mode(id,0,flags,30,mapOf("id" to id.toDouble(),"dur" to 30.0,"freq" to freq,"pw" to 200.0))
    @Test fun currentModeIsAAndAnotherExistingModeIsB() {
        val (a,b)=LoopModeSelection.defaults(listOf(mode(1),mode(2)),2,2)
        assertEquals(2,a.id);assertEquals(1,b.id)
    }
    @Test fun absentModeTwoIsNeverInvented() {
        val (a,b)=LoopModeSelection.defaults(listOf(mode(3),mode(5)),3,null)
        assertEquals(3,a.id);assertEquals(5,b.id)
    }
    @Test fun singleModeCanSupplyBothRoles() {
        val (a,b)=LoopModeSelection.defaults(listOf(mode(1)),1,null)
        assertEquals(1,a.id);assertEquals(1,b.id)
    }
    @Test fun duplicateWaveformsIgnoreModeIdButRespectParametersAndSham() {
        assertTrue(LoopModeSelection.sameWaveform(mode(1),mode(2)))
        assertFalse(LoopModeSelection.sameWaveform(mode(1),mode(2,40.0)))
        assertFalse(LoopModeSelection.sameWaveform(mode(1),mode(2,flags=1)))
    }
}
