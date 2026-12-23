package com.example.platform.ecg

import com.example.platform.logic.heartrate.FeedbackMetric.HEART_RATE
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class FilteredPreviewTest {
    @Test fun stableRecentBeatsCanDisplayBeforeControlWindowIsReady() {
        val preview = FilteredPreview()
        repeat(4) { sec ->
            val data = DoubleArray(200) { i ->
                val x = (sec*200+i)%125-35.0
                exp(-x*x/8)
            }
            preview.accept(DoubleArray(250) { sin(it*0.1) },data,(sec+1)*1000L,true,"工频")
        }
        assertEquals(96.0,preview.value(HEART_RATE,4000L)!!,1.0)
    }
    @Test fun previewCanRecoverWhileControlIsStillOnHold() {
        val preview = FilteredPreview()
        val source = WristEcgIntegrity()
        val resampler = StreamingEcgResampler(250,200)
        repeat(17) { sec ->
            val beats = DoubleArray(250) { i ->
                val offset = (sec*250+i)%200-60.0
                exp(-offset*offset/12)
            }
            val noise = DoubleArray(250) { 2*sin(2*PI*50*it/250) }
            val raw = if (sec==12) noise else beats
            val issue = source.accept(raw)
            val at = (sec+1)*1000L
            preview.accept(raw,resampler.process(raw),at,source.mainsOnly,issue)
            if (sec==12) assertNull(preview.value(HEART_RATE,at))
        }
        assertTrue(source.mainsRecoveryOnly)
        assertEquals(75.0,preview.value(HEART_RATE,17000L)!!,2.0)
    }
    @Test fun onlyRecoverableMainsProducesPreview() {
        for (beats in listOf(false,true)) {
            val preview = FilteredPreview()
            val source = WristEcgIntegrity()
            val notch = BiquadNotchFilter(250)
            val resampler = StreamingEcgResampler(250,200)
            val control = TriggerEcgAnalyzer()
            repeat(15) { sec ->
                val raw = DoubleArray(250) { i ->
                    val t = sec*250+i
                    val offset = t%200-60.0
                    2*sin(2*PI*50*t/250) + if(beats) exp(-offset*offset/12) else 0.0
                }
                val issue = source.accept(raw)
                val filtered = notch.process(raw)
                val data = resampler.process(filtered)
                val at = (sec+1)*1000L
                preview.accept(filtered,data,at,source.mainsOnly,issue)
                assertNull(control.accept(data,at,issue)?.heartRate)
                if(!beats) assertNull(preview.value(HEART_RATE,at))
            }
            if(beats) assertEquals(75.0,preview.value(HEART_RATE,15000L)!!,2.0)
            assertNull(preview.value(HEART_RATE,16000L))
            preview.reset()
            assertNull(preview.value(HEART_RATE,15000L))
        }
    }
}
