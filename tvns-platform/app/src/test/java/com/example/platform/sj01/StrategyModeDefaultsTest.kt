package com.example.platform.sj01
import org.junit.Assert.*
import org.junit.Test
class StrategyModeDefaultsTest {
 private fun mode()=Sj01Mode(2,1,0,35,mapOf("freq" to 100.0,"pw" to 200.0,"bfreq" to 4.0,"bn" to 7.0,"on" to 60000000.0,"off" to 10000000.0))
 @Test fun convertsProtocolMicrosecondsAndRetainsBurstCountWithZeroIntensity() {
  val p=StrategyModeDefaults.fromMode(mode());assertEquals(60,p.blockOnTime);assertEquals(10,p.blockOffTime);assertEquals(7,p.burstCount);assertEquals(35,p.durationMinutes);assertEquals(0,p.currentIntensity)
 }
 @Test(expected=IllegalArgumentException::class) fun fractionalFrequencyIsNotSilentlyTruncated() {
  val m=mode();StrategyModeDefaults.fromMode(m.copy(parameters=m.parameters+("freq" to 25.5)))
 }
 @Test(expected=IllegalArgumentException::class) fun subsecondDutyCycleIsNotSilentlyRounded() {
  val m=mode();StrategyModeDefaults.fromMode(m.copy(parameters=m.parameters+("off" to 500000.0)))
 }
}
