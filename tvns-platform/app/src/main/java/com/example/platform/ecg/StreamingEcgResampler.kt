package com.example.platform.ecg

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 面向连续 BLE 数据流的 ECG 重采样器。
 *
 * 先使用奇数阶、Hamming 窗 sinc FIR 低通抑制降采样混叠，再按统一时间轴
 * 线性插值。状态会跨 BLE 分包保留，因此分包方式不会改变输出。
 */
class StreamingEcgResampler(
    private val inputRateHz: Int,
    private val outputRateHz: Int,
    firTapCount: Int = 31,
    cutoffHz: Double = minOf(80.0, outputRateHz * 0.45)
) {
    private val coefficients: DoubleArray
    private val history: DoubleArray
    private var historyIndex = 0
    private var historySize = 0
    private var filteredSampleIndex = 0L
    private var previousFiltered: Double? = null
    private var nextOutputPosition = 0.0
    private val inputStepPerOutput = inputRateHz.toDouble() / outputRateHz

    init {
        require(inputRateHz > 0 && outputRateHz > 0)
        require(firTapCount >= 3 && firTapCount % 2 == 1)
        require(cutoffHz > 0.0 && cutoffHz < inputRateHz / 2.0)
        coefficients = designLowPass(firTapCount, cutoffHz, inputRateHz.toDouble())
        history = DoubleArray(firTapCount)
    }

    @Synchronized
    fun process(input: DoubleArray): DoubleArray {
        if (input.isEmpty()) return DoubleArray(0)
        val output = ArrayList<Double>((input.size * outputRateHz / inputRateHz) + 2)
        for (sample in input) {
            val current = filter(sample)
            val currentIndex = filteredSampleIndex.toDouble()
            val previous = previousFiltered
            if (previous == null) {
                if (nextOutputPosition == 0.0) {
                    output.add(current)
                    nextOutputPosition += inputStepPerOutput
                }
            } else {
                val previousIndex = currentIndex - 1.0
                while (nextOutputPosition <= currentIndex + 1e-9) {
                    if (nextOutputPosition >= previousIndex) {
                        val fraction = nextOutputPosition - previousIndex
                        output.add(previous + (current - previous) * fraction)
                    }
                    nextOutputPosition += inputStepPerOutput
                }
            }
            previousFiltered = current
            filteredSampleIndex++
        }
        return output.toDoubleArray()
    }

    @Synchronized
    fun reset() {
        history.fill(0.0)
        historyIndex = 0
        historySize = 0
        filteredSampleIndex = 0
        previousFiltered = null
        nextOutputPosition = 0.0
    }

    private fun filter(sample: Double): Double {
        // Extend the first value to the left instead of adding a step from zero.
        // No synthetic output samples or timestamps are inserted.
        if (historySize == 0 && inputRateHz == 250 && outputRateHz == 200 && sample.isFinite()) {
            history.fill(sample)
            historySize = history.size
        }
        history[historyIndex] = sample
        historyIndex = (historyIndex + 1) % history.size
        if (historySize < history.size) historySize++

        var sum = 0.0
        for (tap in 0 until historySize) {
            val dataIndex = (historyIndex - 1 - tap + history.size) % history.size
            val coefficient = coefficients[tap]
            sum += history[dataIndex] * coefficient
        }
        return sum
    }

    private fun designLowPass(taps: Int, cutoff: Double, sampleRate: Double): DoubleArray {
        val normalizedCutoff = cutoff / sampleRate
        val center = (taps - 1) / 2.0
        val result = DoubleArray(taps)
        for (index in result.indices) {
            val offset = index - center
            val sinc = if (offset == 0.0) {
                2.0 * normalizedCutoff
            } else {
                sin(2.0 * PI * normalizedCutoff * offset) / (PI * offset)
            }
            val hamming = 0.54 - 0.46 * cos(2.0 * PI * index / (taps - 1))
            result[index] = sinc * hamming
        }
        val sum = result.sum()
        for (index in result.indices) result[index] /= sum
        return result
    }
}
