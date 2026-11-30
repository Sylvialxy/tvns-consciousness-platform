package com.example.platform.sj01
import com.example.platform.logic.strategy.LegacyFeedbackRule
import org.junit.Assert.*
import org.junit.Test
class LegacyFeedbackRuleTest {
 @Test fun thresholdRetainsStrictOriginalBoundary() { val r=LegacyFeedbackRule();assertFalse(r.threshold(120.0,100.0));assertTrue(r.threshold(120.1,100.0));assertFalse(r.threshold(119.0,100.0)) }
 @Test fun trendWaitsForSixtySamples() { val r=LegacyFeedbackRule();repeat(59){assertFalse(r.trend(100.0+it,false))};assertTrue(r.trend(160.0,false)) }
 @Test fun fallingTrendReturnsToEnhancement() { val r=LegacyFeedbackRule();repeat(59){r.trend(200.0-it,true)};assertFalse(r.trend(140.0,true)) }
 @Test fun deadbandPreservesCurrentMode() { val r=LegacyFeedbackRule();repeat(70){assertTrue(r.trend(80.0,true))};val b=LegacyFeedbackRule();repeat(70){assertFalse(b.trend(80.0,false))} }
 @Test fun progressTracksTheSameValuesUsedForDecision() {
  val r=LegacyFeedbackRule()
  assertEquals(0,r.progress.samples);assertNull(r.progress.differenceMs)
  repeat(59){r.trend(100.0+it,false)}
  assertEquals(59,r.progress.samples);assertFalse(r.progress.ready);assertNull(r.progress.differenceMs)
  r.trend(159.0,false)
  assertTrue(r.progress.ready);assertEquals(25.0,r.progress.differenceMs!!,0.0001)
  r.trend(160.0,true)
  assertEquals(60,r.progress.samples);assertEquals(25.0,r.progress.differenceMs!!,0.0001)
  assertEquals(0,LegacyFeedbackRule().progress.samples)
 }
}
