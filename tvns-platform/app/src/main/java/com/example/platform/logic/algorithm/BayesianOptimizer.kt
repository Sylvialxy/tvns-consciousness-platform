package com.example.platform.logic.algorithm

import android.util.Log
import kotlin.math.*

/**
 * 贝叶斯优化器 (Bayesian Optimizer)
 * 用于 tVNS 自适应参数选择，目标是最大化 RMSSD。
 * @param minParam 参数搜索下限 (例如: 频率 10Hz 或 脉宽 100us)
 * @param maxParam 参数搜索上限 (例如: 频率 30Hz 或 脉宽 500us)
 * @param explorationRate 探索系数 (kappa). 值越大越倾向于尝试未知区域，值越小越倾向于利用已知最优解。
 */
class BayesianOptimizer(
    private val minParam: Double,
    private val maxParam: Double,
    private val explorationRate: Double = 0.5
) {

    private val tag = "BayesianOptimizer"

    // 存储历史观测数据: Pair<参数值, RMSSD分数>
    private val observations = mutableListOf<Observation>()

    data class Observation(val param: Double, val score: Double)

    /**
     * 输入新的观测结果 (由中间层计算出的 RMSSD)
     */
    fun addObservation(param: Double, rmssd: Double) {
        observations.add(Observation(param, rmssd))
        logIteration(param, rmssd)
    }

    /**
     * 获取下一个建议的参数
     * 使用 UCB (Upper Confidence Bound) 算法平衡探索(Exploration)与利用(Exploitation)
     */
    fun suggestNextParameter(): Double {
        // 1. 冷启动阶段：如果数据过少，先在范围内进行均匀采样
        if (observations.size < 3) {
            val step = (maxParam - minParam) / 4
            return minParam + step * (observations.size + 1)
        }

        // 2. 贝叶斯优化阶段：在搜索空间内寻找 UCB 最大值点
        var bestCandidate = minParam
        var maxAcquisition = Double.NEGATIVE_INFINITY

        // 将搜索空间离散化为 100 个点进行评估 (足以满足 tVNS 参数精度)
        val steps = 100
        for (i in 0..steps) {
            val candidate = minParam + (maxParam - minParam) * (i.toDouble() / steps)
            val acqValue = calculateUCB(candidate)

            if (acqValue > maxAcquisition) {
                maxAcquisition = acqValue
                bestCandidate = candidate
            }
        }
        return bestCandidate
    }

    /**
     * 计算上置信界 (UCB) = 均值(Mean) + k * 标准差(Uncertainty)
     * 这里使用基于距离权重的简化高斯过程回归 (Kernel Density Estimation 思想)
     */
    private fun calculateUCB(x: Double): Double {
        if (observations.isEmpty()) return 0.0

        // 简化的 RBF 核回归预测
        var weightedSum = 0.0
        var weightTotal = 0.0
        val lengthScale = (maxParam - minParam) * 0.2 // 核宽度

        for (obs in observations) {
            val dist = abs(obs.param - x)
            val weight = exp(-(dist * dist) / (2 * lengthScale * lengthScale))
            weightedSum += obs.score * weight
            weightTotal += weight
        }

        val predictedMean = if (weightTotal > 1e-6) weightedSum / weightTotal else 0.0

        // 不确定性 (Uncertainty): 距离现有观测点越远，不确定性越大
        // 我们用该点到最近观测点的距离来近似方差
        val minDist = observations.minOf { abs(it.param - x) }
        val uncertainty = minDist / (maxParam - minParam)

        return predictedMean + explorationRate * uncertainty
    }

    /**
     * 检查是否收敛
     * 判据：最近 5 次迭代的参数变化极其微小，或者 RMSSD 趋于稳定
     */
    fun isConverged(): Boolean {
        if (observations.size < 6) return false

        // 获取最近 5 次的观测
        val recent = observations.takeLast(5)

        // 计算 RMSSD 的方差
        val meanScore = recent.map { it.score }.average()
        val variance = recent.map { (it.score - meanScore).pow(2) }.sum() / recent.size

        // 如果方差小于阈值，认为已找到最优区域
        val threshold = 0.05 // 根据 RMSSD 的量级调整此阈值
        val converged = variance < threshold

        if (converged) {
            Log.i(tag, ">>> 算法已收敛! 稳定参数区间: ${recent.last().param}")
        }
        return converged
    }

    /**
     * 记录日志报告
     */
    private fun logIteration(param: Double, score: Double) {
        val iteration = observations.size
        val bestSoFar = observations.maxByOrNull { it.score }

        val report = StringBuilder()
        report.append("\n=== Bayesian Optimizer Iteration #$iteration ===\n")
        report.append("当前尝试参数: ${String.format("%.2f", param)}\n")
        report.append("当前反馈(RMSSD): ${String.format("%.2f", score)}\n")
        report.append("历史最佳参数: ${String.format("%.2f", bestSoFar?.param ?: 0.0)} (RMSSD: ${String.format("%.2f", bestSoFar?.score ?: 0.0)})\n")
        report.append("收敛状态: ${if (isConverged()) "已收敛" else "搜索中"}\n")
        report.append("============================================")

        Log.d(tag, report.toString())
        // TODO: 如果需要保存到文件，可在此处调用 FileUtils.appendToFile(report.toString())
    }
}