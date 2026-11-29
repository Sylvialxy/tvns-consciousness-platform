package com.example.platform.sj01

import com.example.platform.logic.heartrate.LoopParameterUpdate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LoopParameterUpdateTest {
    private class Fake:LoopParameterUpdate.Endpoint {
        val events=mutableListOf<String>()
        var mode=1;var intensity=0;var therapy=TherapyState.IDLE
        var remaining=2130
        var afterSave:()->Unit={}
        override suspend fun state()=Sj01Status(therapy,mode,intensity,remaining,2130,80,false)
        override suspend fun save() { events+="save";afterSave() }
        override suspend fun select(id:Int) {events+="select";mode=id}
        override suspend fun level(value:Int) {events+="level$value";intensity=value}
        override suspend fun start(id:Int) {events+="start";therapy=TherapyState.RUNNING}
    }
    @Test fun hotUpdatesNeverRestartSelectOrResetCountdownEvenAtZero()=runBlocking {
        val fake=Fake()
        LoopParameterUpdate.execute(fake,1,true,20,{}, {}, {0})
        assertEquals(listOf("save","select","level0","start","level0"),fake.events)
        fake.events.clear();fake.remaining=2015
        LoopParameterUpdate.execute(fake,1,false,20,{}, {}, {4})
        LoopParameterUpdate.execute(fake,1,false,20,{}, {}, {0})
        assertEquals(listOf("save","level4","save","level0"),fake.events)
        assertEquals(2015,fake.remaining)
        assertEquals(TherapyState.RUNNING,fake.therapy)
    }
    @Test fun stoppingDuringSavePreventsLateStartOrRaisingIntensity()=runBlocking {
        for(first in listOf(true,false)) {
            val fake=Fake().apply { if(!first)therapy=TherapyState.RUNNING }
            var cancelled=false
            fake.afterSave={cancelled=true}
            try {
                LoopParameterUpdate.execute(fake,1,first,20,{check(!cancelled)}, {}, {6})
                fail("late write must be cancelled")
            } catch(expected:IllegalStateException) { }
            assertEquals(listOf("save"),fake.events)
            assertEquals(0,fake.intensity)
        }
    }
    @Test fun unexpectedStoppedTherapyCannotBeAutomaticallyRestarted()=runBlocking {
        val fake=Fake()
        try { LoopParameterUpdate.execute(fake,1,false,20,{}, {}, {3});fail() }
        catch(expected:IllegalStateException) { }
        assertTrue(fake.events.isEmpty())
    }
}
