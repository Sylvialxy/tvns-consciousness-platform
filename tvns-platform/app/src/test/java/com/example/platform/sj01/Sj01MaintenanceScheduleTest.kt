package com.example.platform.sj01

import org.junit.Assert.*
import org.junit.Test

class Sj01MaintenanceScheduleTest {
    @Test fun heartbeatFrameMatchesProtocolVector() {
        assertArrayEquals(byteArrayOf(0x55, 0xBB.toByte(), 0, 0x55, 0x65), Sj01Protocol.encode(0x55))
    }
    @Test fun heartbeatIsImmediateThenEveryFiveSecondsWithStatusInBetween() {
        val schedule = Sj01MaintenanceSchedule()
        assertEquals(Sj01MaintenanceSchedule.Task.HEARTBEAT, schedule.next(10000, 1))
        schedule.confirmed(Sj01MaintenanceSchedule.Task.HEARTBEAT, 10000)
        assertEquals(Sj01MaintenanceSchedule.Task.STATUS, schedule.next(10500, 1))
        schedule.confirmed(Sj01MaintenanceSchedule.Task.STATUS, 10500)
        assertNull(schedule.next(12000, 1))
        assertEquals(Sj01MaintenanceSchedule.Task.STATUS, schedule.next(12500, 1))
        schedule.confirmed(Sj01MaintenanceSchedule.Task.STATUS, 12500)
        assertEquals(Sj01MaintenanceSchedule.Task.HEARTBEAT, schedule.next(15000, 1))
    }
    @Test fun statusDoesNotPostponeHeartbeatDeadline() {
        val schedule = Sj01MaintenanceSchedule()
        schedule.next(0, 1)
        schedule.confirmed(Sj01MaintenanceSchedule.Task.HEARTBEAT, 0)
        schedule.confirmed(Sj01MaintenanceSchedule.Task.STATUS, 4900)
        assertEquals(Sj01MaintenanceSchedule.Task.HEARTBEAT, schedule.next(5000, 1))
    }
    @Test fun reconnectStartsNewHeartbeatEvenBeforeOldDeadline() {
        val schedule = Sj01MaintenanceSchedule()
        schedule.next(10000, 1)
        schedule.confirmed(Sj01MaintenanceSchedule.Task.HEARTBEAT, 10000)
        assertEquals(Sj01MaintenanceSchedule.Task.HEARTBEAT, schedule.next(11000, 2))
    }
    @Test fun unacknowledgedRequestIsNotRecordedAsSuccess() {
        val schedule = Sj01MaintenanceSchedule()
        assertEquals(Sj01MaintenanceSchedule.Task.HEARTBEAT, schedule.next(0, 1))
        assertEquals(Sj01MaintenanceSchedule.Task.HEARTBEAT, schedule.next(500, 1))
    }
}
