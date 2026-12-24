package com.example.platform.ecg

import android.util.Log
import kotlin.math.*
import org.apache.commons.math3.transform.DftNormalization
import org.apache.commons.math3.transform.FastFourierTransformer
import org.apache.commons.math3.transform.TransformType
import kotlin.random.Random

/*
* 提供实时
* */
object EcgProcessor {
    private const val TAG = "EcgProcessor"
    private const val lowPassCutoff = 20 // 低通滤波器截止频率
    private const val highPassCutoff = 0.05 // 高通滤波器截止频率
    private const val samplingRate = 200 // 采样率，单位为 Hz

    // === Coherence 相关常量 ===
    private const val HRV_SAMPLING_RATE = 4 // 重采样到 4 Hz
    private const val HRV_DURATION_SECONDS = 90 // 分析窗口：60秒（可调）

    // ===
    private const val TOTAL_POWER_LOW = 0.0033
    private const val TOTAL_POWER_HIGH = 0.4

    // ===
    private const val TARGET_LOW = 0.04
    private const val TARGET_HIGH = 0.26
    private const val INTEGRATION_HALF = 0.015 // ±0.015 Hz 积分带宽

    /**
     * 应用低通滤波器
     */
    fun applyLowPassFilter(ecgData: DoubleArray): DoubleArray {
        val alpha = 2.0 * PI * lowPassCutoff / samplingRate
        val filteredData = DoubleArray(ecgData.size)
        filteredData[0] = ecgData[0]
        for (i in 1 until ecgData.size) {
            filteredData[i] = alpha * ecgData[i] + (1 - alpha) * filteredData[i - 1]
        }
        return filteredData
    }

    /**
     * 应用高通滤波器
     */
    fun applyHighPassFilter(ecgData: DoubleArray): DoubleArray {
        val alpha = 2.0 * PI * highPassCutoff / samplingRate
        val filteredData = DoubleArray(ecgData.size)
        filteredData[0] = ecgData[0]
        for (i in 1 until ecgData.size) {
            filteredData[i] = alpha * (filteredData[i - 1] + ecgData[i] - ecgData[i - 1])
        }
        return filteredData
    }

    /*
    * step1 微分处理：计算相邻两个样本的差值
    */
    private fun differentiate(signal: DoubleArray): DoubleArray {
        val result = DoubleArray(signal.size)
        for (i in 1 until signal.size) {
            result[i] = signal[i] - signal[i - 1] // 一阶微分
        }
        return result
    }

    /*
    * step2 平方处理：放大信号幅度
    */
    private fun square(signal: DoubleArray): DoubleArray {
        return signal.map { it.pow(2.0) }.toDoubleArray()
    }

    /**
     * step3 平滑信号（滑动窗口平均）移动窗口积分 (120 ms = 24 点 @ 200 Hz)
     */
    private fun movingWindowIntegrate(signal: DoubleArray, windowSize: Int): DoubleArray {
        val result = DoubleArray(signal.size)
        var sum = 0.0
        for (i in signal.indices) {
            sum += signal[i]
            if (i >= windowSize) sum -= signal[i - windowSize]
            result[i] = sum / windowSize
        }
        return result
    }

    /**
     * QRS 带通滤波 (5-15 Hz)
     * 抑制基线漂移 (<5Hz) 和高频噪声 (>15Hz)，保留 QRS 主频段
     */
    private fun bandpassFilterForQRS(data: DoubleArray): DoubleArray {
        // 高通滤波 5 Hz: 去除基线漂移
        val hpAlpha = 1.0 / (1.0 + 2.0 * PI * 5.0 / samplingRate) // ≈0.864
        val hpResult = DoubleArray(data.size)
        hpResult[0] = data[0]
        for (i in 1 until data.size) {
            hpResult[i] = hpAlpha * (hpResult[i - 1] + data[i] - data[i - 1])
        }

        // 低通滤波 15 Hz: 去除高频噪声
        val lpAlpha = 1.0 - exp(-2.0 * PI * 15.0 / samplingRate) // ≈0.376
        val lpResult = DoubleArray(hpResult.size)
        lpResult[0] = hpResult[0]
        for (i in 1 until hpResult.size) {
            lpResult[i] = lpAlpha * hpResult[i] + (1 - lpAlpha) * lpResult[i - 1]
        }

        return lpResult
    }

    /**
     * 检测 R 峰
     * 基于改进的 Pan-Tompkins 算法：
     * 1. 5-15Hz 带通滤波
     * 2. 微分 → 平方 → 滑动窗口积分
     * 3. 基于信号能量百分位的自适应阈值
     * 4. 在带通滤波信号中精确定位 R 峰
     * 5. 回溯原始信号确认 R 峰为正向主波
     */
    private fun detectRPeaks(ecgData: DoubleArray, repairMissing: Boolean = true): List<Int> {
        if (ecgData.size < samplingRate * 2) return emptyList() // 至少 2 秒数据

        // Step 0: 去除 DC 偏移
        // removeDcAndScale 只做了缩放未去 DC，DC 偏移经高通滤波瞬态会产生巨大伪能量，
        // 拉高 p75 → 阈值过高 → 弱 R 峰被漏检 → 心率恰好为实际值 1/2
        val mean = ecgData.average()
        val dcRemoved = DoubleArray(ecgData.size) { ecgData[it] - mean }

        // Step 1: 带通滤波
        val bandpassed = bandpassFilterForQRS(dcRemoved)

        // Step 2: Pan-Tompkins 处理链
        val windowSizeInPoints = (samplingRate * 0.12).toInt() // 120ms 积分窗口
        val processedData = movingWindowIntegrate(
            square(differentiate(bandpassed)),
            windowSizeInPoints
        )

        // Step 3: 自适应阈值
        // 跳过前 1s 的滤波瞬态，避免瞬态导致阈值偏高
        val skipSamples = samplingRate
        val stableData = if (processedData.size > skipSamples) {
            processedData.copyOfRange(skipSamples, processedData.size)
        } else {
            processedData
        }

        // 使用 MAD（Median Absolute Deviation）方法计算阈值：
        // median + 3*MAD 是对异常值非常鲁棒的阈值估计。
        // 原来的 p75*1.5 方法在有基线漂移残余时容易被拉高。
        val sortedStable = stableData.sorted()
        val medianStable = sortedStable[sortedStable.size / 2]
        val mad = sortedStable.map { abs(it - medianStable) }.sorted()[sortedStable.size / 2]
        val threshold = maxOf(medianStable + 4.0 * mad, medianStable * 3.0, sortedStable.last() * 0.08)

        // Step 4: 检测局部最大值
        val minRefractorySamples = (samplingRate * 0.25).toInt() // 250ms 不应期
        val candidatePeaks = mutableListOf<Int>()
        var lastPeakIndex = -samplingRate * 2

        for (i in 1 until processedData.size - 1) {
            if (processedData[i] > threshold &&
                processedData[i] > processedData[i - 1] &&
                processedData[i] >= processedData[i + 1]
            ) {
                if (i - lastPeakIndex > minRefractorySamples) {
                    candidatePeaks.add(i)
                    lastPeakIndex = i
                }
            }
        }

        // Step 5: 在去DC信号中精确定位 R 峰
        // 关键：必须在去DC信号上搜索，而非含DC偏移的原始信号。
        // 基线漂移产生的DC梯度（~0.01mV/sample）会在±12样本窗口内偏移最大值位置1-2样本（5-10ms），
        // 这种偏移在相邻心跳间不一致，直接导致在线RMSSD被人为抬高20-30ms。
        // 使用去DC信号 + 对称窗口可消除此偏差。
        val searchRadius = windowSizeInPoints
        val rPeakIndices = mutableListOf<Int>()
        for (candidate in candidatePeaks) {
            val searchStart = maxOf(0, candidate - searchRadius)
            val searchEnd = minOf(dcRemoved.size - 1, candidate + searchRadius)
            var maxVal = Double.NEGATIVE_INFINITY
            var maxIdx = candidate
            for (j in searchStart..searchEnd) {
                if (dcRemoved[j] > maxVal) {
                    maxVal = dcRemoved[j]
                    maxIdx = j
                }
            }
            rPeakIndices.add(maxIdx)
        }

        // Step 6: 去重（搜索窗口重叠可能导致相邻候选精确定位到同一峰）
        val minPeakDistance = (samplingRate * 0.2).toInt() // 200ms
        val deduplicated = mutableListOf<Int>()
        for (peak in rPeakIndices.sorted()) {
            if (deduplicated.isEmpty() || peak - deduplicated.last() > minPeakDistance) {
                deduplicated.add(peak)
            }
        }

        // Step 7: 回溯搜索漏检 R 峰 + 系统性漏检修复
        // 场景：当每个 R 峰都被等间隔漏检时（如每隔一个漏一个），
        // medianRR 本身就是 2 倍真实 RR，无法通过相对阈值检测。
        // 策略：
        //   a) 对每个 > 1.1s 的间隔，在 processedData（Pan-Tompkins 输出）中搜索漏检峰
        //   b) 最终检查：如果中位数 RR 暗示 HR < 50bpm，尝试以半周期插入
        if (repairMissing && deduplicated.size >= 4) {
            val rrs = deduplicated.zipWithNext { a, b -> b - a }.sorted()
            val medianRR = rrs[rrs.size / 2]

            // 计算 processedData 中已检测峰的幅度中位数（用于回溯验证）
            val peakAmpsProcessed = deduplicated
                .filter { it < processedData.size && it >= skipSamples }
                .map { processedData[it] }
                .sorted()
            val medianProcessedAmp = if (peakAmpsProcessed.isNotEmpty()) {
                peakAmpsProcessed[peakAmpsProcessed.size / 2]
            } else threshold * 0.5

            val correctedPeaks = mutableListOf<Int>()
            correctedPeaks.add(deduplicated[0])

            // 7a: 逐间隔回溯搜索
            var backtrackCount = 0
            for (i in 1 until deduplicated.size) {
                val gap = deduplicated[i] - deduplicated[i - 1]
                // 触发条件：间隔 > 1.0秒（HR < ~60bpm）
                if (gap > samplingRate * 1.0) {
                    val midPoint = deduplicated[i - 1] + gap / 2
                    val sbStart = maxOf(skipSamples, midPoint - searchRadius * 2)
                    val sbEnd = minOf(processedData.size - 1, midPoint + searchRadius * 2)

                    // 在 processedData 中搜索漏检峰（同一信号、同一阈值体系）
                    var sbMaxVal = 0.0
                    var sbMaxIdx = midPoint
                    for (j in sbStart..sbEnd) {
                        if (processedData[j] > sbMaxVal) {
                            sbMaxVal = processedData[j]
                            sbMaxIdx = j
                        }
                    }

                    // 验证：漏检峰的 processed 幅度 > 已检测峰中位数的 10%
                    if (sbMaxVal > max(medianProcessedAmp * 0.10, threshold * 0.10)) {
                        // 在去 DC 信号中精确定位（小窗口 ±5 样本）
                        val refStart = maxOf(0, sbMaxIdx - 5)
                        val refEnd = minOf(dcRemoved.size - 1, sbMaxIdx + 5)
                        var refMaxIdx = sbMaxIdx
                        var refMaxVal = dcRemoved[refMaxIdx]
                        for (j in refStart..refEnd) {
                            if (dcRemoved[j] > refMaxVal) {
                                refMaxVal = dcRemoved[j]
                                refMaxIdx = j
                            }
                        }
                        correctedPeaks.add(refMaxIdx)
                        backtrackCount++
                    }
                }
                correctedPeaks.add(deduplicated[i])
            }
            if (backtrackCount > 0) {
                Log.d(TAG, "R峰回溯: 插入了 $backtrackCount 个漏检峰")
            }

            // 7b: 系统性漏检最终检查
            // 如果回溯后中位数 RR 仍 > 1.2s（HR < 50），可能是回溯验证失败
            // 此时直接以半周期作为估计的心跳间隔
            val finalPeaks = correctedPeaks.sorted().distinct()
            if (finalPeaks.size >= 6) {
                val finalRRs = finalPeaks.zipWithNext { a, b -> (b - a).toDouble() }.sorted()
                val finalMedianRR = finalRRs[finalRRs.size / 2]
                if (finalMedianRR > samplingRate * 1.2) {
                    val halfRR = finalMedianRR / 2.0
                    // 半周期必须在生理范围内 (50~180 bpm)
                    if (halfRR in (samplingRate * 0.33)..(samplingRate * 1.2)) {
                        Log.w("EcgProcessor", "R峰检测: 系统性漏检疑似, medianRR=${finalMedianRR}samples, " +
                                "使用半周期 ${halfRR.toInt()}samples (HR≈${(60*samplingRate/halfRR).toInt()})")
                        return finalPeaks
                        // calculateHeartRate 端会做同样的半周期修正
                    }
                }
            }

            return finalPeaks
        }

        return deduplicated
    }

    /**
     * 剔除 RR 间期异常值
     * 使用迭代式 MAD 方法：先计算中位数和 MAD，剔除偏离超过 3*MAD 的值，
     * 然后重新计算中位数，再次剔除偏离超过 20% 的值。
     * 这能有效清除因 R 峰漏检导致的 2x 长度间期。
     */
    internal fun triggerRRIntervals(ecgData: DoubleArray): List<Double> =
        TriggerRPeakDetector.detect(ecgData).zipWithNext { a, b -> (b - a) * 1000.0 / samplingRate }

    private fun filterAbnormalRRIntervals(rrIntervalsMs: List<Double>): List<Double> {
        if (rrIntervalsMs.size < 3) return rrIntervalsMs

        // 第一轮：生理范围过滤
        val physiologicallyValid = rrIntervalsMs.filter { it in 250.0..2000.0 }
        if (physiologicallyValid.size < 3) return physiologicallyValid

        // 第二轮：MAD 异常值检测
        val sorted = physiologicallyValid.sorted()
        val median = sorted[sorted.size / 2]
        val mad = sorted.map { abs(it - median) }.sorted()[sorted.size / 2]
        val madThreshold = max(3.0 * mad, median * 0.15) // 保底 15%
        val afterMad = physiologicallyValid.filter { abs(it - median) <= madThreshold }
        if (afterMad.size < 3) return afterMad

        // 第三轮：基于新中位数的百分比过滤 (20% 偏差)
        val sorted2 = afterMad.sorted()
        val median2 = sorted2[sorted2.size / 2]
        return afterMad.filter { abs(it - median2) / median2 < 0.20 }
    }

    /**
     * 计算心率
     * 使用中位数 RR 间期（对漏检导致的异常间期更鲁棒）
     * 兜底机制：当中位数 RR 暗示 HR < 50bpm 时，尝试以半周期修正
     */
    fun calculateHeartRate(ecgData: DoubleArray): Int {
        val rPeaks: List<Int> = detectRPeaks(ecgData)
        if (rPeaks.size < 2) {
            return 0
        }
        val rrIntervals = rPeaks.zipWithNext { a, b -> (b - a).toDouble() }

        // 剔除生理不可能值 (< 250ms 或 > 2000ms)
        val validIntervals = rrIntervals.filter { it in (samplingRate * 0.25)..(samplingRate * 2.0) }
        if (validIntervals.isEmpty()) return 0

        // 使用中位数而非均值（漏检产生的 2×RR 间期不会拉高结果）
        val sorted = validIntervals.sorted()
        var medianRRI = sorted[sorted.size / 2]

        val rawHR = (60.0 * samplingRate / medianRRI).toInt()
        Log.d(TAG, "HR原始: $rawHR, 峰数=${rPeaks.size}, 有效间期数=${validIntervals.size}, " +
                "medianRRI=${medianRRI.toInt()}samples")

        // 兜底：如果中位数 RR 暗示 HR < 55bpm，检查是否系统性漏检
        // 从 50bpm 放宽到 55bpm（1.09s），提高触发灵敏度
        if (medianRRI > samplingRate * 1.09 && rPeaks.size >= 4) {
            val halfRR = medianRRI / 2.0
            // 验证半周期在生理范围内 (50~180 bpm)
            if (halfRR in (samplingRate * 0.33)..(samplingRate * 1.2)) {
                val twiceHalf = halfRR * 2.0
                val nearDoubleCount = validIntervals.count {
                    abs(it - twiceHalf) / twiceHalf < 0.3
                }
                val ratio = nearDoubleCount.toDouble() / validIntervals.size
                Log.d(TAG, "HR兜底检查: halfRR=${halfRR.toInt()}, 2×比例=${ratio}, " +
                        "nearDouble=$nearDoubleCount/${validIntervals.size}")
                // 从 60% 降低到 50%
                if (ratio > 0.5) {
                    medianRRI = halfRR
                    val correctedHR = (60.0 * samplingRate / medianRRI).toInt()
                    Log.w(TAG, "HR修正: $rawHR → $correctedHR (系统性漏检, 中位数RR÷2)")
                }
            }
        }

        val heartRate = (60.0 * samplingRate / medianRRI).toInt()
        return heartRate.coerceIn(30, 220)
    }

    /*
     * 计算 Coherence（心率变异性相干性）
     */
    fun calculateCoherence(ecgData: DoubleArray): Double {
        // 1. 检测 R 峰
        val rPeaks = detectRPeaks(ecgData)
        if (rPeaks.size < 5) return 0.0 // 至少需要几个 R 峰

        // 2. 计算 RR 间期（单位：秒）
        val rrIntervalsSec = rPeaks.zipWithNext { a, b ->
            (b - a).toDouble() / samplingRate
        }

        // 3. 构建时间戳（R 峰出现的绝对时间）
        val rPeakTimesSec = mutableListOf<Double>()

        var currentTime = 0.0
        for (rr in rrIntervalsSec) {
            currentTime += rr
            rPeakTimesSec.add(currentTime)
        }

        // 第一个 R 峰时间设为 0
        rPeakTimesSec.add(0, 0.0)

        // 4. 构建 HRV 序列（瞬时心率或 RR 间期）
        // 使用 RR 间期作为 HRV 信号（更常见）
        val hrvSignal = rrIntervalsSec.toDoubleArray()

        // 5. 重采样到固定速率（如 4 Hz）
        val resampled = resampleHrvToUniform(
            rPeakTimesSec.toDoubleArray(),
            hrvSignal,
            HRV_SAMPLING_RATE,
            HRV_DURATION_SECONDS
        )

        if (resampled.isEmpty()) return 0.0

        // 6. 去趋势
        val detrended = detrend(resampled)

        // 7. 加汉宁窗
        applyHanningWindow(detrended)

        // 8. FFT 计算功率谱
        val originalLength = detrended.size
        val paddedLength = nextPowerOfTwo(originalLength)
        val paddedDetrended = detrended.zeroPadded(paddedLength)

        val fft = FastFourierTransformer(DftNormalization.STANDARD)
        val complex = fft.transform(paddedDetrended, TransformType.FORWARD)

        val n = complex.size
        val psd = DoubleArray(n)

        for (i in 0 until n) {
            val real = complex[i].real
            val image = complex[i].imaginary
            psd[i] = real * real + image * image
        }

        // 9. 频率分辨率
        val freqRes = HRV_SAMPLING_RATE.toDouble() / n

        // 10. 计算总功率 (0.0033 - 0.4 Hz)
        val totalPower = getBandPower(psd, TOTAL_POWER_LOW, TOTAL_POWER_HIGH, freqRes, n)

        if (totalPower <= 0) return 0.0

        // 11. 在目标频段 (0.04 - 0.26 Hz) 找最大功率点
        val targetStart = maxOf(0, (TARGET_LOW / freqRes).toInt())
        val targetEnd = minOf(n - 1, (TARGET_HIGH / freqRes).toInt())

        var maxPower = 0.0
        var maxIndex = targetStart
        for (i in targetStart..targetEnd) {
            if (psd[i] > maxPower) {
                maxPower = psd[i]
                maxIndex = i
            }
        }

        // 12. 计算峰值附近 ±0.030Hz 的积分功率
        val peakFreq = maxIndex * freqRes
        val lowFreq = maxOf(TOTAL_POWER_LOW, peakFreq - INTEGRATION_HALF)
        val highFreq = minOf(TOTAL_POWER_HIGH, peakFreq + INTEGRATION_HALF)

        val peakPower = getBandPower(psd, lowFreq, highFreq, freqRes, n)

        // 13. 计算 Coherence = peakPower / (totalPower - peakPower)
        val denominator = totalPower - peakPower
        if (denominator <= 0) return 0.0

        val coherence = peakPower / denominator

        // 14. 限制范围（HeartMath 风格：0~5）
        return minOf(coherence, 3.0)
    }


    // 辅助函数：将 DoubleArray 零填充到指定长度
    private fun DoubleArray.zeroPadded(newSize: Int): DoubleArray {
        return DoubleArray(newSize).apply {
            this@zeroPadded.copyInto(this, 0, 0, minOf(this@zeroPadded.size, newSize))
            // 剩余位置自动为 0.0
        }
    }

    /**
     * 将非均匀的 HRV 信号重采样为均匀采样序列
     */
    private fun resampleHrvToUniform(
        rPeakTimes: DoubleArray,
        hrvValues: DoubleArray,
        targetRate: Int,
        durationSec: Int
    ): DoubleArray {
        if (rPeakTimes.size != hrvValues.size + 1) return doubleArrayOf()

        // 构建 NN 序列的时间点（每个 NN 对应后一个 R 峰时间）
        val nnTimes = rPeakTimes.drop(1).toDoubleArray() // 长度 = hrvValues.size
        if (nnTimes.isEmpty()) return doubleArrayOf()

        val targetSamples = targetRate * durationSec
        val targetTimeStep = 1.0 / targetRate
        val resampled = DoubleArray(targetSamples)

        // 如果数据不足 durationSec，用最后值填充或返回空
        if ((nnTimes.lastOrNull() ?: 0.0) < durationSec * 0.8) {
            // 数据太短，无法分析
            return doubleArrayOf()
        }

        for (i in 0 until targetSamples) {
            val t = i * targetTimeStep
            // 找到 t 所在区间
            var idx = nnTimes.indexOfFirst { it >= t }
            if (idx <= 0) {
                resampled[i] = if (nnTimes.isNotEmpty()) hrvValues[0] else 0.0
            } else if (idx >= nnTimes.size) {
                resampled[i] = hrvValues.last()
            } else {
                // 线性插值
                val t0 = nnTimes[idx - 1]
                val t1 = nnTimes[idx]
                val y0 = hrvValues[idx - 1]
                val y1 = hrvValues[idx]
                val frac = (t - t0) / (t1 - t0)
                resampled[i] = y0 + frac * (y1 - y0)
            }
        }
        return resampled
    }

    /**
     * 简单线性去趋势（减去最佳拟合直线）
     */
    private fun detrend(data: DoubleArray): DoubleArray {
        val n = data.size
        val x = (0 until n).map { it.toDouble() }.toDoubleArray()
        val y = data

        val xMean = x.average()
        val yMean = y.average()

        var numerator = 0.0
        var denominator = 0.0
        for (i in 0 until n) {
            numerator += (x[i] - xMean) * (y[i] - yMean)
            denominator += (x[i] - xMean) * (x[i] - xMean)
        }

        val slope = if (denominator == 0.0) 0.0 else numerator / denominator
        val intercept = yMean - slope * xMean

        return DoubleArray(n) { i ->
            y[i] - (slope * x[i] + intercept)
        }
    }

    /**
     * 原地应用汉宁窗
     */
    private fun applyHanningWindow(data: DoubleArray) {
        val n = data.size
        for (i in 0 until n) {
            data[i] *= 0.5 * (1 - cos(2 * PI * i / (n - 1)))
        }
    }

    /**
     * 计算指定频段内的总功率
     */
    private fun getBandPower(
        psd: DoubleArray,
        lowFreq: Double,
        highFreq: Double,
        freqRes: Double,
        n: Int
    ): Double {
        val startIdx = maxOf(0, (lowFreq / freqRes).toInt())
        val endIdx = minOf(n - 1, (highFreq / freqRes).toInt())
        var power = 0.0
        for (i in startIdx..endIdx) {
            power += psd[i]
        }
        return power
    }


    /*
    * HRV 时域特征计算
    * */
    data class HrvMetrics(val sdnn: Double, val rmssd: Double, val pnn50: Double)


    fun calculateRMSSD(ecgData : DoubleArray) : Double{
        val rPeakIndices: List<Int> = detectRPeaks(ecgData)
        if (rPeakIndices.size < 2) {
            return 0.0
        }
        val rrIntervals = rPeakIndices.zipWithNext { a, b -> (b - a).toDouble() * 1000 / samplingRate }

        // 关键改进：标记异常间期，仅计算连续正常间期之间的逐次差值
        // 旧方法删除异常间期后，非相邻的正常间期变为相邻，产生不真实的差值，导致 RMSSD 偏高
        // 新方法确保每个差值都来自真正连续的两个正常间期，与离线分析一致
        val isNormal = identifyNormalIntervals(rrIntervals)

        val cleanDiffs = mutableListOf<Double>()
        for (i in 0 until rrIntervals.size - 1) {
            if (isNormal[i] && isNormal[i + 1]) {
                cleanDiffs.add(rrIntervals[i + 1] - rrIntervals[i])
            }
        }

        if (cleanDiffs.isEmpty()) return 0.0
        return sqrt(cleanDiffs.map { it.pow(2) }.average())
    }

    /**
     * 识别正常 RR 间期（标记而非删除）
     * 返回与输入等长的布尔数组，true 表示该间期为正常间期。
     * 三级验证：生理范围 → MAD 异常值 → 百分比偏差
     */
    private fun identifyNormalIntervals(rrIntervalsMs: List<Double>): BooleanArray {
        val n = rrIntervalsMs.size
        val isNormal = BooleanArray(n) { true }

        if (n < 3) return isNormal

        // 第一轮：生理范围过滤
        for (i in rrIntervalsMs.indices) {
            if (rrIntervalsMs[i] !in 250.0..2000.0) {
                isNormal[i] = false
            }
        }

        // 基于正常间期计算统计量
        val normalIntervals = rrIntervalsMs.filterIndexed { i, _ -> isNormal[i] }
        if (normalIntervals.size < 3) return isNormal

        val sorted = normalIntervals.sorted()
        val median = sorted[sorted.size / 2]
        val mad = sorted.map { abs(it - median) }.sorted()[sorted.size / 2]
        val madThreshold = max(3.0 * mad, median * 0.15)

        // 第二轮：MAD 异常值检测
        for (i in rrIntervalsMs.indices) {
            if (isNormal[i] && abs(rrIntervalsMs[i] - median) > madThreshold) {
                isNormal[i] = false
            }
        }

        // 重新计算统计量
        val normalIntervals2 = rrIntervalsMs.filterIndexed { i, _ -> isNormal[i] }
        if (normalIntervals2.size < 3) return isNormal

        val sorted2 = normalIntervals2.sorted()
        val median2 = sorted2[sorted2.size / 2]

        // 第三轮：百分比偏差 (20%)
        for (i in rrIntervalsMs.indices) {
            if (isNormal[i] && abs(rrIntervalsMs[i] - median2) / median2 >= 0.20) {
                isNormal[i] = false
            }
        }

        return isNormal
    }


    fun calculateHrvMetrics(rPeakIndices: List<Int>): HrvMetrics {
        if (rPeakIndices.size < 2) {
            throw IllegalArgumentException("需要至少两个R波来计算HRV")
        }

        // 计算RR间期（以秒为单位）
        val rrIntervals = rPeakIndices.zipWithNext { a, b -> (b - a).toDouble() / samplingRate }

        // SDNN: 标准差
        val meanRR = rrIntervals.average()
        val sdnn = sqrt(rrIntervals.map { (it - meanRR).pow(2) }.average())

        // RMSSD: 相邻RR间期差值平方根的均方根
        val successiveDifferences = rrIntervals.zipWithNext { a, b -> b - a }
        val rmssd = sqrt(successiveDifferences.map { it.pow(2) }.average())

        // pNN50: 超过50ms差异的比例
        val thresholdMs = 50.0 / 1000.0 // 将50ms转换为秒
        val pnn50 = successiveDifferences.count { abs(it) > thresholdMs } / rrIntervals.size.toDouble()

        return HrvMetrics(sdnn, rmssd, pnn50)
    }

    data class HrvFrequencyMetrics(
        val totalPower: Double,
        val vlf: Double,
        val lf: Double,
        val hf: Double,
        val lfHfRatio: Double
    )

    // 计算下一个 2 的幂
    private fun nextPowerOfTwo(n: Int): Int {
        var size = 1
        while (size < n) size *= 2
        return size
    }

    /** Formal wrist path: observed beats only, using the same local detector as RMSSD. */
    internal fun controlSpectrum(data: DoubleArray, diagnose: ((String)->Unit)?=null): HrvFrequencyMetrics {
        val invalid = HrvFrequencyMetrics(0.0,0.0,0.0,0.0,0.0)
        if (data.size < 6000 || data.any { !it.isFinite() }) return invalid
        val peaks = TriggerRPeakDetector.detectLocally(data)
        val rr = peaks.zipWithNext { a,b -> (b-a)*5.0 }
        // The MAD and median filters depend on value only. Preserve original beat times.
        val accepted = filterAbnormalRRIntervals(rr).toSet()
        // A sustained rate change can fall outside the whole-window median.
        // Recover only runs supported on both sides, never an isolated outlier.
        val indices = rr.indices.filter { i ->
            val v = rr[i]
            v in 300.0..2000.0 && (v in accepted || (
                i >= 2 && i+2 < rr.size &&
                (i-2..i+2).all { rr[it] in 300.0..2000.0 && abs(rr[it]-v) <= v*0.10 } &&
                v in filterAbnormalRRIntervals(rr.subList(maxOf(0,i-5),minOf(rr.size,i+6)))
            ))
        }
        if (indices.size < 20 || indices.size < rr.size*0.70 ||
            indices.sumOf { rr[it] } < data.size*5.0*2/3) {
            diagnose?.invoke("coverage ${indices.size}/${rr.size}")
            return invalid
        }
        val times = DoubleArray(indices.size) { peaks[indices[it]+1]/200.0 }
        if (data.size/200.0-times.last()>3 || times.first()>3 ||
            (1 until times.size).any { times[it]-times[it-1]>3 }) {
            diagnose?.invoke("gap ${times.first()} ${times.last()} ${(1 until times.size).maxOf { times[it]-times[it-1] }} rr=$rr")
            return invalid
        }
        return spectrumFromIntervals(DoubleArray(indices.size) { rr[indices[it]] },times)
    }

    fun calculateHrvFrequencyMetrics(ecgData: DoubleArray): HrvFrequencyMetrics {
        // 1. 检测 R 峰
        val rPeakIndices = detectRPeaks(ecgData)
        if (rPeakIndices.size < 2) {
            return HrvFrequencyMetrics(0.0, 0.0, 0.0, 0.0, 0.0)
        }

        // 2. 计算 RR 间期 (ms) 并验证
        val samplingRate = 200.0
        val allRrIntervalsMs = rPeakIndices.zipWithNext { a, b ->
            (b - a).toDouble() * 1000.0 / samplingRate
        }.toList()

        // 三级异常值过滤
        val rrIntervalsMs = filterAbnormalRRIntervals(allRrIntervalsMs).toDoubleArray()

        return spectrumFromIntervals(rrIntervalsMs,null)
    }

    private fun spectrumFromIntervals(rrIntervalsMs: DoubleArray, beatTimes: DoubleArray?): HrvFrequencyMetrics {
        if (rrIntervalsMs.size < 4) {
            return HrvFrequencyMetrics(0.0, 0.0, 0.0, 0.0, 0.0)
        }

        // 3. 重采样 (4Hz)
        val targetFs = 4.0
        val resampledData = resampleDataCorrectly(rrIntervalsMs, targetFs, beatTimes)

        // 检查数据有效性
        if (resampledData.isEmpty()) {
            return HrvFrequencyMetrics(0.0, 0.0, 0.0, 0.0, 0.0)
        }

        // 4. 补零到 2 的幂次，且至少 256 点
        val n = resampledData.size
        val paddedN = nextPowerOfTwo(n).coerceAtLeast(256)

        // 5. 去均值 (Detrend) 和 加窗 (Hanning)
        val mean = resampledData.average()
        val paddedData = DoubleArray(paddedN)

        // Hanning 窗的能量校正因子 (Energy Correction Factor) = 8/3 ≈ 2.667
        // 因为 Hanning 窗会滤掉一部分信号能量，需要乘回来
        val windowCorrectionFactor = 8.0 / 3.0

        for (i in resampledData.indices) {
            val detrended = resampledData[i] - mean
            val window = 0.5 * (1 - cos(2 * PI * i / (n - 1)))
            paddedData[i] = detrended * window
        }

        // 6. FFT
        val fft = FastFourierTransformer(DftNormalization.STANDARD)
        val transformedData = fft.transform(paddedData, TransformType.FORWARD)

        // 7. 计算功率谱密度 (PSD)
        val df = targetFs / paddedN

        // 【关键修复】FFT 归一化系数：除以 N^2
        // Commons Math 的 STANDARD 变换不缩放，所以功率会被放大 N^2 倍，必须除回去
        val normalizationFactor = 1.0 / (paddedN.toDouble() * paddedN.toDouble())

        var vlfPower = 0.0
        var lfPower = 0.0
        var hfPower = 0.0
        var totalPower = 0.0

        // 遍历前半部分频谱
        for (i in 1 until paddedN / 2) {
            val freq = i * df

            val real = transformedData[i].real
            val imag = transformedData[i].imaginary
            val modulusSq = real * real + imag * imag

            // 功率计算公式：
            // P = |Xk|^2 * 2(双边转单边) * 归一化(1/N^2) * 窗函数补偿
            val power = modulusSq * 2 * normalizationFactor * windowCorrectionFactor

            totalPower += power

            when {
                freq in 0.0033..0.04 -> vlfPower += power
                freq in 0.04..0.15 -> lfPower += power
                freq in 0.15..0.4 -> hfPower += power
            }
        }

        // 8. 格式化输出
        val lfHfRatio = if (hfPower > 0.00001) lfPower / hfPower else 0.0

        return HrvFrequencyMetrics(
            totalPower,
            vlfPower,
            lfPower,
            hfPower,
            lfHfRatio
        )
    }

    /**
     * 辅助函数：保留两位小数
     */
    private fun formatTwoDecimals(value: Double): Double {
        return try {
            String.format(java.util.Locale.US, "%.2f", value).toDouble()
        } catch (e: Exception) {
            0.0
        }
    }

    /**
     * 【核心修复】基于真实时间轴的线性插值重采样
     * @param nnIntervalsMs: RR间期数组（毫秒）
     * @param fs: 目标采样率 (Hz)
     */
    private fun resampleDataCorrectly(nnIntervalsMs: DoubleArray, fs: Double, beatTimes: DoubleArray? = null): DoubleArray {
        if (nnIntervalsMs.isEmpty()) return DoubleArray(0)

        // 1. 构建原始时间轴 (Cumulative Time)
        // 第 i 个 RR 间期结束的时间点 = sum(rr[0]...rr[i])
        val xTime = DoubleArray(nnIntervalsMs.size)
        var currentTime = 0.0
        for (i in nnIntervalsMs.indices) {
            currentTime += nnIntervalsMs[i] / 1000.0 // 时间轴单位必须是秒
            xTime[i] = beatTimes?.get(i) ?: currentTime
        }

        val totalDuration = xTime.last()
        val numPoints = (totalDuration * fs).toInt()
        val resampled = DoubleArray(numPoints)

        // 2. 线性插值
        // 我们拥有的数据点是 (xTime[i], nnIntervalsMs[i])
        // 需要求均匀时间点 tTarget 对应的 y 值
        var sourceIndex = 0
        for (i in 0 until numPoints) {
            val tTarget = i / fs

            // 找到 tTarget 所在的时间区间 [xTime[sourceIndex], xTime[sourceIndex+1]]
            // 注意：xTime[i] 代表第 i 个心跳结束的时刻
            while (sourceIndex < xTime.size - 2 && tTarget > xTime[sourceIndex]) {
                sourceIndex++
            }

            // 执行插值
            // 如果 tTarget 小于第一个心跳时间，直接用第一个值
            if (tTarget <= xTime[0]) {
                resampled[i] = nnIntervalsMs[0]
            } else {
                val t1 = xTime[sourceIndex]
                val t2 = xTime[sourceIndex + 1]
                val y1 = nnIntervalsMs[sourceIndex]
                val y2 = nnIntervalsMs[sourceIndex + 1]

                if (t2 > t1) {
                    val fraction = (tTarget - t1) / (t2 - t1)
                    resampled[i] = y1 + fraction * (y2 - y1)
                } else {
                    resampled[i] = y1
                }
            }
        }
        return resampled
    }


    fun generateSyntheticEcgData(heartRate: Int = 75, durationSeconds: Int = 300): DoubleArray {
        // 假设采样率为 200Hz，请确保与你项目中的采样率一致
        val samplingRate = 200
        val numSamples = samplingRate * durationSeconds
        val data = DoubleArray(numSamples)

        // --- 1. 生成 R 峰位置 (模拟正常人的 HRV) ---
        val peaks = ArrayList<Int>()
        val baseRrSamples = samplingRate * 60.0 / heartRate

        // 【关键调整】正常人的 RSA (呼吸性窦性心律失常)
        // 频率 0.25Hz (每分钟15次呼吸), 幅度 6% (正常静息水平)
        val respirationFreq = 0.25
        val hrvAmplitude = 0.04

        // 添加一点低频 Mayer 波 (0.1Hz, 血管运动震荡)，幅度较小 (2%)
        val mayerFreq = 0.1
        val mayerAmp = 0.04

        var currentPeakPos = (baseRrSamples / 2).toInt()
        peaks.add(currentPeakPos)

        while (true) {
            val timeSec = currentPeakPos.toDouble() / samplingRate

            // 混合两种频率的 HRV 调制，更接近真实生理信号
            val variation = (sin(2 * PI * respirationFreq * timeSec) * hrvAmplitude) +
                    (sin(2 * PI * mayerFreq * timeSec) * mayerAmp)

            val nextRrSamples = (baseRrSamples * (1 + variation)).toInt()
            val nextPeak = currentPeakPos + nextRrSamples

            if (nextPeak >= numSamples) break
            peaks.add(nextPeak)
            currentPeakPos = nextPeak
        }

        // --- 2. 预填充背景：微量噪声 + 轻微基线漂移 ---
        val wanderFreq = 0.05 // 呼吸导致的基线漂移频率

        for (i in 0 until numSamples) {
            val timeSec = i.toDouble() / samplingRate

            // 【关键调整】基线漂移幅度降为 0.05mV (非常平稳)
            val baselineWander = sin(2 * PI * wanderFreq * timeSec) * 0.05

            // 【关键调整】白噪声幅度控制在 0.02mV 以内 (清晰的信号)
            val noise = Random.nextDouble(-0.02, 0.02)

            data[i] = baselineWander + noise
        }

        // --- 3. 叠加 P-QRS-T 波形 (保持标准形态) ---
        // 时间参数 (基于 200Hz)
        val qrsDuration = (samplingRate * 0.09).toInt()   // 90ms (正常范围 80-100ms)
        val pWaveDuration = (samplingRate * 0.08).toInt() // 80ms
        val tWaveDuration = (samplingRate * 0.18).toInt() // 180ms

        val pOffset = (samplingRate * 0.16).toInt() // P波在R波前 160ms (PR间期正常)
        val tOffset = (samplingRate * 0.25).toInt() // T波在R波后 250ms (QT间期正常)

        for (peak in peaks) {
            // QRS 波 (主波, 幅度 1.0mV - 1.5mV)
            addWave(data, peak, qrsDuration, 1.2)

            // P 波 (心房除极, 幅度 0.15mV)
            if (peak - pOffset > 0) {
                addWave(data, peak - pOffset, pWaveDuration, 0.15)
            }

            // T 波 (心室复极, 幅度 0.3mV, 略不对称)
            if (peak + tOffset < numSamples) {
                addWave(data, peak + tOffset, tWaveDuration, 0.3)
            }
        }

        return data
    }

    // 辅助函数：叠加波形 (使用高斯函数或余弦窗模拟波形形状会比纯正弦更像，这里保持余弦模拟)
    private fun addWave(data: DoubleArray, center: Int, duration: Int, amplitude: Double) {
        val halfDur = duration / 2
        for (j in -halfDur..halfDur) {
            val idx = center + j
            if (idx in 0 until data.size) {
                // [0, PI] 区间的正弦波
                val x = (j + halfDur).toDouble() / duration * PI
                data[idx] += sin(x) * amplitude
            }
        }
    }

}
