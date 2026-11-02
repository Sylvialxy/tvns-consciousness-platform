package com.example.platform.logic.strategy

import com.example.platform.ecg.EcgDataRepository
import com.example.platform.tvns.TvnsController
import com.example.platform.tvns.StimParam
import com.example.platform.logic.AppMode
import com.example.platform.logic.algorithm.BayesianOptimizer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import com.example.platform.sj01.StimulationRole
import com.example.platform.sj01.TherapyState

/** Feedback state advances only after a confirmed SJ01 transaction. */
class InterventionManager(
    private val tvnsController: TvnsController,
    private val ecgRepository: EcgDataRepository,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
) {
    private var currentConfig: InterventionConfig? = null
    private var feedbackJob: Job? = null
    private var monitorJob: Job? = null
    private var activeRole: StimulationRole? = null
    fun applyConfig(config: InterventionConfig) { currentConfig = config }
    fun startIntervention() {
        val config = currentConfig ?: return
        if (feedbackJob?.isActive == true || monitorJob?.isActive == true) return
        activeRole = tvnsController.devices.state.value.selectedRole
        feedbackJob = scope.launch {
            try {
                when (config) {
                    is InterventionConfig.Fixed -> {
                        confirmedStart(config.param, InterventionStrategy.FIXED)
                    }
                    is InterventionConfig.Loop -> {
                        require(config.params.isNotEmpty() && config.interval > 0)
                        config.params.forEach { param ->
                            confirmedStart(param, InterventionStrategy.LOOP)
                            delay(config.interval * 60000L)
                        }
                        check(tvnsController.stop().await())
                        monitorJob?.cancel()
                        ecgRepository.switchMode(AppMode.IDLE)
                    }
                    is InterventionConfig.Threshold -> threshold(config)
                    is InterventionConfig.Trend -> trend(config)
                    is InterventionConfig.Bayes -> bayes(config)
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                monitorJob?.cancel()
                if (tvnsController.devices.state.value.selectedRole == activeRole) tvnsController.stop().await()
                ecgRepository.switchMode(AppMode.IDLE)
            }
        }
        feedbackJob?.invokeOnCompletion { error ->
            if (error is CancellationException && tvnsController.devices.state.value.selectedRole == activeRole) tvnsController.stop()
        }
    }
    fun stopIntervention() {
        feedbackJob?.cancel(); feedbackJob = null
        monitorJob?.cancel(); monitorJob = null
        tvnsController.stop()
        ecgRepository.switchMode(AppMode.IDLE)
    }
    private suspend fun confirmedStart(param: StimParam, strategy: InterventionStrategy) {
        check(tvnsController.devices.state.value.selectedRole == activeRole) { "调控目标已改变" }
        check(tvnsController.start(param).await()) { "刺激设备未确认启动" }
        ecgRepository.switchMode(AppMode.tVNS, strategy)
        if (monitorJob?.isActive != true) monitorJob = scope.launch {
            tvnsController.devices.state.collect { state ->
                if (!state.busy && state.selectedRole != activeRole) {
                    // An explicit manual switch owns the new target. Retire the old feedback loop.
                    feedbackJob?.cancel(); monitorJob?.cancel()
                    ecgRepository.switchMode(AppMode.IDLE)
                } else if (!state.busy && (!state.selected.ready || state.selected.status?.state == TherapyState.IDLE)) {
                    stopIntervention()
                }
            }
        }
    }
    private suspend fun change(param: StimParam) {
        check(tvnsController.devices.state.value.selectedRole == activeRole) { "调控目标已改变" }
        check(tvnsController.updateParameters(param).await())
    }
    private suspend fun threshold(config: InterventionConfig.Threshold) {
        val baseline = ecgRepository.finishBaselineAndGetResult() ?: 0.0
        confirmedStart(config.enhancedParam, InterventionStrategy.THRESHOLD)
        if (baseline <= 0) return
        var maintenance = false
        ecgRepository.metricsFlow.collect { state ->
            val value = state.strategyFeedbackValue
            if (value > 0) {
                val next = value > baseline * 1.2
                if (next != maintenance) {
                    change(if (next) config.maintenanceParam else config.enhancedParam)
                    maintenance = next
                }
            }
        }
    }
    private suspend fun trend(config: InterventionConfig.Trend) {
        confirmedStart(config.enhancedParam, InterventionStrategy.TREND)
        val history = ArrayDeque<Double>()
        var maintenance = false
        ecgRepository.metricsFlow.collect { state ->
            val value = state.strategyFeedbackValue
            if (value > 0) {
                history.addLast(value)
                while (history.size > 60) history.removeFirst()
                if (history.size == 60) {
                    val difference = history.takeLast(10).average() - history.average()
                    val next = when { difference > 0.5 -> true; difference < -0.5 -> false; else -> maintenance }
                    if (next != maintenance) {
                        change(if (next) config.maintenanceParam else config.enhancedParam)
                        maintenance = next
                    }
                }
            }
        }
    }
    private suspend fun bayes(config: InterventionConfig.Bayes) {
        val optimizer = BayesianOptimizer(minParam = 10.0, maxParam = 30.0, explorationRate = 0.5)
        var frequency = config.initialParam.freq.coerceIn(10, 30)
        confirmedStart(config.initialParam.copy(freq = frequency), InterventionStrategy.PREDICTION)
        var window = android.os.SystemClock.elapsedRealtime()
        val samples = mutableListOf<Double>()
        ecgRepository.metricsFlow.collect { state ->
            val value = state.strategyFeedbackValue
            if (value > 0) samples += value
            if (samples.isNotEmpty() && android.os.SystemClock.elapsedRealtime() - window >= 120000) {
                optimizer.addObservation(frequency.toDouble(), samples.average())
                if (!optimizer.isConverged()) {
                    val next = optimizer.suggestNextParameter().toInt().coerceIn(10, 30)
                    // SJ01 parameter changes stop, save, read back, then start a new session.
                    change(config.initialParam.copy(freq = next))
                    frequency = next
                }
                samples.clear(); window = android.os.SystemClock.elapsedRealtime()
            }
        }
    }
}
