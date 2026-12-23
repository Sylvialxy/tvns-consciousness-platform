package com.example.platform.logic.strategy

import com.example.platform.ecg.EcgDataRepository
import com.example.platform.logic.AppMode
import com.example.platform.tvns.*
import com.example.platform.sj01.TherapyState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

/** Original fixed / threshold / dual moving-average decisions with confirmed device execution. */
class InterventionManager(private val tvnsController: TvnsController,
    private val ecgRepository: EcgDataRepository,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())) {
    private var currentConfig: InterventionConfig? = null
    private var job: Job? = null
    private var lease: TvnsController.LoopLease? = null
    private var intensity=0
    val running=MutableStateFlow(false)
    val activeParameter=MutableStateFlow<Int?>(null)
    val switching=MutableStateFlow(false)
    val adjusting=MutableStateFlow(false)
    val trendProgress=MutableStateFlow(RmssdTrendProgress())
    val baselineRmssd=MutableStateFlow<Double?>(null)
    val selectedConfig:InterventionConfig? get()=currentConfig
    val presentation=MutableStateFlow("请先保存策略，再点击开始")
    val records=MutableStateFlow<List<String>>(emptyList())
    private var file: File?=null
    val lastRecordFile:File? get()=file
    private fun event(text:String) {
        val line=java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.US).format(java.util.Date())+"  "+text
        file?.appendText(line+"\n")
        records.value=(records.value+line).takeLast(40)
        presentation.value=text
    }
    fun applyConfig(config:InterventionConfig) {
        check(!running.value) { "请先停止当前干预" }
        require(config is InterventionConfig.Fixed || config is InterventionConfig.Threshold || config is InterventionConfig.Trend)
        baselineRmssd.value=null;trendProgress.value=RmssdTrendProgress();activeParameter.value=null
        currentConfig=config
        presentation.value="策略已保存 · 点击开始后运行"
    }
    fun startIntervention(intensity:Int?=null, recordFile:File?=null) {
        if(running.value)return
        val config=currentConfig ?: run { presentation.value="请先在策略配置页保存策略";return }
        this.intensity=intensity ?: 0
        if(this.intensity !in 0..tvnsController.maximumLevel) { presentation.value="档位超出设备范围";return }
        val params=when(config) {
            is InterventionConfig.Fixed -> listOf(config.param)
            is InterventionConfig.Threshold -> listOf(config.enhancedParam,config.maintenanceParam)
            is InterventionConfig.Trend -> listOf(config.enhancedParam,config.maintenanceParam)
            else -> return
        }
        file=recordFile;records.value=emptyList();baselineRmssd.value=null;trendProgress.value=RmssdTrendProgress();activeParameter.value=null;running.value=true
        job=scope.launch {
            var acquired:TvnsController.LoopLease?=null
            var reason="手动停止"
            try {
                event("会话开始 · ${params.first().durationMinutes}分钟 · 初始${this@InterventionManager.intensity}档")
                acquired=tvnsController.acquireLoop();lease=acquired
                var baseline=0.0
                if(config is InterventionConfig.Threshold) {
                    if(baseline<=0) {
                        ecgRepository.clearData();ecgRepository.switchMode(AppMode.BASE, baselineSeconds=EcgDataRepository.FEEDBACK_WINDOW_SECONDS)
                        while(baseline<=0) {
                            delay(1000)
                            check(tvnsController.status.value!=null) { "设备连接已失效" }
                            val buffered=ecgRepository.bufferedWindowSeconds
                            val window=EcgDataRepository.FEEDBACK_WINDOW_SECONDS
                            presentation.value=if(buffered<window) "采集基线 · 剩余${window-buffered}秒" else "基线窗口已满 · 正在确认有效RMSSD"
                            if(buffered>=window && ecgRepository.metricsFlow.value.rmssd>0 && android.os.SystemClock.elapsedRealtime()-ecgRepository.metricsFlow.value.calculatedAtMs in 0..3000)
                                baseline=ecgRepository.finishBaselineAndGetResult(preserveBuffer=true)
                        }
                    }
                    baselineRmssd.value=baseline
                    event("基线已确认：%.2f ms · 阈值 %.2f ms".format(baseline,baseline*1.2))
                }
                val strategy=when(config) { is InterventionConfig.Fixed -> InterventionStrategy.FIXED; is InterventionConfig.Threshold -> InterventionStrategy.THRESHOLD;else -> InterventionStrategy.TREND }
                if(config !is InterventionConfig.Threshold) ecgRepository.clearData()
                ecgRepository.switchMode(AppMode.tVNS,strategy)
                suspend fun apply(index:Int) {
                    event("正在应用${if(index==0) "固定/增强" else "维持"}参数 · 等待设备回读")
                    switching.value=true
                    try {
                        tvnsController.applyStrategyConfirmed(acquired!!,params[index].copy(currentIntensity=this@InterventionManager.intensity))
                        activeParameter.value=index
                    } finally { switching.value=false }
                    event("${if(index==0) "固定/增强" else "维持"}参数已确认运行 · 实际${tvnsController.status.value?.intensity}档")
                }
                apply(0)
                val end=android.os.SystemClock.elapsedRealtime()+params.first().durationMinutes*60000L
                var maintenance=false
                val rule=LegacyFeedbackRule()
                var lastMetric:com.example.platform.ecg.EcgMetricsState?=null
                withTimeout(params.first().durationMinutes*60000L) {
                while(isActive) {
                    delay(1000)
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(now>=end) { reason="总干预时间到达";break }
                    val state=tvnsController.status.value ?: error("设备连接失效，状态未知")
                    check(state.state==TherapyState.RUNNING) { "设备已停止或暂停" }
                    this@InterventionManager.intensity=state.intensity
                    val metric=ecgRepository.metricsFlow.value
                    val remaining=(end-now+999)/1000
                    val fresh=now-metric.calculatedAtMs in 0..3000 && metric.isValidForFeedback && metric.rmssd.isFinite() && metric.rmssd>0
                    val feedback=when {
                        config is InterventionConfig.Fixed -> "固定参数 · 不参与反馈切换"
                        !fresh -> "反馈准备中 · 等待有效60秒窗口"
                        config is InterventionConfig.Trend && !trendProgress.value.ready -> "反馈准备中 · 趋势${trendProgress.value.samples}/60个有效值"
                        else -> "反馈判定中"
                    }
                    presentation.value="${if(maintenance) "维持型" else if(config is InterventionConfig.Fixed) "固定参数" else "增强型"}运行 · 剩余${remaining/60}:${(remaining%60).toString().padStart(2,'0')} · $feedback"
                    if(metric===lastMetric)continue
                    lastMetric=metric
                    val value=metric.strategyFeedbackValue
                    if(now-metric.calculatedAtMs !in 0..3000 || !metric.isValidForFeedback || !value.isFinite() || value<=0)continue
                    file?.appendText("${System.currentTimeMillis()},RMSSD,$value,baseline=$baseline,intensity=${state.intensity}\n")
                    val next=when(config) {
                        is InterventionConfig.Threshold -> rule.threshold(value,baseline)
                        is InterventionConfig.Trend -> rule.trend(value,maintenance)
                        else -> maintenance
                    }
                    if(config is InterventionConfig.Trend) trendProgress.value=rule.progress
                    if(next!=maintenance) {
                        event("RMSSD %.2f ms · 请求切换${if(next) "维持型" else "增强型"}".format(value))
                        apply(if(next)1 else 0);maintenance=next
                    }
                }
                }
            } catch(e:TimeoutCancellationException) { reason="总干预时间到达" }
            catch(e:CancellationException) { /* Stop is confirmed in finally. */ }
            catch(e:Exception) { reason="异常：${e.message}" }
            finally {
                activeParameter.value=null
                withContext(NonCancellable) {
                    var stopped=false
                    try {
                        if(acquired!=null) { runCatching { event("$reason · 请求停止") };tvnsController.stopLoopConfirmed(acquired!!);stopped=true }
                    } catch(e:Exception) { presentation.value="停止未确认：${e.message}，请检查设备" }
                    finally {
                        acquired?.let { tvnsController.releaseLoop(it) };lease=null
                        ecgRepository.switchMode(AppMode.IDLE)
                        if(stopped)runCatching { event("$reason · 设备已确认停止") }
                        else if(acquired==null) presentation.value=reason
                        running.value=false
                    }
                }
            }
        }
    }
    fun stopIntervention() { lease?.let { tvnsController.cancelLoopStart(it) };job?.cancel() }
    fun updateIntensity(level:Int) {
        val owned=lease ?: return
        if(adjusting.value || switching.value || !running.value || level !in 0..tvnsController.maximumLevel)return
        adjusting.value=true
        scope.launch {
            try {
                val applied=tvnsController.adjustLoopIntensityConfirmed(owned,owned.modeId,level,
                    canAdjust={ lease === owned && running.value && !switching.value }) { intensity=level }
                if (applied) event("调档已确认：$level 档")
            }
            catch(e:Exception) { presentation.value="调档未确认：${e.message}" }
            finally { adjusting.value=false }
        }
    }
}
