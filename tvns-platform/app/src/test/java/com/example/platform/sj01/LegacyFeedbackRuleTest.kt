package com.example.platform.sj01
import com.example.platform.logic.strategy.LegacyFeedbackRule
import org.junit.Assert.*
import org.junit.Test
class LegacyFeedbackRuleTest {
 @Test fun thresholdRetainsStrictOriginalBoundary() { val r=LegacyFeedbackRule();assertFalse(r.threshold(120.0,100.0));assertTrue(r.threshold(120.1,100.0));assertFalse(r.threshold(119.0,100.0)) }
 @Test fun trendWaitsForSixtySamples() { val r=LegacyFeedbackRule();repeat(59){assertFalse(r.trend(100.0+it,false))};assertTrue(r.trend(160.0,false)) }
 @Test fun fallingTrendReturnsToEnhancement() { val r=LegacyFeedbackRule();repeat(59){r.trend(200.0-it,true)};assertFalse(r.trend(140.0,true)) }
 @Test fun deadbandPreservesCurrentMode() { val r=LegacyFeedbackRule();repeat(70){assertTrue(r.trend(80.0,true))};val b=LegacyFeedbackRule();repeat(70){assertFalse(b.trend(80.0,false))} }
}
