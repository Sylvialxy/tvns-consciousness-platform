package com.example.platform.viewmodel

import androidx.lifecycle.ViewModel
import com.example.platform.ecg.EcgDataRepository
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

/** Signal projections only. No HRV stream can invoke a stimulation controller. */
class MainViewModel : ViewModel() {
    val repository = EcgDataRepository.instance
    val liveWaveform = repository.waveformFlow
    val hrvbData = repository.metricsFlow.map { Pair(it.heartRate.toInt(), it.coherence) }.distinctUntilChanged()
    val baselineData = repository.metricsFlow.map { it.rmssd }.distinctUntilChanged()
    fun pushRawBluetoothData(bytes: ByteArray) { repository.onRawBytesReceived(bytes) }
    fun pushWristbandWaveform(samplesMv: DoubleArray) { repository.onWristbandSamplesReceived(samplesMv) }
    fun clearData() { repository.clearData() }
}
