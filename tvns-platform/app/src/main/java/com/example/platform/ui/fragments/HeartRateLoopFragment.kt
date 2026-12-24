package com.example.platform.ui.fragments

import androidx.core.view.doOnPreDraw
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.controller.MainActivity
import com.example.platform.logic.AppMode
import com.example.platform.logic.heartrate.*
import com.example.platform.sj01.TherapyState
import com.example.platform.tvns.TvnsController
import com.example.platform.ui.widgets.EcgView
import com.example.platform.ui.widgets.HeartRateTrendView
import com.example.platform.viewmodel.MainViewModel
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale

class HeartRateLoopFragment : Fragment() {
    private var feedbackMetric = FeedbackMetric.HEART_RATE
    private var fallingFeedback = false
    private var percentageFeedback = false
    private var recordsSheet: com.google.android.material.bottomsheet.BottomSheetDialog? = null
    private lateinit var metricSelector: com.google.android.material.button.MaterialButton
    private lateinit var feedbackHeading: TextView
    private lateinit var feedbackTiming: TextView
    private fun chooseFeedback() {
        if(!settingsReady) { showError("设置正在准备，请稍候");return }
        if (starting || session?.closed == false) { showError("请先停止闭环，再切换反馈指标"); return }
        val metrics = FeedbackMetric.values()
        android.app.AlertDialog.Builder(requireContext()).setTitle("反馈闭环指标")
            .setSingleChoiceItems(metrics.map { it.label }.toTypedArray(), metrics.indexOf(feedbackMetric)) { dialog, index ->
                feedbackMetric = metrics[index]
                latestTrendSample = null; lastGoodHeartRate = null; heartTrend.reset()
                session = null
                fields[1].setText(if(feedbackMetric == FeedbackMetric.LF_HF) "0.5" else "5")
                fields[5].setText(if(feedbackMetric == FeedbackMetric.LF_HF) "0.2" else "2")
                metricSelector.text = "${feedbackMetric.label}  ▾"
                feedbackHeading.text = "${feedbackMetric.label}反馈闭环"
                feedbackTiming.text = "约${feedbackMetric.warmupSeconds}秒后出现，每${feedbackMetric.intervalSeconds}秒更新；仅新结果参与判断"
                heartTrend.metricLabel = feedbackMetric.label
                updateFeedbackLabels()
                dialog.dismiss(); render()
            }.setNegativeButton("取消", null).show()
    }
    private fun updateFeedbackLabels() {
        if(!settingsReady)return
        fields[0].isEnabled=feedbackMetric==FeedbackMetric.HEART_RATE
        if(feedbackMetric!=FeedbackMetric.HEART_RATE)fields[0].setText(feedbackMetric.warmupSeconds.toString())
        (fields[0].parent as? LinearLayout)?.let { (it.getChildAt(0) as TextView).text =
            if(feedbackMetric==FeedbackMetric.HEART_RATE) "基线时长 / 秒" else "基线（随计算窗口）" }
        (fields[1].parent as? LinearLayout)?.let { (it.getChildAt(0) as TextView).text = "触发变化量 / ${if(percentageFeedback)"%" else feedbackMetric.unit}" }
        (fields[5].parent as? LinearLayout)?.let { (it.getChildAt(0) as TextView).text = "恢复变化量" }
        (fields[2].parent as? LinearLayout)?.let { (it.getChildAt(0) as TextView).text = "越阈次数" }
    }

    private val model by activityViewModels<MainViewModel>()
    private val devices by activityViewModels<com.example.platform.viewmodel.DeviceViewModel>()
    private val activityController get() = (requireActivity() as MainActivity).tvnsController
    private var controlScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var contentLayout: LinearLayout
    private lateinit var settingsLayout: LinearLayout
    private lateinit var waveform: EcgView
    private var enlargedWaveform: EcgView? = null
    private lateinit var heartTrend: HeartRateTrendView
    private lateinit var thresholdInfo: TextView
    private lateinit var thresholdValue: TextView
    private lateinit var baselineHint: TextView
    private lateinit var baselineBar: ProgressBar
    private lateinit var modeA: TextView
    private lateinit var modeB: TextView
    private lateinit var triggerRecords: TextView
    private lateinit var comparisonInfo: TextView
    private var condition = "UNMARKED"
    private val triggerHistory = ArrayDeque<String>()
    private var lastRmssd: Pair<Long, Double>? = null
    private var latestTrendSample: TriggerEcgSample? = null
    private var trendDataGeneration=Long.MIN_VALUE
    private var lastGoodHeartRate: Pair<Long, Double>? = null
    private var lastRenderToken: List<Any?>? = null
    private lateinit var summary: TextView
    private lateinit var stopBanner:TextView
    private lateinit var device: TextView
    private lateinit var heartbeatStatus: TextView
    private lateinit var modeInfo: TextView
    private lateinit var logText: TextView
    private lateinit var startReason: TextView
    private var exitPending = false
    private var exitDialog: android.app.AlertDialog? = null
    private lateinit var startButton: Button
    private lateinit var configureButton: Button
    private lateinit var settingsButton: Button
    private lateinit var stopButton: Button
    private lateinit var fields: List<EditText>
    private var settingsReady=false
    private lateinit var totalDurationCell: LinearLayout
    private lateinit var bMinutes: EditText
    private lateinit var bSeconds: EditText
    private lateinit var intensityInfo: TextView
    private lateinit var decreaseButton: Button
    private lateinit var increaseButton: Button
    private var intensityPlan: LoopIntensityPlan? = null
    private var currentParameterId: Int? = null
    private var adjustingLevel = false
    private var switchRevision = 0L
    private var levelNotice = ""
    private var levelNoticeUntil = 0L
    private val modeSelectors = mutableMapOf<Int, Spinner>()
    private val modeSummaries = mutableMapOf<Int, TextView>()
    private var availableModes = emptyList<com.example.platform.sj01.Sj01Mode>()
    private var savedModes = emptyMap<Int, com.example.platform.sj01.Sj01Mode>()
    private var modesLoaded = false
    private lateinit var settingsPreview: TextView
    private lateinit var unitToggleHost: LinearLayout
    private lateinit var thresholdPreviewHost: LinearLayout
    private lateinit var followLevelLabel: TextView
    private var session: HeartRateLoopSession? = null
    private var lease: TvnsController.LoopLease? = null
    private var recorder: HeartRateLoopRecorder? = null
    private var lastFile: File? = null
    private var startup: Job? = null
    private var starting = false
    private val recentEvents = ArrayDeque<String>()
    private var exportFile: File? = null
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val file = exportFile
        if (uri != null && file != null) {
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireContext().contentResolver.openOutputStream(uri)?.use { output ->
                            file.inputStream().use { it.copyTo(output) }
                        } ?: error("无法打开导出位置")
                    }
                    Toast.makeText(context, "闭环记录已导出", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) { showError("导出失败：${error.message}") }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        settingsReady=false
        lastRenderToken=null
        if (!controlScope.isActive) controlScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val context = requireContext()
        contentLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams=ViewGroup.LayoutParams(-1,-1)
            setPadding(12.dp(), 6.dp(), 12.dp(), 8.dp())
            setBackgroundColor(android.graphics.Color.parseColor("#F5F7FC"))
        }
        fun label(value: String = "", size: Float = 12f) = TextView(context).apply {
            text = value; textSize = size; setTextColor(android.graphics.Color.parseColor("#334155"))
        }
        fun take(view: View): View { (view.parent as? ViewGroup)?.removeView(view); return view }
        fun pair(first: View, second: View, height: Int): LinearLayout = LinearLayout(context).apply {
            addView(take(first), LinearLayout.LayoutParams(0,height,1f).apply { marginEnd=3.dp() })
            addView(take(second), LinearLayout.LayoutParams(0,height,1f).apply { marginStart=3.dp() })
        }
        waveform = EcgView(context).apply { setSampleRate(250) }
        heartTrend = HeartRateTrendView(context).apply { minimumHeight=80.dp(); metricLabel=feedbackMetric.label; falling=fallingFeedback }
        thresholdInfo = label("心率\n-- bpm",26f)
        thresholdValue = label("触发阈值\n-- bpm",26f)
        baselineHint = label("",13f).apply {
            visibility=View.GONE;setTypeface(null,android.graphics.Typeface.BOLD)
            setPadding(5.dp(),0,0,2.dp())
        }
        baselineBar = ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal).apply {
            visibility=View.GONE;isIndeterminate=false
            progressTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#2563EB"))
            progressBackgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#DBEAFE"))
        }
        summary = label("未开始",12f).apply { gravity=android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL }
        stopBanner=label("",13f).apply { visibility=View.GONE;setPadding(10.dp(),7.dp(),10.dp(),7.dp()) }
        device = label("腕表未连接 · 刺激器未连接",11f)
        heartbeatStatus = label()
        modeInfo = label("请先连接设备",12f).apply { setPadding(0,3.dp(),0,3.dp()); maxLines=2 }
        modeA = label("A基础参数\n尚未设置",12f).apply { maxLines=3; setOnClickListener { showModeDetails(true) } }
        modeB = label("B触发参数\n尚未设置",12f).apply { maxLines=3; setOnClickListener { showModeDetails(false) } }
        triggerRecords = label("暂无记录",12f)
        logText = label("",11f)
        configureButton = button("连接设备") {
            val main = requireActivity() as MainActivity
            when {
                devices.device1Connected.value != true -> main.connectECGDevice()
                activityController.status.value == null -> main.connectVNSDevice()
                else -> main.showDeviceFragment()
            }
        }
        settingsButton = button("模式与规则") {
            if (starting || session?.closed == false) showError("请先停止闭环再修改参数")
            else showSettingsDialog()
        }
        startReason = label("",12f)
        startButton = button("开始闭环") {
            val current = session
            if (current != null && current.engine.phase == HeartRateLoopPhase.QUALITY_PAUSED) {
                val status = activityController.status.value
                if (status?.state == TherapyState.IDLE && status.intensity == 0 &&
                    devices.device1Connected.value == true && devices.device2Connected.value == true &&
                    (requireActivity() as MainActivity).isWristbandCollecting()) current.confirmContinue()
            } else begin()
        }.apply { isEnabled=false }
        stopButton = button("停止") { requestStop() }
        decreaseButton = button("−") { adjustLevel(-1) }.apply { contentDescription="降低一档，零档关闭输出但继续闭环" }
        increaseButton = button("＋") { adjustLevel(1) }.apply { contentDescription="提高一档" }
        intensityInfo = label("-- 档",13f).apply { gravity=android.view.Gravity.CENTER }
        val recordsPanel=ScrollView(context).apply {
            visibility=View.GONE
            background=panelBackground("#FFFFFF","#E2E8F0")
        }
        val recordsDialog=com.google.android.material.bottomsheet.BottomSheetDialog(context).also { recordsSheet=it }
        val recordsButton = button("实验记录 ▴") {
            recordsPanel.visibility=View.VISIBLE
            recordsDialog.show()
        }.apply { tag="inline-record-toggle" }

        // Preserve the familiar ECG/HR card followed by the device/mode card.
        contentLayout.removeAllViews()
        contentLayout.addView(LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL;minimumHeight=58.dp();setPadding(0,0,140.dp(),0)
            gravity=android.view.Gravity.CENTER_VERTICAL
            feedbackHeading = label("${feedbackMetric.label}反馈闭环",20f).apply { setTypeface(null,android.graphics.Typeface.BOLD) }
            addView(feedbackHeading,LinearLayout.LayoutParams(-1,-2))
            summary.gravity=android.view.Gravity.START
            addView(summary,LinearLayout.LayoutParams(-1,-2))
        },LinearLayout.LayoutParams(-1,-2))
        contentLayout.addView(stopBanner,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=5.dp() })
        val compact=resources.displayMetrics.heightPixels/resources.displayMetrics.density<850
        val chartPanel=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL;setPadding(10.dp(),7.dp(),10.dp(),6.dp())
            background=panelBackground("#FFFFFF","#E2E8F0")
            addView(LinearLayout(context).apply {
                gravity=android.view.Gravity.CENTER_VERTICAL
                addView(label("心电波形",12f).apply { setTextColor(android.graphics.Color.parseColor("#64748B")) },LinearLayout.LayoutParams(0,-2,1f))
                metricSelector = com.google.android.material.button.MaterialButton(context).apply {
                    text = "${feedbackMetric.label}  ▾"; textSize=13f; isAllCaps=false; cornerRadius=18.dp()
                    minHeight=0;minimumHeight=0;insetTop=0;insetBottom=0
                    setPadding(16.dp(),0,16.dp(),0)
                    setTextColor(android.graphics.Color.parseColor("#1D4ED8"))
                    backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#EFF6FF"))
                    strokeWidth=1.dp();strokeColor=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#DBEAFE"))
                    setOnClickListener { chooseFeedback() }
                }
                addView(metricSelector,LinearLayout.LayoutParams(-2,34.dp()))
            },LinearLayout.LayoutParams(-1,42.dp()))
            addView(waveform,LinearLayout.LayoutParams(-1,0,1f).apply { waveform.minimumHeight=40.dp() })
        }
        contentLayout.addView(chartPanel,LinearLayout.LayoutParams(-1,0,0.85f).apply { bottomMargin=7.dp() })
        val metricsPanel=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL;setPadding(10.dp(),6.dp(),10.dp(),7.dp());background=panelBackground("#FFFFFF","#E2E8F0")
            addView(LinearLayout(context).apply { gravity=android.view.Gravity.CENTER_VERTICAL
                addView(label("实时指标",12f),LinearLayout.LayoutParams(0,-2,1f))
                addView(button("窗口设置") { showSettingsDialog(2) },LinearLayout.LayoutParams(-2,34.dp()))
                addView(button("?") { showHelp("实时指标", "四个指标始终实时计算。计算窗口为首次结果所需数据时长，更新周期为后续计算间隔。无效数据时显示 --，不会用于触发。") },LinearLayout.LayoutParams(36.dp(),34.dp()))
            })
            addView(com.example.platform.ui.widgets.LiveMetricsView(this@HeartRateLoopFragment),LinearLayout.LayoutParams(-1,-2))
        }
        contentLayout.addView(metricsPanel,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=7.dp() })
        val trendPanel=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL;setPadding(10.dp(),7.dp(),10.dp(),6.dp());background=panelBackground("#FFFFFF","#E2E8F0")
            addView(LinearLayout(context).apply {
                gravity=android.view.Gravity.CENTER_VERTICAL
                addView(pair(thresholdInfo,thresholdValue,32.dp()),LinearLayout.LayoutParams(0,32.dp(),1f))
                addView(button("触发规则") { showSettingsDialog(1) },LinearLayout.LayoutParams(-2,36.dp()))
                addView(button("?") { showFeedbackQuality() },LinearLayout.LayoutParams(36.dp(),36.dp()))
            })
            feedbackTiming = label("约${feedbackMetric.warmupSeconds}秒后出现，每${feedbackMetric.intervalSeconds}秒更新；仅新结果参与判断",11f)
            feedbackTiming.visibility=View.GONE
            // Baseline status is drawn inside the trend chart.
            // No independent baseline progress bar.
            addView(heartTrend,LinearLayout.LayoutParams(-1,0,1f))
        }
        contentLayout.addView(trendPanel,LinearLayout.LayoutParams(-1,0,1f).apply { bottomMargin=7.dp() })
        contentLayout.addView(LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL;setPadding(10.dp(),7.dp(),10.dp(),7.dp())
            background=panelBackground("#FFFFFF","#E2E8F0")
            addView(LinearLayout(context).apply { gravity=android.view.Gravity.CENTER_VERTICAL
                addView(label("刺激参数",13f),LinearLayout.LayoutParams(0,-2,1f))
                settingsButton.text="A/B 参数"
                addView(take(settingsButton),LinearLayout.LayoutParams(-2,36.dp()))
            })
            addView(device,LinearLayout.LayoutParams(-1,20.dp()))
            addView(pair(modeA,modeB,-2),LinearLayout.LayoutParams(-1,-2).apply { topMargin=3.dp();bottomMargin=5.dp() })
            // Device management is available through the global device indicator.
            addView(modeInfo,LinearLayout.LayoutParams(-1,-2))
            addView(LinearLayout(context).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(take(decreaseButton),LinearLayout.LayoutParams(42.dp(),42.dp()))
            background=panelBackground("#FFFFFF","#D8E4ED")
            intensityInfo.textSize=16f;intensityInfo.setTypeface(null,android.graphics.Typeface.BOLD)
            addView(intensityInfo,LinearLayout.LayoutParams(0,42.dp(),1f))
            addView(take(increaseButton),LinearLayout.LayoutParams(42.dp(),42.dp()))
            },LinearLayout.LayoutParams(-1,44.dp()).apply { topMargin=6.dp() })
        },LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=5.dp() })
        contentLayout.addView(take(recordsButton),LinearLayout.LayoutParams(-2,32.dp()).apply { topMargin=3.dp();gravity=android.view.Gravity.CENTER_HORIZONTAL })
        val details=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL;setPadding(10.dp(),6.dp(),10.dp(),6.dp())
            logText.visibility=View.GONE
            comparisonInfo=label("闭环启动后自动对照，模拟结果不控制设备",12f)
            addView(comparisonInfo,LinearLayout.LayoutParams(-1,-2))
            fun action(label:String, click:()->Unit)=button(label,click)
            addView(LinearLayout(context).apply {
                listOf("平稳开始" to "REST","波动开始" to "CHANGE","结束标记" to "UNMARKED").forEach { (title,id) ->
                    addView(action(title) {
                        val loop=session
                        if(loop==null || loop.closed) showError("请先开始闭环")
                        else {
                            loop.annotate("CONDITION from=$condition to=$id")
                            condition=id
                            Toast.makeText(context,"已记录$title",Toast.LENGTH_SHORT).show()
                        }
                    },LinearLayout.LayoutParams(0,42.dp(),1f))
                }
            },LinearLayout.LayoutParams(-1,-2))
            addView(triggerRecords,LinearLayout.LayoutParams(-1,-2))
            addView(action("导出本次记录") {
                val file=lastFile
                if(file==null || session?.closed!=true) showError("请先结束闭环，再导出记录")
                else { exportFile=file;export.launch(file.name) }
            },LinearLayout.LayoutParams(-1,38.dp()))
        }
        recordsPanel.addView(details,android.widget.FrameLayout.LayoutParams(-1,-2))
        recordsPanel.layoutParams=ViewGroup.LayoutParams(-1,minOf(380.dp(),resources.displayMetrics.heightPixels/2))
        recordsDialog.setContentView(recordsPanel)
        contentLayout.addView(startReason,LinearLayout.LayoutParams(-1,-2))
        contentLayout.addView(pair(startButton,stopButton,48.dp()),LinearLayout.LayoutParams(-1,48.dp()).apply { topMargin=5.dp() })
        return contentLayout
    }

    fun requestExitAfterStop(onStopped: () -> Unit) {
        if (exitPending || exitDialog?.isShowing == true) return
        val active = session
        val deviceState = activityController.status.value?.state
        // A confirmed terminal stop also permits leaving after an error or BLE disconnect.
        val alreadyStopped = active?.closed == true && active.engine.stopConfirmed &&
            (deviceState == null || deviceState == TherapyState.IDLE)
        if (!starting && (active == null || alreadyStopped)) {
            onStopped(); return
        }
        exitDialog = android.app.AlertDialog.Builder(requireContext())
            .setTitle("结束并退出实验？")
            .setMessage("离开将结束本次闭环并停止刺激，等待设备确认停止后退出。")
            .setNegativeButton("取消", null)
            .setPositiveButton("结束并退出") { _, _ ->
                exitPending = true
                val startupJob = startup
                startupJob?.cancel()
                controlScope.launch {
                    try {
                        startupJob?.join()
                        val current = session
                        if (current != null && !current.closed) current.stop()
                        while (current != null && !current.closed) delay(100)
                        // An explicit retry after a failed stop must be able to verify the
                        // physical device again; the terminal ERROR phase itself cannot reset.
                        val retriedStop = current?.closed == true && current.engine.phase == HeartRateLoopPhase.ERROR
                        if(retriedStop) { activityController.stopAndConfirmManual();current?.engine?.confirmStopRetry() }
                        if (current != null && current.engine.phase != HeartRateLoopPhase.STOPPED && !retriedStop) {
                            showError("停止未确认，请确认设备停止后重试退出")
                            return@launch
                        }
                        if (current == null) activityController.stopAndConfirmManual()
                        if (isAdded) onStopped()
                    } catch (error: Exception) {
                        if (error !is CancellationException) showError("停止未确认：${error.message}")
                    } finally { exitPending = false }
                }
            }.show().apply {
                // The app theme uses white primary text; explicitly contrast dialog actions.
                tintDialogButtons(this)
                getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply {
                    setTextColor(android.graphics.Color.parseColor("#BE123C"))
                    minHeight = 48.dp()
                }
                getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.minHeight = 48.dp()
                setOnDismissListener { exitDialog = null }
            }
    }

    fun requestStop() {
        startup?.cancel()
        val active=session
        if(active!=null && !active.closed) { active.stop(); return }
        controlScope.launch {
            val feedback=try {
                activityController.stopAndConfirmManual()
                if(session?.engine?.phase==HeartRateLoopPhase.ERROR)session?.engine?.confirmStopRetry()
                render()
                session?.engine?.let { LoopStopPresentation.message(it) } ?: "设备已确认停止"
            } catch(error:Exception) { "停止未确认：${error.message}" }
            context?.let { Toast.makeText(it,feedback,Toast.LENGTH_LONG).show() }
            if(view!=null) summary.text=feedback
        }
    }

    private fun showEcgDialog() {
        val preview=EcgView(requireContext()).apply { setSampleRate(250) }
        enlargedWaveform=preview
        val box=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL;setPadding(16.dp(),8.dp(),16.dp(),8.dp())
            addView(preview,LinearLayout.LayoutParams(-1,210.dp()))
            addView(com.example.platform.ui.widgets.LiveAcquisitionPanel(this@HeartRateLoopFragment))
            addView(TextView(context).apply {
                text=if(devices.device1Connected.value!=true) "请先连接腕表" else
                    if(!(requireActivity() as MainActivity).isWristbandCollecting()) "开始实验后自动采集" else "实时心电 · 最近5秒"
                textSize=12f
            })
        }
        android.app.AlertDialog.Builder(requireContext()).setTitle("心电详情").setView(box)
            .setPositiveButton("关闭",null).show().apply {
                tintDialogButtons(this)
                setOnDismissListener { if(enlargedWaveform===preview) enlargedWaveform=null }
            }
    }

    private fun showModeDetails(base:Boolean) {
        if(!settingsReady)return
        val plan=intensityPlan
        val id=plan?.let { if(base) it.baseId else it.triggerId } ?: fields[if(base)8 else 10].text.toString().toIntOrNull()
        val mode=savedModes[id]
        if(mode==null) { showError("请先连接设备，再设置A/B模式");return }
        val state=activityController.status.value
        val description=modeDescription(mode)+"\n初始配置：${fields[if(base)9 else 7].text}档"+
            (plan?.let { "\n本次${if(session?.closed==true) "最终" else ""}目标：${it.level(id!!)}档" } ?: "")+
            (if(currentParameterId==id && session?.closed==false && state!=null) "\n设备回读：${state.intensity}档 · ${state.state.label}" else "")+
            "\n手动调档后，A/B 切换沿用当前实际档位。"+
            if(base) "\n总运行 ${fields[11].text}分钟" else "\n每次持续 ${durationLabel(fields[3].text.toString().toIntOrNull() ?: 0)}，随后恢复A"
        val dialog=android.app.AlertDialog.Builder(requireContext()).setTitle(if(base)"A参数(来源模式)" else "B参数(来源模式)")
            .setMessage(description).setPositiveButton("关闭",null)
        if(!starting && session?.closed!=false) dialog.setNeutralButton("设备参数") { _,_-> (requireActivity() as MainActivity).connectVNSDevice() }
        tintDialogButtons(dialog.show())
    }

    private fun showRecordsDialog() {
        val box=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL;setPadding(16.dp(),0,16.dp(),0) }
        (triggerRecords.parent as? ViewGroup)?.removeView(triggerRecords)
        (logText.parent as? ViewGroup)?.removeView(logText)
        logText.visibility=View.GONE
        val history=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL
            addView(triggerRecords,LinearLayout.LayoutParams(-1,-2))
            addView(logText,LinearLayout.LayoutParams(-1,-2))
        }
        box.addView(ScrollView(requireContext()).apply {
            addView(history,android.widget.FrameLayout.LayoutParams(-1,-2))
        },LinearLayout.LayoutParams(-1,180.dp()))
        fun action(label:String, click:()->Unit)=com.google.android.material.button.MaterialButton(requireContext()).apply {
            text=label;isAllCaps=false;textSize=12f;setOnClickListener { click() }
            setTextColor(android.graphics.Color.parseColor("#1E40AF"))
            backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#E8EEF8"))
            cornerRadius=10.dp()
        }
        box.addView(action("诊断详情") { logText.visibility=if(logText.visibility==View.VISIBLE)View.GONE else View.VISIBLE },LinearLayout.LayoutParams(-1,42.dp()))
        box.addView(LinearLayout(requireContext()).apply {
            addView(action("憋气开始") { session?.annotate("BREATH_HOLD_START") },LinearLayout.LayoutParams(0,42.dp(),1f))
            addView(action("恢复呼吸") { session?.annotate("BREATH_HOLD_END") },LinearLayout.LayoutParams(0,42.dp(),1f))
        },LinearLayout.LayoutParams(-1,42.dp()))
        box.addView(action("导出本次记录") {
            val file=lastFile
            if(file==null || session?.closed!=true) showError("请先结束闭环，再导出记录")
            else { exportFile=file;export.launch(file.name) }
        },LinearLayout.LayoutParams(-1,42.dp()))
        android.app.AlertDialog.Builder(requireContext()).setTitle("实验记录")
            .setView(box).setPositiveButton("关闭",null).show().apply { tintDialogButtons(this) }
    }

    private fun tintDialogButtons(dialog:android.app.AlertDialog) {
        listOf(android.app.AlertDialog.BUTTON_POSITIVE,android.app.AlertDialog.BUTTON_NEGATIVE,android.app.AlertDialog.BUTTON_NEUTRAL).forEach {
            dialog.getButton(it)?.setTextColor(android.graphics.Color.parseColor("#2563EB"))
        }
    }

    private fun initializeSettingsAfterFirstFrame(root:View) {
        root.doOnPreDraw {
            viewLifecycleOwner.lifecycleScope.launch {
                val appContext=requireContext().applicationContext
                val saved=withContext(Dispatchers.IO) {
                    appContext.getSharedPreferences("heart_rate_parameter_templates",android.content.Context.MODE_PRIVATE).getString("saved",null)
                }
                settingsLayout=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
                modeSelectors.clear();modeSummaries.clear()
                val defaults=listOf(
                    "基线合格时长（30～600秒）" to "30",
                    "触发增量（bpm）" to "5",
                    "越阈次数 N（窗口 N+2秒）" to "3",
                    "B 持续时长（秒）" to "30",
                    "冷却时长（秒）" to "60",
                    "恢复增量（须小于触发）" to "2",
                    "恢复持续时长（秒）" to "5",
                    "B 档位" to "0",
                    "A 来源模式编号" to "1",
                    "A 档位" to "0",
                    "B 来源模式编号" to "",
                    "总运行时长（分钟）" to "30"
                )
                val inputs=mutableListOf<EditText>()
                defaults.chunked(3).forEach { group ->
                    kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                        root.postOnAnimation { if(continuation.isActive)continuation.resumeWith(Result.success(Unit)) }
                    }
                    group.forEach { (label,value) -> inputs+=number(label,value) }
                }
                fields=inputs
                arrangeSettings();restoreParameterTemplates(saved)
                settingsReady=true;updateFeedbackLabels();render()
            }
        }
    }

    private fun inputUnit(field:EditText, unit:String) {
        field.setCompoundDrawablesRelative(null,null,
            if(unit.isBlank())null else com.example.platform.ui.widgets.InputUnitDrawable(requireContext(),unit),null)
        field.compoundDrawablePadding=4.dp()
    }

    private fun arrangeSettings() {
        val cells=fields.map { it.parent as LinearLayout }
        cells.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        settingsLayout.removeAllViews()
        fun text(value:String,size:Float=13f,bold:Boolean=false)=TextView(requireContext()).apply {
            this.text=value;textSize=size;setTextColor(android.graphics.Color.parseColor("#243E50"))
            if(bold)setTypeface(null,android.graphics.Typeface.BOLD)
        }
        fun hideLabel(index:Int) { (cells[index].getChildAt(0) as TextView).visibility=View.GONE }
        fun caption(index:Int,label:String,unit:String) {
            (cells[index].getChildAt(0) as TextView).apply { text=label;textSize=12f;setPadding(0,0,0,6.dp()) }
            fields[index].apply {
                textSize=16f;gravity=android.view.Gravity.CENTER_VERTICAL
                if(index in listOf(0,2,4,6,9))inputType=InputType.TYPE_CLASS_NUMBER
                layoutParams=LinearLayout.LayoutParams(-1,40.dp())
                background=panelBackground("#F8FAFC","#DCE3EA").apply { cornerRadius=7.dp().toFloat() }
            }
            inputUnit(fields[index],unit)
        }
        totalDurationCell=cells[11]
        totalDurationCell.apply { orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(0,6.dp(),0,16.dp());background=null }
        (totalDurationCell.getChildAt(0) as TextView).apply {
            text="闭环总时长";textSize=14f;setTextColor(android.graphics.Color.parseColor("#243E50"))
            layoutParams=LinearLayout.LayoutParams(0,-2,1f)
        }
        fields[11].apply { inputType=InputType.TYPE_CLASS_NUMBER;gravity=android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL;layoutParams=LinearLayout.LayoutParams(100.dp(),40.dp());background=panelBackground("#FFFFFF","#CBD5E1") }
        inputUnit(fields[11],"分钟")
        fun modeSelector(index:Int):Spinner {
            hideLabel(index);fields[index].visibility=View.GONE
            val spinner=Spinner(android.view.ContextThemeWrapper(requireContext(),android.R.style.Theme_Material_Light_NoActionBar),Spinner.MODE_DROPDOWN).apply {
                isEnabled=false;adapter=modeAdapter(listOf("待读取模式"));background=panelBackground("#FFFFFF","#C8D3DD")
                setPopupBackgroundDrawable(panelBackground("#FFFFFF","#CBD5E1"))
                if(android.os.Build.VERSION.SDK_INT>=29)isForceDarkAllowed=false
            }
            cells[index].setPadding(0,0,0,0)
            cells[index].addView(spinner,LinearLayout.LayoutParams(-1,40.dp()))
            modeSelectors[index]=spinner;return spinner
        }
        modeSelector(8);modeSelector(10)
        caption(9,"初始强度","档")
        cells[9].apply { orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(0,0,0,0) }
        (cells[9].getChildAt(0) as TextView).apply { setPadding(0,0,6.dp(),0);layoutParams=LinearLayout.LayoutParams(0,-2,1f) }
        fields[9].apply { gravity=android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL;layoutParams=LinearLayout.LayoutParams(74.dp(),40.dp());background=panelBackground("#FFFFFF","#C8D3DD") }
        fun modePanel(title:String,index:Int,base:Boolean) {
            val panel=LinearLayout(requireContext()).apply {
                orientation=LinearLayout.VERTICAL;setPadding(14.dp(),12.dp(),14.dp(),12.dp())
                background=panelBackground("#EBF4FF","#EBF4FF")
            }
            panel.addView(text(title,14f,true),LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=10.dp() })
            val row=LinearLayout(requireContext()).apply { gravity=android.view.Gravity.CENTER_VERTICAL }
            row.addView(cells[index],LinearLayout.LayoutParams(0,-2,1.05f).apply { marginEnd=10.dp() })
            if(base) row.addView(cells[9],LinearLayout.LayoutParams(0,-2,1f))
            else {
                followLevelLabel=text("▣ 强度跟随 A（${fields[9].text}档）",11f).apply {
                    setTextColor(android.graphics.Color.parseColor("#587891"));setPadding(8.dp(),6.dp(),8.dp(),6.dp())
                    background=panelBackground("#DEEBF8","#DEEBF8")
                }
                row.addView(followLevelLabel,LinearLayout.LayoutParams(0,-2,1f))
            }
            panel.addView(row)
            if(!base) {
                val durationCell=cells[3];hideLabel(3);fields[3].visibility=View.GONE
                val rowDuration=LinearLayout(requireContext()).apply { gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(0,10.dp(),0,0) }
                rowDuration.addView(text("每次持续"),LinearLayout.LayoutParams(0,-2,1f))
                fun part():EditText=EditText(requireContext()).apply {
                    inputType=InputType.TYPE_CLASS_NUMBER;isSingleLine=true;textSize=16f
                    setTextColor(android.graphics.Color.parseColor("#243E50"));gravity=android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                    setPadding(8.dp(),0,8.dp(),0);background=panelBackground("#FFFFFF","#C8D3DD")
                    rowDuration.addView(this,LinearLayout.LayoutParams(64.dp(),40.dp()))
                }
                bMinutes=part();rowDuration.addView(text("分"),LinearLayout.LayoutParams(-2,-2).apply { marginStart=6.dp();marginEnd=10.dp() })
                bSeconds=part();rowDuration.addView(text("秒"),LinearLayout.LayoutParams(-2,-2).apply { marginStart=6.dp() })
                durationCell.setPadding(0,0,0,0);durationCell.addView(rowDuration)
                panel.addView(durationCell,LinearLayout.LayoutParams(-1,-2))
            }
            val summary=text("参数待读取",11f).apply { setTextColor(android.graphics.Color.parseColor("#64748B"));setPadding(0,8.dp(),0,0) }
            panel.addView(summary);modeSummaries[index]=summary
            settingsLayout.addView(panel,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=12.dp() })
        }
        modePanel("A · 基础参数",8,true);modePanel("B · 触发参数",10,false)
        val rules=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL }
        unitToggleHost=LinearLayout(requireContext()).apply { gravity=android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL }
        rules.addView(LinearLayout(requireContext()).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(text("触发变化量"),LinearLayout.LayoutParams(0,-2,1f))
            addView(unitToggleHost,LinearLayout.LayoutParams(144.dp(),34.dp()))
        },LinearLayout.LayoutParams(-1,42.dp()))
        hideLabel(1);caption(1,"触发变化量",if(percentageFeedback)"%" else feedbackMetric.unit);hideLabel(1)
        rules.addView(cells[1],LinearLayout.LayoutParams(-1,-2))
        thresholdPreviewHost=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL;setPadding(4.dp(),4.dp(),0,8.dp()) }
        rules.addView(thresholdPreviewHost,LinearLayout.LayoutParams(-1,-2))
        caption(0,"基线时长","s");caption(4,"冷却时长","s");caption(2,"越阈次数","次");caption(6,"恢复持续","s")
        caption(5,"恢复变化量",if(percentageFeedback)"%" else feedbackMetric.unit)
        listOf(listOf(0,4),listOf(2,6),listOf(5)).forEach { group ->
            rules.addView(LinearLayout(requireContext()).apply {
                group.forEachIndexed { i,index -> addView(cells[index],LinearLayout.LayoutParams(0,-2,1f).apply { if(i==0)marginEnd=5.dp() else marginStart=5.dp() }) }
                if(group.size==1)addView(View(requireContext()),LinearLayout.LayoutParams(0,1,1f))
            },LinearLayout.LayoutParams(-1,-2).apply { topMargin=10.dp() })
        }
        settingsLayout.addView(rules,LinearLayout.LayoutParams(-1,-2))
        settingsPreview=text("",12f).apply { visibility=View.GONE };settingsLayout.addView(settingsPreview)
        settingsLayout.addView(text("").apply { visibility=View.GONE })
    }
    private fun number(label: String, initial: String): EditText {
        val row = if (settingsLayout.childCount == 0 || (settingsLayout.getChildAt(settingsLayout.childCount - 1) as LinearLayout).childCount == 2) {
            LinearLayout(requireContext()).also { settingsLayout.addView(it) }
        } else settingsLayout.getChildAt(settingsLayout.childCount - 1) as LinearLayout
        val cell = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(4.dp(), 2.dp(), 4.dp(), 2.dp())
            row.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(requireContext()).apply {
                text = when {
                    label.startsWith("总运行") -> "总运行 / 分钟"
                    label.startsWith("基线") -> "合格基线 / 秒"
                    label.startsWith("越阈") -> "窗口越阈次数 N"
                    label.startsWith("恢复增量") -> "恢复变化量 / ${feedbackMetric.unit}"
                    label.startsWith("恢复持续") -> "恢复持续 / 秒"
                    label.startsWith("冷却") -> "冷却时长 / 秒"
                    label.startsWith("触发增量") -> "触发变化量 / ${if(percentageFeedback)"%" else feedbackMetric.unit}"
                    label.contains("模式编号") -> "来源模式"
                    label.contains("档位") -> "初始强度 / 档"
                    else -> "持续时长 / 秒"
                };textSize = 11f; setTextColor(android.graphics.Color.parseColor("#475569"));setPadding(0,0,0,3.dp())
            })
        }
        return EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            isSingleLine = true; textSize = 16f; setTextColor(android.graphics.Color.parseColor("#0F172A"))
            setPadding(10.dp(), 0, 10.dp(), 0)
            background = panelBackground("#F8FAFC", "#CBD5E1")
            setOnFocusChangeListener { _, focus -> background = panelBackground(if(focus) "#EFF6FF" else "#F8FAFC", if(focus) "#2563EB" else "#CBD5E1") }
            setText(initial); cell.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 36.dp()))
        }
    }
    private fun showFeedbackQuality() {
        val now=SystemClock.elapsedRealtime()
        val report=FeedbackMetric.values().joinToString("\n\n") { metric ->
            "${metric.label}\n${model.repository.metricQualitySummary(metric,now)}"
        }
        showHelp("信号质量与等待原因", "${session?.engine?.detail ?: "等待有效数据"}\n\n$report\n\n原始心电每秒检查一次。工频检出时暂停新触发。回落后复核滤波残留和最近 5 个 R 峰，未通过时继续观察。频域指标需重新积累完整窗口。\n\n心率和 RMSSD 通过滤波复核后可在卡片和趋势图显示参考值。滤波参考值、补线和灰色历史值均不参与触发。")
    }
    private fun showHelp(title: String, message: String) {
        android.app.AlertDialog.Builder(requireContext()).setTitle(title).setMessage(message).setPositiveButton("知道了",null).show().also(::tintDialogButtons)
    }
    private fun Int.dp() = (this * resources.displayMetrics.density).toInt()
    private fun panelBackground(fill: String, border: String) = android.graphics.drawable.GradientDrawable().apply {
        setColor(android.graphics.Color.parseColor(fill));cornerRadius=12.dp().toFloat()
        setStroke(1.dp(),android.graphics.Color.parseColor(border))
    }
    private fun createMetricTimingPanel(): Pair<LinearLayout,List<Pair<EditText,EditText>>> {
        val box=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL;setPadding(0,12.dp(),0,12.dp()) }
        val table=LinearLayout(requireContext()).apply { orientation=LinearLayout.VERTICAL;background=panelBackground("#FFFFFF","#DFE5EB");clipToOutline=true }
        fun label(value:String)=TextView(requireContext()).apply { text=value;textSize=12f;setTextColor(android.graphics.Color.parseColor("#475569"));gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(10.dp(),0,6.dp(),0) }
        table.addView(LinearLayout(requireContext()).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL;setBackgroundColor(android.graphics.Color.parseColor("#F8FAFC"))
            listOf("指标","计算窗口 (s)","更新周期 (s)").forEach { addView(label(it),LinearLayout.LayoutParams(0,46.dp(),1f)) }
        })
        val inputs=FeedbackMetric.values().map { metric ->
            table.addView(View(requireContext()).apply { setBackgroundColor(android.graphics.Color.parseColor("#E5E9EF")) },LinearLayout.LayoutParams(-1,1.dp()))
            val row=LinearLayout(requireContext()).apply { gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(0,8.dp(),8.dp(),8.dp()) }
            row.addView(label("${metric.label} ⓘ").apply {
                setOnClickListener { showHelp(metric.label,if(metric==FeedbackMetric.HEART_RATE)"计算窗口5～30秒；更新周期1～5秒。" else "计算窗口30～300秒；更新周期5～30秒。短窗口频域指标需实测验证。") }
            },LinearLayout.LayoutParams(0,40.dp(),1f))
            fun input(value:Int,description:String)=EditText(requireContext()).apply {
                inputType=InputType.TYPE_CLASS_NUMBER;setText(value.toString());textSize=15f;isSingleLine=true
                gravity=android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL;setTextColor(android.graphics.Color.parseColor("#243E50"))
                contentDescription="${metric.label}$description";background=panelBackground("#FFFFFF","#CDD6DF").apply { cornerRadius=6.dp().toFloat() };setPadding(8.dp(),0,8.dp(),0)
                row.addView(this,LinearLayout.LayoutParams(0,40.dp(),1f).apply { marginStart=8.dp() })
            }
            val window=input(metric.warmupSeconds,"计算窗口，秒");val interval=input(metric.intervalSeconds,"更新周期，秒")
            table.addView(row);window to interval
        }
        box.addView(table)
        box.addView(label("修改后重新准备计算窗口").apply { textSize=11f;setPadding(0,10.dp(),0,0) })
        return box to inputs
    }

    private fun showSettingsDialog(page: Int = 0) {
        if(!settingsReady) { showError("设置正在准备，请稍候");return }
        if (starting || session?.closed == false) { showError("请先停止闭环再修改设置"); return }
        (settingsLayout.parent as? ViewGroup)?.removeView(settingsLayout)
        val snapshot=fields.map { it.text.toString() };var saved=false
        val dialog=android.app.Dialog(requireContext())
        val root=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL;isFocusableInTouchMode=true;setPadding(22.dp(),22.dp(),22.dp(),20.dp())
            background=panelBackground("#FFFFFF","#E2E8F0").apply { cornerRadius=20.dp().toFloat() }
        }
        root.addView(LinearLayout(requireContext()).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(0,0,0,10.dp())
            addView(TextView(requireContext()).apply {
                text=listOf("A/B 参数","触发规则","窗口设置")[page];textSize=20f
                setTypeface(null,android.graphics.Typeface.BOLD);setTextColor(android.graphics.Color.parseColor("#132B3B"))
            },LinearLayout.LayoutParams(0,-2,1f))
            if(page==1)addView(TextView(requireContext()).apply {
                text=feedbackMetric.label;textSize=11f;setTextColor(android.graphics.Color.parseColor("#2871AC"))
                setPadding(8.dp(),4.dp(),8.dp(),4.dp());background=panelBackground("#EAF4FF","#EAF4FF")
            },LinearLayout.LayoutParams(-2,-2).apply { marginEnd=8.dp() })
            addView(button("?") { showHelp("设置帮助", "A/B 使用设备已保存模式，强度跟随当前档位。百分比按基线换算，基线未就绪或≤0时不触发。心率窗口5～30秒、更新1～5秒；其他指标窗口30～300秒、更新5～30秒。修改窗口后重新准备数据。短窗口频域指标需实测验证。") },LinearLayout.LayoutParams(32.dp(),32.dp()))
            addView(button("×") { dialog.dismiss() },LinearLayout.LayoutParams(32.dp(),32.dp()).apply { marginStart=6.dp() })
        })
        (totalDurationCell.parent as? ViewGroup)?.removeView(totalDurationCell)
        root.addView(totalDurationCell, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=6.dp() })
        val bDuration = fields[3].text.toString().toIntOrNull() ?: 30
        bMinutes.setText((bDuration / 60).toString());bSeconds.setText((bDuration % 60).toString())
        val directionOptions=android.widget.RadioGroup(requireContext()).apply {
            orientation=android.widget.RadioGroup.HORIZONTAL
            setPadding(4.dp(),4.dp(),4.dp(),4.dp())
        }
        fun segmentedChoice(button:android.widget.RadioButton,primary:Boolean=true) {
            button.buttonDrawable=null;button.gravity=android.view.Gravity.CENTER
            button.minHeight=0;button.minimumHeight=0;button.minWidth=0;button.minimumWidth=0;button.includeFontPadding=false;button.setPadding(4.dp(),0,4.dp(),0)
            button.background=panelBackground("#F1F5F9","#F1F5F9")
            val states=arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf())
            button.backgroundTintList=android.content.res.ColorStateList(states,intArrayOf(android.graphics.Color.parseColor(if(primary)"#2472DE" else "#FFFFFF"),android.graphics.Color.parseColor("#F1F5F9")))
            button.setTextColor(android.content.res.ColorStateList(states,intArrayOf(if(primary)android.graphics.Color.WHITE else android.graphics.Color.parseColor("#1976B8"),android.graphics.Color.parseColor("#475569"))))
        }
        val rising=android.widget.RadioButton(requireContext()).apply { id=View.generateViewId();text="升高触发";textSize=13f;segmentedChoice(this) }
        val falling=android.widget.RadioButton(requireContext()).apply { id=View.generateViewId();text="降低触发";textSize=13f;segmentedChoice(this) }
        directionOptions.addView(rising,LinearLayout.LayoutParams(0,38.dp(),1f).apply { marginEnd=3.dp() })
        directionOptions.addView(falling,LinearLayout.LayoutParams(0,38.dp(),1f).apply { marginStart=3.dp() })
        directionOptions.check(if(fallingFeedback) falling.id else rising.id)
        val directionSection=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL
            addView(TextView(context).apply { text="${feedbackMetric.label} · 触发方向";textSize=13f;setTextColor(android.graphics.Color.parseColor("#334155")) })
            addView(directionOptions)

        }
        val (timingSection,timingInputs)=createMetricTimingPanel()
        val currentPage=page
        val percentageSnapshot=percentageFeedback
        val changeUnits=android.widget.RadioGroup(requireContext()).apply { orientation=LinearLayout.HORIZONTAL;setPadding(2.dp(),2.dp(),2.dp(),2.dp());background=panelBackground("#F1F5F9","#F1F5F9") }
        val absolute=android.widget.RadioButton(requireContext()).apply { id=View.generateViewId();text="绝对值";textSize=11f;segmentedChoice(this,false) }
        val percent=android.widget.RadioButton(requireContext()).apply { id=View.generateViewId();text="%";textSize=11f;segmentedChoice(this,false) }
        changeUnits.addView(absolute,LinearLayout.LayoutParams(0,-1,1f));changeUnits.addView(percent,LinearLayout.LayoutParams(0,-1,1f))
        changeUnits.check(if(percentageFeedback)percent.id else absolute.id)
        unitToggleHost.removeAllViews();unitToggleHost.addView(changeUnits,LinearLayout.LayoutParams(-1,-1))
        val thresholdPreview=TextView(requireContext()).apply { textSize=12f;setTextColor(android.graphics.Color.parseColor("#0F766E")) }
        thresholdPreviewHost.removeAllViews();thresholdPreviewHost.addView(thresholdPreview)
        fun previewThreshold() {
            val ref=session?.engine?.baseline
            val amount=fields[1].text.toString().toDoubleOrNull()
            val usePercent=changeUnits.checkedRadioButtonId==percent.id
            val unit=if(usePercent) "%" else feedbackMetric.unit
            (fields[1].parent as LinearLayout).let { (it.getChildAt(0) as TextView).text="触发变化量" }
            (fields[5].parent as LinearLayout).let { (it.getChildAt(0) as TextView).text="恢复变化量" }
            val target=if(ref!=null && ref>0 && amount!=null) {
                val delta=if(usePercent)ref*amount/100 else amount
                val v=ref+(if(directionOptions.checkedRadioButtonId==falling.id)-1 else 1)*delta
                if(feedbackMetric==FeedbackMetric.NUHF)v.coerceIn(0.0,100.0) else v
            } else null
            inputUnit(fields[1],unit);inputUnit(fields[5],unit)
            thresholdPreview.text=if(target==null) "等价阈值：基线就绪后显示" else "等价阈值 %.1f %s".format(Locale.US,target,feedbackMetric.unit)
        }
        changeUnits.setOnCheckedChangeListener { _,_ -> previewThreshold() }
        directionOptions.setOnCheckedChangeListener { _,_ -> previewThreshold() }
        val changeWatcher=object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){previewThreshold()}
            override fun afterTextChanged(s:android.text.Editable?){}
        }
        fields[1].addTextChangedListener(changeWatcher);fields[5].addTextChangedListener(changeWatcher)
        previewThreshold()
        fun timingValues()=timingInputs.map { (w,i) -> w.text.toString().toInt() to i.text.toString().toInt() }
        fun saveTiming() {
            val values=timingValues()
            val changed=FeedbackMetric.values().map { it.warmupSeconds to it.intervalSeconds } != values
            MetricTimingSettings.save(requireContext(),values)
            if(changed) { model.repository.clearData();session=null;latestTrendSample=null;lastGoodHeartRate=null;heartTrend.reset();updateFeedbackLabels() }
        }
        timingSection.visibility=if(page==2)View.VISIBLE else View.GONE
        directionSection.visibility=if(page==1)View.VISIBLE else View.GONE
        for(i in 0..2)settingsLayout.getChildAt(i).visibility=if((page==0 && i<2)||(page==1 && i==2))View.VISIBLE else View.GONE
        root.addView(directionSection);root.addView(timingSection)
        totalDurationCell.visibility=if(page==0)View.VISIBLE else View.GONE
        settingsPreview.visibility=View.GONE
        settingsLayout.getChildAt(settingsLayout.childCount-1).visibility=View.GONE
        root.addView(settingsLayout)
        val errorText=TextView(requireContext()).apply { textSize=12f;setTextColor(android.graphics.Color.parseColor("#BE123C"));visibility=View.GONE }
        root.addView(errorText)
        val toolsRow=LinearLayout(requireContext())
        fun tool(label:String)=com.google.android.material.button.MaterialButton(requireContext()).apply {
            text=label;textSize=12f;isAllCaps=false;cornerRadius=10.dp();minHeight=0;minimumHeight=0;insetTop=0;insetBottom=0;setPadding(0,0,0,0)
            setTextColor(android.graphics.Color.parseColor("#1D4ED8"));backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            toolsRow.addView(this,LinearLayout.LayoutParams(0,40.dp(),1f))
        }
        val reload=tool("⟳ 重新读取")
        val edit=tool("✎ 编辑设备模式")
        toolsRow.visibility=if(page==0)View.VISIBLE else View.GONE
        root.addView(toolsRow)
        val actions=LinearLayout(requireContext())
        fun action(label:String,primary:Boolean,click:()->Unit)=com.google.android.material.button.MaterialButton(requireContext()).apply {
            text=label;isAllCaps=false;textSize=14f;cornerRadius=(if(page==2)8 else 22).dp();minHeight=0;minimumHeight=0;insetTop=0;insetBottom=0
            backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor(if(primary) { if(page==0) "#1976B8" else "#2472DE" } else "#EEF2F6"))
            setTextColor(android.graphics.Color.parseColor(if(primary) "#FFFFFF" else "#334155"))
            actions.addView(this,LinearLayout.LayoutParams(0,48.dp(),1f).apply { marginStart=4.dp();marginEnd=4.dp() });setOnClickListener { click() }
        }
        action("取消",false) { dialog.dismiss() }
        action("保存",true) {
            try {
                if(currentPage==2) { saveTiming();saved=true;dialog.dismiss();render();return@action }
                percentageFeedback=changeUnits.checkedRadioButtonId==percent.id
                if(currentPage==1) {
                    readConfig();fallingFeedback=directionOptions.checkedRadioButtonId==falling.id
                    persistParameterTemplates();saved=true;session=null;heartTrend.reset();dialog.dismiss();render();return@action
                }
                fields[7].setText(fields[9].text.toString())
                val timingDraft=timingValues()
                FeedbackMetric.values().forEachIndexed { i,m -> MetricTimingSettings.validate(m,timingDraft[i].first,timingDraft[i].second) }
                val minutes=bMinutes.text.toString().toIntOrNull()
                val seconds=bSeconds.text.toString().toIntOrNull()
                require(minutes != null && minutes in 0..1440 && seconds != null && seconds in 0..59) { "B 持续时间请填写整数，秒数须为0～59" }
                fields[3].setText((minutes * 60 + seconds).toString())
                require(modesLoaded) { "请先成功读取设备模式，再保存设置" }
                require(fields.all { it.text.toString().isNotBlank() }) { "请填写全部参数，尤其是 B 模式编号" }
                val config = readConfig()
                val candidates = availableModes.associate { it.id to it.copy(parameters = it.parameters.toMap()) }
                validateTemplates(candidates, config.totalSeconds / 60)
                require(fields[8].text.toString().toInt() in 1..8 && fields[10].text.toString().toInt() in 1..8) { "模式编号须为1～8" }
                require(fields[8].text.toString().toInt()!=fields[10].text.toString().toInt()) { "A、B须使用不同模式编号" }
                require(listOf(7,9).all { fields[it].text.toString().toInt() in 1..activityController.maximumLevel }) { "初始强度须为1～${activityController.maximumLevel}档" }
                savedModes=candidates.filterKeys { it in listOf(fields[8].text.toString().toInt(),fields[10].text.toString().toInt()) }
                persistParameterTemplates()
                intensityPlan=null;currentParameterId=null;levelNotice="";levelNoticeUntil=0
                val newFalling=directionOptions.checkedRadioButtonId==falling.id
                if(newFalling!=fallingFeedback) { session=null;heartTrend.reset() }
                fallingFeedback=newFalling
                saveTiming()
                saved=true;dialog.dismiss();render()
            } catch(e:Exception) { errorText.text=e.message?.takeUnless { it.startsWith("For input") } ?: "请按参数范围填写有效数字";errorText.visibility=View.VISIBLE }
        }
        root.addView(actions,LinearLayout.LayoutParams(-1,-2).apply { topMargin=16.dp() })
        val scroll=ScrollView(requireContext()).apply { isFillViewport=false;addView(root) }
        dialog.setContentView(scroll)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        val width=(resources.displayMetrics.widthPixels*(if(page==2)0.78 else 0.86)).toInt().coerceAtMost((if(page==2)520 else 580).dp())
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        dialog.window?.setLayout(width,root.measuredHeight.coerceAtMost((resources.displayMetrics.heightPixels*0.86).toInt()))
        root.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        fun refresh(fromDevice: Boolean = true) {
            modesLoaded=false;reload.isEnabled=false
            modeSelectors.values.forEach { it.isEnabled=false }
            modeSummaries.values.forEach { it.text="参数待读取，当前摘要无效" }
            settingsPreview.text="正在读取，暂不可保存或开始闭环"
            errorText.text="正在读取设备已保存模式…";errorText.visibility=View.VISIBLE
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    check(!activityController.isLoopOwned) { "闭环占用中，不能重新读取来源参数" }
                    val (deviceState,readModes)=if(fromDevice || availableModes.isEmpty()) activityController.readLoopSetup()
                        else (activityController.status.value ?: error("设备状态未知")) to availableModes
                    val modes=readModes.sortedBy { it.id }
                    if(!dialog.isShowing)return@launch
                    require(modes.isNotEmpty()) { "设备没有可选模式" }
                    availableModes=modes.map { it.copy(parameters = it.parameters.toMap()) }
                    val aId=if(savedModes.isEmpty()) deviceState.modeId else fields[8].text.toString().toIntOrNull()
                    val (a,b)=LoopModeSelection.defaults(modes,aId,fields[10].text.toString().toIntOrNull())
                    fields[8].setText(a.id.toString());fields[10].setText(b.id.toString())
                    modeSelectors.forEach { (index,spinner) ->
                        spinner.onItemSelectedListener=null
                        spinner.adapter=modeAdapter(modes.map { "模式 ${it.id} · ${if(it.type==0) "Tonic" else "Burst"}" })
                        spinner.setSelection(modes.indexOfFirst { it.id==fields[index].text.toString().toInt() })
                        spinner.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                            override fun onNothingSelected(parent:AdapterView<*>?) {}
                            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                                fields[index].setText(modes[position].id.toString());updateSettingsPreview()
                            }
                        }
                        spinner.isEnabled=true
                    }
                    modesLoaded=true;errorText.visibility=View.GONE;updateSettingsPreview()
                } catch(e:Exception) {
                    if(dialog.isShowing) { errorText.text="读取失败：${e.message}。请连接设备后重新读取";errorText.visibility=View.VISIBLE }
                } finally { if(dialog.isShowing)reload.isEnabled=true }
            }
        }
        reload.setOnClickListener { refresh() }
        edit.setOnClickListener { dialog.dismiss();(requireActivity() as MainActivity).connectVNSDevice() }
        val levelWatcher=object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){ followLevelLabel.text="▣ 强度跟随 A（${fields[9].text}档）" }
            override fun afterTextChanged(s:android.text.Editable?){}
        }
        fields[9].addTextChangedListener(levelWatcher)
        val durationWatcher=object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                val minutes=bMinutes.text.toString().toIntOrNull()
                val seconds=bSeconds.text.toString().toIntOrNull()
                fields[3].setText(if(minutes != null && minutes in 0..1440 && seconds != null && seconds in 0..59) (minutes*60+seconds).toString() else "")
                if(dialog.isShowing)updateSettingsPreview()
            }
            override fun afterTextChanged(s:android.text.Editable?){}
        }
        val totalWatcher=object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){if(dialog.isShowing)updateSettingsPreview()}
            override fun afterTextChanged(s:android.text.Editable?){}
        }
        bMinutes.addTextChangedListener(durationWatcher);bSeconds.addTextChangedListener(durationWatcher)
        fields[11].addTextChangedListener(totalWatcher)
        dialog.setOnDismissListener {
            modeSelectors.values.forEach { it.onItemSelectedListener=null }
            bMinutes.removeTextChangedListener(durationWatcher);bSeconds.removeTextChangedListener(durationWatcher)
            fields[11].removeTextChangedListener(totalWatcher)
            fields[9].removeTextChangedListener(levelWatcher)
            fields[1].removeTextChangedListener(changeWatcher);fields[5].removeTextChangedListener(changeWatcher)
            if(!saved) { percentageFeedback=percentageSnapshot;fields.zip(snapshot).forEach { (field,value)->field.setText(value) } }
            updateFeedbackLabels()
        }
        if(page==0) refresh(fromDevice = true)
    }
    private fun updateSettingsPreview() {
        if(::followLevelLabel.isInitialized)followLevelLabel.text="▣ 强度跟随 A（${fields[9].text}档）"
        val selected=listOf(8,10).map { index -> availableModes.firstOrNull { it.id==fields[index].text.toString().toIntOrNull() } }
        selected.forEachIndexed { i,mode -> modeSummaries[if(i==0)8 else 10]?.text=mode?.let { modeDescription(it).substringBefore('\n') } ?: "参数待读取" }
        val a=selected[0];val b=selected[1]
        val warning=when {
            a==null || b==null -> "请先读取完整模式"
            LoopModeSelection.sameWaveform(a,b) -> "提醒：A/B波形相同；可通过不同目标档位设置强度差异"
            else -> ""
        }
        val duration=fields[3].text.toString().toIntOrNull()?.let(::durationLabel) ?: "待填写"
        settingsPreview.text="总运行 ${fields[11].text}分钟 · 每次使用 B参数 $duration，然后恢复 A参数\n"+
            "直接切换设备 A/B 模式，不写入模式参数；每次切换将总剩余时间向上取整到分钟同步至硬件，修改模式时长。"+
            if(warning.isEmpty()) "" else "\n$warning"
    }
    private fun durationLabel(seconds: Int): String = when {
        seconds < 60 -> "${seconds}秒"
        seconds % 60 == 0 -> "${seconds/60}分钟"
        else -> "${seconds/60}分${seconds%60}秒"
    }
    private fun modeAdapter(labels:List<String>)=object:ArrayAdapter<String>(requireContext(),android.R.layout.simple_spinner_item,labels) {
        private fun row(position:Int,dropdown:Boolean)=TextView(requireContext()).apply {
            text=getItem(position);textSize=14f
            setTextColor(android.graphics.Color.parseColor("#0F172A"))
            gravity=android.view.Gravity.CENTER_VERTICAL
            setPadding(10.dp(),6.dp(),10.dp(),6.dp())
            minHeight=if(dropdown)48.dp() else 36.dp()
            maxLines=2
            background=android.graphics.drawable.ColorDrawable(if(dropdown)android.graphics.Color.WHITE else android.graphics.Color.TRANSPARENT)
            if(android.os.Build.VERSION.SDK_INT>=29)isForceDarkAllowed=false
        }
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View=row(position,false)
        override fun getDropDownView(position:Int,convertView:View?,parent:ViewGroup):View=row(position,true)
    }
    private fun modeDescription(mode:com.example.platform.sj01.Sj01Mode):String {
        val p=mode.parameters
        fun n(key:String,scale:Double=1.0)=p[key]?.let {
            val value=it/scale
            if(value==value.toLong().toDouble())value.toLong().toString() else String.format(Locale.US,"%.2f",value).trimEnd('0').trimEnd('.')
        } ?: "未知"
        return "${if(mode.type==0) "Tonic" else "Burst"} · ${n("freq")} Hz · ${n("pw")} μs"+
            (if(mode.type==1) "\n簇频率 ${n("bfreq")} Hz · 每簇 ${n("bn")}周期" else "")+
            "\n开 ${n("on",1e6)}秒 / 关 ${n("off",1e6)}秒 · 来源疗程 ${mode.durationMinutes}分钟"+
            "" +
            (if(mode.flags and 1 !=0) " · SHAM" else "")
    }
    private fun deviceDescription(value: com.example.platform.sj01.Sj01Status?): String {
        val name = devices.device2Name.value?.takeIf { it.isNotBlank() } ?: "刺激设备"
        return if (value == null) "$name · 未连接 / 状态未知" else
            "$name · ${value.state.label}\n模式 ${value.modeId} · 实际 ${value.intensity} 档 · 剩余 ${value.remainingSeconds} 秒"
    }
    // Create an unattached view: each caller explicitly owns its parent/layout.
    private fun button(label: String, action: () -> Unit): Button = com.google.android.material.button.MaterialButton(requireContext()).apply {
        val primary = label.startsWith("开始") || label.startsWith("停止") || label.startsWith("连接")
        val color = when { label.startsWith("停止") -> "#BE123C"; label.startsWith("开始") -> "#0F766E"; label.startsWith("连接") -> "#2563EB"; else -> "#E8EEF8" }
        backgroundTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(android.graphics.Color.parseColor("#E2E8F0"), android.graphics.Color.parseColor(color)))
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(android.graphics.Color.parseColor("#64748B"), android.graphics.Color.parseColor(if (primary) "#FFFFFF" else "#1E40AF"))))
        cornerRadius = 10.dp(); textSize = 13f; isAllCaps = false
        minWidth=0;minimumWidth=0;minHeight=0;minimumHeight=0;insetTop=0;insetBottom=0
        setPadding(8.dp(),0,8.dp(),0)
        text = label; setOnClickListener { action() }
        when(label) {
            "窗口设置","触发规则","模式与规则","?" -> {
                cornerRadius=18.dp();textSize=12f
                backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                strokeWidth=1.dp();strokeColor=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#C2D7E5"))
                setTextColor(android.graphics.Color.parseColor("#3E6D8C"))
            }
            "−","＋" -> {
                cornerRadius=24.dp();textSize=23f
                val states=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf())
                backgroundTintList=android.content.res.ColorStateList(states,intArrayOf(android.graphics.Color.parseColor("#E2E8F0"),android.graphics.Color.parseColor("#1976B8")))
                setTextColor(android.content.res.ColorStateList(states,intArrayOf(android.graphics.Color.parseColor("#94A3B8"),android.graphics.Color.WHITE)))
            }
            "实验记录 ▴" -> { cornerRadius=18.dp();setPadding(16.dp(),0,16.dp(),0) }
        }
    }
    override fun onViewCreated(view: View, state: Bundle?) {
        initializeSettingsAfterFirstFrame(view)
        devices.device1Connected.observe(viewLifecycleOwner) { render() }
        devices.device2Connected.observe(viewLifecycleOwner) { render() }
        devices.device2Name.observe(viewLifecycleOwner) { device.text = deviceDescription(activityController.status.value) }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { while(isActive) { delay(1000); render() } }
                launch { model.liveWaveform.collect {
                    val points=it.toList();waveform.addDataList(points);enlargedWaveform?.addDataList(points)
                } }
                launch { model.repository.triggerFlow.collect { sample -> if (sample != null) {
                    session?.sample(sample)
                    syncTrendCollection()
                    latestTrendSample = sample
                    val metricAt=feedbackMetric.updatedAt(sample)
                    val now=SystemClock.elapsedRealtime()
                    val value=feedbackMetric.value(sample).takeIf {
                        feedbackMetric.displayIssue(sample)==null && now-sample.receivedAtMs in 0..1500 &&
                            now-metricAt in 0..(feedbackMetric.intervalSeconds*2000L+1500)
                    }
                    if(value!=null)lastGoodHeartRate=metricAt to value
                    if(session?.engine?.phase != HeartRateLoopPhase.BASELINE && session?.engine?.phase != HeartRateLoopPhase.PREPARING) {
                        if (value == null && sample.sourceQualityIssue?.contains("工频") == true) {
                            val preview = model.repository.filteredPreview
                            val at = sample.receivedAtMs
                            launch {
                                while (latestTrendSample === sample && preview.pending(at) &&
                                    SystemClock.elapsedRealtime()-at in 0..1000) delay(50)
                                if (latestTrendSample === sample && preview === model.repository.filteredPreview) {
                                    val ref = preview.value(feedbackMetric,at)?.takeIf { SystemClock.elapsedRealtime()-at in 0..1500 }
                                    heartTrend.add(at,ref,reference=ref!=null)
                                    render()
                                }
                            }
                        } else heartTrend.add(if(value!=null)metricAt else sample.receivedAtMs,value)
                    }
                    sample.rmssd?.let { lastRmssd = sample.receivedAtMs to it }
                    render()
                } } }
                launch {
                    activityController.heartbeat.collect {
                        heartbeatStatus.text = it.description().replace("SJ01", "刺激设备")
                        session?.annotate("HEARTBEAT ${it.description()}")
                    }
                }
                launch {
                    activityController.status.collect { value ->
                        device.text = deviceDescription(value)
                        val active = session
                        if (active != null && !active.closed) {
                            active.annotate("DEVICE_STATUS $value")
                            val phase = active.engine.phase
                            if (value == null) active.fault("刺激设备连接失效：${activityController.connectionIssue}")
                            else if (phase == HeartRateLoopPhase.QUALITY_PAUSED &&
                                (value.state != TherapyState.IDLE || value.intensity != 0))
                                active.fault("暂停期间设备未保持待机零档")
                            else if (stablePhase(phase)) {
                                val plan = intensityPlan ?: return@collect
                                val logicalId = currentParameterId ?: return@collect
                                val expectedMode = logicalId
                                if (value.state != TherapyState.RUNNING)
                                    active.fault(if(value.remainingSeconds==0) "设备疗程已到期，结束闭环，不自动续疗程" else "刺激已停止或暂停")
                                else if (value.modeId != expectedMode)
                                    active.hardwareModeChanged(value.modeId)
                                else if (value.intensity !in 0..activityController.maximumLevel)
                                    active.fault("设备回报档位超出已确认范围")
                                else if (value.intensity != plan.level(logicalId)) {
                                    confirmLevel(plan, logicalId, value.intensity)
                                    active.annotate("LEVEL_OBSERVED parameter=$logicalId slot=${value.modeId} level=${value.intensity}")
                                }
                            }
                        }
                        render()
                    }
                }
            }
        }
        updateFeedbackLabels()
        render()
    }
    private fun begin() {
        if(!settingsReady)return
        if (starting || session?.closed == false) return
        val config: HeartRateLoopConfig
        val level: Int
        try {
            require(savedModes.isNotEmpty()) { "请先读取设备模式并保存 A/B 模式设置" }
            require(fields[10].text.toString().trim().isNotEmpty()) { "请填写触发刺激 B 的模式编号" }
            config = readConfig()
            validateTemplates(savedModes, config.totalSeconds / 60)
            level = fields[9].text.toString().toInt()
            fields[7].setText(level.toString())
            require(level in 1..activityController.maximumLevel) { "请在 A/B 参数中设置非零初始强度（1～${activityController.maximumLevel}档）" }
            require(fields[9].text.toString().toInt() in 1..activityController.maximumLevel) { "初始强度须为1～${activityController.maximumLevel}档" }
            require(fields[8].text.toString().toInt() in 1..8 && fields[10].text.toString().toInt() in 1..8) { "模式编号必须为 1～8" }
            require(fields[8].text.toString().toInt() != fields[10].text.toString().toInt()) { "请为 A、B 选择不同的模式编号" }
        } catch (error: Exception) { showError("配置无效：${error.message}"); return }
        starting = true; render()
        startup = viewLifecycleOwner.lifecycleScope.launch {
            val controller = activityController
            val main=requireActivity() as MainActivity
            var acquired: TvnsController.LoopLease? = null
            try {
                val baseId = fields[8].text.toString().toInt()
                val baseLevel = fields[9].text.toString().toInt()
                val triggerId = fields[10].text.toString().toInt()
                val liveModes = controller.readLoopSetup().second.associateBy { it.id }
                listOf(baseId, triggerId).forEach { id ->
                    check(liveModes[id]?.let { live -> savedModes[id]?.let { saved -> LoopModeSelection.sameWaveform(live, saved) } } == true) { "设备模式已变化，请打开 A/B 设置重新读取并保存" }
                }
                // Confirm the saved selection still matches the device before starting.
                val templates = savedModes
                val baseMode = templates.getValue(baseId)
                val triggerMode = templates.getValue(triggerId)
                val deviceLease = controller.acquireLoop().copy(modeId = baseId)
                acquired = deviceLease
                main.beginClosedLoopRecording()
                condition="UNMARKED"
                comparisonInfo.text="等待 A 模式确认后开始对照"
                val auditRepo=model.repository
                model.repository.switchMode(AppMode.HEART_RATE_TRIGGER)
                model.repository.clearData()
                val descriptions = "A=$baseMode; level=$baseLevel; B=$triggerMode; level=$level; baseline=under_A"
                val recording = HeartRateLoopRecorder(requireContext(), config, descriptions, level)
                recorder = recording; lastFile = recording.file; lease = deviceLease
                val plan = LoopIntensityPlan(baseId, baseLevel, triggerId, level, followCurrent = true)
                intensityPlan = plan
                currentParameterId = null
                levelNotice="";levelNoticeUntil=0
                recentEvents.clear()
                triggerHistory.clear(); heartTrend.reset(); lastRmssd = null; latestTrendSample = null; lastGoodHeartRate = null
                modeInfo.text = "直接切换；A模式 $baseId · $baseLevel 档；B模式 $triggerId · $level 档。基线使用A参数。"
                val endpoint = object : HeartRateLoopEndpoint {
                    private fun observeBeforeSwitch(state: com.example.platform.sj01.Sj01Status) {
                        if (session?.engine?.resuming == true)
                            check(state.state == TherapyState.IDLE && state.intensity == 0) { "继续前设备未处于待机零档" }
                        if (state.state == TherapyState.RUNNING && currentParameterId != null) {
                            check(state.modeId == currentParameterId) { "设备当前模式与闭环记录不一致" }
                            val logicalId = currentParameterId!!
                            require(state.intensity in 0..controller.maximumLevel) { "设备回报档位无效" }
                            if (state.intensity != plan.level(logicalId)) {
                                confirmLevel(plan, logicalId, state.intensity)
                                session?.annotate("LEVEL_BEFORE_UPDATE parameter=$logicalId slot=${state.modeId} level=${state.intensity}")
                            }
                        }
                    }
                    override suspend fun baseConfirmed() {
                        val resumeEngine = session?.engine?.takeIf { it.resuming }
                        controller.switchLoopModeConfirmed(deviceLease, baseId, plan.level(baseId), ::observeBeforeSwitch,
                            beforeOutput = {
                                if (resumeEngine != null) check(resumeEngine.resuming &&
                                    resumeEngine.recoveryFresh(SystemClock.elapsedRealtime())) { "恢复时反馈已过期" }
                            },
                            trace = { session?.annotate(it) },
                            remainingSeconds = { session?.engine?.remainingSeconds(SystemClock.elapsedRealtime()) ?: config.totalSeconds.toLong() }) { plan.level(baseId) }
                        currentParameterId = baseId
                        if (session?.engine?.phase == HeartRateLoopPhase.PREPARING || (resumeEngine != null && resumeEngine.baseline == null))
                            model.repository.clearData()
                    }
                    override suspend fun startConfirmed() {
                        controller.switchLoopModeConfirmed(deviceLease, triggerId, plan.level(triggerId), ::observeBeforeSwitch,
                            trace = { session?.annotate(it) },
                            remainingSeconds = { session?.engine?.remainingSeconds(SystemClock.elapsedRealtime()) ?: config.totalSeconds.toLong() }) { plan.level(triggerId) }
                        currentParameterId = triggerId
                    }
                    override fun cancelPendingStart() = controller.cancelLoopStart(deviceLease)
                    override suspend fun stopConfirmed() {
                        try {
                            controller.stopLoopConfirmed(deviceLease)
                        } catch (error: Exception) {
                            context?.let { Toast.makeText(it, "停止未确认，请使用设备停止键：${error.message}", Toast.LENGTH_LONG).show() }
                            throw error
                        }
                    }
                    override fun release() {
                        auditRepo.stopAudit()
                        controller.releaseLoop(deviceLease)
                        recording.close()
                        main.endClosedLoopRecording("CLOSED_LOOP_FINISHED")
                        if (lease === deviceLease) lease = null
                    }
                }
                session = HeartRateLoopSession(HeartRateLoop(config, model.repository::timeoutDetail), endpoint, controlScope,
                    SystemClock::elapsedRealtime, { event, sample, engine ->
                        if ((event.startsWith("PHASE_CHANGE") || event=="SESSION_START") &&
                            !stablePhase(engine.phase)) {
                            switchRevision++
                            if (this@HeartRateLoopFragment.view != null) {
                                decreaseButton.isEnabled=false
                                increaseButton.isEnabled=false
                            }
                        }
                        if(event=="BASE_A_ACK" && engine.phase==HeartRateLoopPhase.BASELINE) {
                            val timing=FeedbackMetric.values().joinToString(";") { "${it.name}_window_s=${it.warmupSeconds};${it.name}_update_s=${it.intervalSeconds}" }
                            val shadow = ParallelShadow(config,SystemClock.elapsedRealtime())
                            val rules = shadow.profiles.values.joinToString(";") {
                                "${it.metric}_rule=${it.falling}/${it.percentageChange}/${it.riseBpm}/${it.recoveryBpm}"
                            }
                            main.recordClosedLoopEvent("SHADOW_CONFIG","SIMULATED",
                                "simulation_only=true;metric=${config.metric};falling=${config.falling};percent=${config.percentageChange};delta=${config.riseBpm};votes=${config.sustainSeconds};baseline_s=${config.baselineSeconds};B_s=${config.stimulationSeconds};cooldown_s=${config.cooldownSeconds};recovery_delta=${config.recoveryBpm};recovery_s=${config.recoverySeconds};$timing;scheme=D;$rules")
                            auditRepo.startAudit(shadow) { batch ->
                                batch.reports.values.forEach { report ->
                                main.recordClosedLoopEvent(report.event,"SIMULATED",report.details+";condition=$condition")
                                }
                                comparisonInfo.text=batch.message
                            }
                        }
                        if(event=="SESSION_END") auditRepo.stopAudit()
                        val ackLevel = when(event) {
                            "START_ACK" -> plan.level(triggerId)
                            "BASE_A_ACK" -> plan.level(baseId)
                            else -> null
                        }
                        val recordedEvent = if (ackLevel == null) event else
                            "$event target_level=$ackLevel,zero_output=${ackLevel == 0},waveform_verified=false"
                        recording.write(recordedEvent, sample, engine)
                        val value=sample?.let { engine.config.metric.value(it) }
                        val ref=engine.baseline
                        val delta=if(value!=null && ref!=null)value-ref else null
                        val pct=if(delta!=null && ref!=null && ref>0)delta/ref*100 else null
                        val metricAge=sample?.let { SystemClock.elapsedRealtime()-engine.config.metric.updatedAt(it) }
                        val validMetric=sample!=null && value!=null && engine.config.metric.controlIssue(sample)==null &&
                            SystemClock.elapsedRealtime()-sample.receivedAtMs in 0..1500 &&
                            metricAge!=null && metricAge in 0..(engine.config.metricIntervalSeconds*2000L+1500)
                        val details="event=$recordedEvent;formal_trigger_count=${engine.triggerCount};formal_ack_count=${engine.successfulTriggers};metric=${engine.config.metric.label};value=$value;baseline=$ref;delta=$delta;change_percent=$pct;threshold=${engine.triggerThreshold};change_mode=${if(engine.config.percentageChange)"percent" else "absolute"};A_mode=$baseId;A_parameters=${baseMode.parameters};B_mode=$triggerId;B_parameters=${triggerMode.parameters};level=${currentParameterId?.let { plan.level(it) } ?: baseLevel};phase=${engine.phase};physical_output_verified=false;metric_valid=$validMetric;metric_age_ms=$metricAge;packet_elapsed_ms=${sample?.receivedAtMs};published_elapsed_ms=${sample?.publishedAtMs};consumer_elapsed_ms=${SystemClock.elapsedRealtime()};quality=${sample?.qualityIssue};heart_rate=${sample?.heartRate};rmssd=${sample?.rmssd};nuHF=${sample?.nuHf};LF_HF=${sample?.lfHf};mains_recovered=${sample?.recoveredMains};source_quality=${sample?.sourceQualityIssue};display_quality_hr=${sample?.let { FeedbackMetric.HEART_RATE.displayIssue(it) }};display_quality_rmssd=${sample?.let { FeedbackMetric.RMSSD.displayIssue(it) }};display_quality_nuHF=${sample?.let { FeedbackMetric.NUHF.displayIssue(it) }};display_quality_LF_HF=${sample?.let { FeedbackMetric.LF_HF.displayIssue(it) }}"
                        val type=when {
                            event=="ECG_FEATURE" -> "METRIC_REALTIME"
                            event.startsWith("PHASE_CHANGE") && engine.phase==HeartRateLoopPhase.ARMED -> if(event.contains("BASELINE")) "METRIC_BASELINE" else "RECOVERY"
                            event=="TRIGGER_DECISION" -> "TRIGGER_SWITCH"
                            event=="START_ACK" || event=="BASE_A_ACK" -> "STIM_START"
                            event.startsWith("LEVEL_") -> "MANUAL_LEVEL"
                            else -> event.substringBefore(' ')
                        }
                        main.recordClosedLoopEvent(type,if(event.endsWith("ACK"))"CONFIRMED" else "OBSERVED",details)
                        if(event=="SESSION_END") {
                            val summary=FeedbackMetric.values().joinToString(";") { metric ->
                                "${metric.label}=${model.repository.metricQualitySummary(metric,SystemClock.elapsedRealtime()).replace('\n','|')}"
                            }
                            main.recordClosedLoopEvent("SIGNAL_QUALITY_SUMMARY","DISPLAY_ASSESSMENT",summary)
                        }
                        if(event=="ECG_FEATURE" && engine.phase==HeartRateLoopPhase.ARMED && validMetric && value!=null && engine.isBeyond(value,engine.config.riseBpm))
                            main.recordClosedLoopEvent("OVER_THRESHOLD","OBSERVED",details)
                        val label = when (event) {
                            "TRIGGER_DECISION" -> "第${engine.triggerCount}次 · ${feedbackMetric.label} ${sample?.let { feedbackMetric.value(it) }?.let { String.format(Locale.US,"%.1f",it) } ?: "--"} · 触发请求"
                            "START_ACK" -> "第${engine.triggerCount}次 · " + if(ackLevel == 0) "B参数已更新·0档无输出" else "B参数已回读·目标${ackLevel}档(输出待验证)"
                            "BASE_A_ACK" -> if(engine.triggerCount > 0) "第${engine.triggerCount}次 · A参数已回读" else "A参数已回读"
                            "TOTAL_DURATION_REACHED" -> "总运行时长到达 · 请求停止"
                            "QUALITY_RESUME_REQUEST" -> "已手动确认继续，恢复 A 模式"
                            "STOP_ACK" -> if (engine.phase==HeartRateLoopPhase.QUALITY_PAUSED)
                                "刺激已停止，实验暂停 · ${engine.pauseReason}" else LoopStopPresentation.message(engine)
                            else -> if(event.startsWith("FAULT")) event.replace("FAULT", "异常") else null
                        }
                        if(label != null) {
                            if(event=="STOP_ACK")context?.let { Toast.makeText(it,label,Toast.LENGTH_LONG).show() }
                            val time = java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date())
                            triggerHistory.addLast("$time  $label")
                            while(triggerHistory.size > 8) triggerHistory.removeFirst()
                        }
                        if (event != "ECG_FEATURE" && !event.startsWith("DEVICE_STATUS")) {
                            recentEvents.addLast(event)
                            while (recentEvents.size > 12) recentEvents.removeFirst()
                        }
                    }, ::render)
                session!!.start()
                val current = session!!
                controlScope.launch {
                    while (!current.closed) {
                        delay(100)
                        val frame = model.repository.triggerFlow.value
                        if (frame != null && frame.publishedAtMs > 0 &&
                            SystemClock.elapsedRealtime()-frame.receivedAtMs in 0..1500 &&
                            current.engine.isContinuousFrame(frame.receivedAtMs)) {
                            current.sample(frame)
                        }
                        current.tick()
                    }
                    if (this@HeartRateLoopFragment.view == null) controlScope.cancel()
                }
            } catch (error: Exception) {
                acquired?.let { controller.releaseLoop(it) }
                main.endClosedLoopRecording("START_FAILED")
                if (error !is CancellationException) showError("无法开始闭环：${error.message}")
            } finally { starting = false; render() }
        }
    }
    private fun stablePhase(phase: HeartRateLoopPhase) = phase in setOf(
        HeartRateLoopPhase.BASELINE, HeartRateLoopPhase.ARMED, HeartRateLoopPhase.STIMULATING,
        HeartRateLoopPhase.COOLDOWN, HeartRateLoopPhase.RECOVERY)

    private fun validateTemplates(templates: Map<Int, com.example.platform.sj01.Sj01Mode>, durationMinutes: Int) {
        val a = templates[fields[8].text.toString().toIntOrNull()] ?: error("请读取 A 来源模式参数")
        val b = templates[fields[10].text.toString().toIntOrNull()] ?: error("请读取 B 来源模式参数")
        require(durationMinutes in 1..99) { "同步硬件倒计时要求闭环总时长为1～99分钟" }
        require(a.id != b.id) { "直接模式切换需选择两个不同设备模式" }
        listOf(a, b).forEach { com.example.platform.sj01.Sj01ModeValidation.validate(it.parameters, it.durationMinutes) }
    }
    private fun persistParameterTemplates() {
        val root=org.json.JSONObject()
        root.put("percentageChange",percentageFeedback)
        root.put("falling",fallingFeedback)
        root.put("fields",org.json.JSONArray(fields.map { it.text.toString() }))
        root.put("templates",org.json.JSONArray().apply {
            savedModes.values.forEach { mode -> put(org.json.JSONObject().apply {
                put("id",mode.id);put("type",mode.type);put("flags",mode.flags);put("duration",mode.durationMinutes)
                put("parameters",org.json.JSONObject(mode.parameters))
            }) }
        })
        requireContext().getSharedPreferences("heart_rate_parameter_templates",android.content.Context.MODE_PRIVATE)
            .edit().putString("saved",root.toString()).apply()
    }
    private fun restoreParameterTemplates(text: String?) {
        if(text==null)return
        runCatching {
            val root=org.json.JSONObject(text);percentageFeedback=root.optBoolean("percentageChange",false);fallingFeedback=root.optBoolean("falling",false);val values=root.getJSONArray("fields")
            require(values.length()==fields.size)
            val modes=root.getJSONArray("templates")
            val templates=(0 until modes.length()).map { index ->
                val item=modes.getJSONObject(index);val p=item.getJSONObject("parameters")
                com.example.platform.sj01.Sj01Mode(item.getInt("id"),item.getInt("type"),item.getInt("flags"),item.getInt("duration"),
                    p.keys().asSequence().associateWith { p.getDouble(it) })
            }.associateBy { it.id }
            require(templates.size in 0..2)
            val minutes=values.getString(11).toInt();require(minutes in 1..99)
            templates.values.forEach { com.example.platform.sj01.Sj01ModeValidation.validate(it.parameters,minutes) }
            fields.forEachIndexed { index,field -> field.setText(values.getString(index)) }
            savedModes=templates;availableModes=templates.values.toList()
            updateSettingsPreview()
        }.onFailure { android.util.Log.w("HeartRateLoop","Stored parameter templates ignored",it) }
    }

    private fun readConfig(): HeartRateLoopConfig {
        val minutes = fields[11].text.toString().toIntOrNull()
        require(minutes != null && minutes in 1..99) { "总运行时长须为1～99分钟" }
        val bDuration=fields[3].text.toString().toIntOrNull()
        require(bDuration != null && bDuration in 1..minutes*60) { "每次 B 持续须大于0，且不超过闭环总时长" }
        return HeartRateLoopConfig(fields[0].text.toString().toInt(), fields[1].text.toString().toDouble(),
            fields[2].text.toString().toInt(), fields[3].text.toString().toInt(),
            fields[4].text.toString().toInt(), fields[5].text.toString().toDouble(), fields[6].text.toString().toInt(),
            continuousBase = true, windowVoting = true, qualityGraceSeconds = 10, totalSeconds = minutes * 60, metric = feedbackMetric, falling = fallingFeedback, initialWindowBaseline = true, percentageChange = percentageFeedback)
    }

    private fun adjustLevel(delta: Int) {
        val active = session ?: return
        val owned = lease ?: return
        val plan = intensityPlan ?: return
        val state = activityController.status.value ?: return
        fun levelAllowed() = delta <= 0 ||
            active.latestSample?.disturbanceWarning(active.engine.config.metricWindowSeconds) == null
        if (!levelAllowed()) return
        if (active.closed || adjustingLevel || !stablePhase(active.engine.phase)) return
        val logicalId = currentParameterId ?: return
        if (state.modeId != logicalId || state.state != TherapyState.RUNNING) return
        val revision = switchRevision
        val target = state.intensity + delta
        if (target < 0) return
        if (target > activityController.maximumLevel) return
        adjustingLevel = true; render()
        controlScope.launch {
            try {
                active.annotate("LEVEL_REQUEST parameter=$logicalId slot=$logicalId level=$target")
                val applied = activityController.adjustLoopIntensityConfirmed(owned, logicalId, target,
                    canAdjust = {
                        session === active && lease === owned && !active.closed &&
                            switchRevision == revision && stablePhase(active.engine.phase) && levelAllowed() &&
                            currentParameterId == logicalId
                    }) { confirmLevel(plan, logicalId, target) }
                if (applied) active.annotate("LEVEL_ACK parameter=$logicalId slot=$logicalId level=$target")
                else active.annotate("LEVEL_CANCELLED phase=${active.engine.phase} parameter=$logicalId")
            } catch (error: Exception) {
                if (!active.closed && stablePhase(active.engine.phase)) active.fault("调档未确认：${error.message}")
            } finally { adjustingLevel = false; render() }
        }
    }
    private fun confirmLevel(plan: LoopIntensityPlan, modeId: Int, value: Int) {
        val change=plan.confirmed(modeId,value) ?: return
        levelNotice=change.message
        levelNoticeUntil=SystemClock.elapsedRealtime()+8000
        val time=java.text.SimpleDateFormat("HH:mm:ss",Locale.US).format(java.util.Date())
        triggerHistory.addLast("$time  ${change.message}")
        while(triggerHistory.size>8)triggerHistory.removeFirst()
        session?.annotate("LEVEL_PLAN A=${change.baseLevel} B=${change.triggerLevel} reduction=${change.reduction}")
        // The inline level notice always shows the latest readback, without queued toasts.
    }
    private fun syncTrendCollection() {
        val generation=model.repository.liveDataGeneration
        if(trendDataGeneration!=generation) {
            trendDataGeneration=generation;lastGoodHeartRate=null;latestTrendSample=null;lastRmssd=null
            heartTrend.reset()
        }
    }
    private fun render() {
        if (view == null || !::summary.isInitialized || !settingsReady) return
        syncTrendCollection()
        val active = session
        val engine = active?.engine
        val busy = starting || active?.closed == false
        val now=SystemClock.elapsedRealtime()
        val sample=latestTrendSample
        val reference = sample?.takeIf { it.sourceQualityIssue?.contains("工频")==true && now-it.receivedAtMs in 0..1500 }
            ?.let { model.repository.filteredPreview.value(feedbackMetric,it.receivedAtMs) }
        val notice=levelNotice.takeIf { now<levelNoticeUntil }
        val plan=intensityPlan
        val switchingId=when(engine?.phase) {
            HeartRateLoopPhase.PREPARING,HeartRateLoopPhase.RETURNING -> plan?.baseId
            HeartRateLoopPhase.STARTING -> plan?.triggerId
            else -> null
        }
        val paused=engine?.phase==HeartRateLoopPhase.QUALITY_PAUSED
        val resumeReady=paused && engine?.canContinue(now)==true
        val countdown=engine?.feedbackCountdown(now)
        val token=listOf(countdown,resumeReady,starting,active?.closed,engine?.phase,engine?.baseline,engine?.detail,
            engine?.triggerCount,engine?.successfulTriggers,engine?.sustainedSeconds,engine?.baselineProgressSeconds,
            if(busy)engine?.remainingSeconds(now) else null,
            if(busy)engine?.let { ((it.deadlineMs-now).coerceAtLeast(0)+999)/1000 } else null,
            devices.device1Connected.value,devices.device2Connected.value,activityController.status.value,
            (requireActivity() as MainActivity).isWristbandCollecting(),savedModes,fields.map { it.text.toString() },
            adjustingLevel,currentParameterId,notice,engine?.stopConfirmed,engine?.stopReason,plan?.let { it.level(it.baseId) },plan?.let { it.level(it.triggerId) },
            reference,sample?.sequence,sample?.receivedAtMs?.let { now-it in 0..1500 },
            lastGoodHeartRate?.first?.let { (now-it)/1000 },recentEvents.lastOrNull(),heartbeatStatus.text.toString())
        if(token==lastRenderToken) { heartTrend.invalidate();return }
        lastRenderToken=token
        val terminal=engine?.phase in setOf(HeartRateLoopPhase.STOPPED,HeartRateLoopPhase.ERROR)
        stopBanner.visibility=if(terminal)View.VISIBLE else View.GONE
        if(terminal && engine!=null) {
            stopBanner.text=LoopStopPresentation.message(engine)
            val confirmed=engine.stopConfirmed
            stopBanner.background=panelBackground(if(!confirmed)"#FFF1F2" else if(engine.phase==HeartRateLoopPhase.ERROR)"#FFFBEB" else "#F0FDFA", "#E2E8F0")
            stopBanner.setTextColor(android.graphics.Color.parseColor(if(!confirmed)"#BE123C" else if(engine.phase==HeartRateLoopPhase.ERROR)"#92400E" else "#0F766E"))
        }
        fields.forEach { it.isEnabled = !busy }
        if(feedbackMetric!=FeedbackMetric.HEART_RATE)fields[0].isEnabled=false
        settingsLayout.visibility = if (busy) View.GONE else View.VISIBLE
        val state = activityController.status.value
        val wristReady=devices.device1Connected.value==true
        val stimReady=devices.device2Connected.value==true && state!=null
        val configured=savedModes.isNotEmpty() && fields[8].text.toString().toIntOrNull() in savedModes.keys &&
            fields[10].text.toString().toIntOrNull() in savedModes.keys
        val levelsReady=fields[9].text.toString().toIntOrNull() in 1..activityController.maximumLevel
        val idle=state?.state==TherapyState.IDLE
        val collecting=(requireActivity() as MainActivity).isWristbandCollecting()
        configureButton.isEnabled = !busy
        configureButton.text=when { !wristReady -> "连接腕表"; !stimReady -> "连接刺激器"; else -> "设备管理" }
        setupAccent(configureButton,!wristReady || !stimReady)
        settingsButton.isEnabled=!busy && stimReady && idle
        settingsButton.text="A/B 参数"
        setupAccent(settingsButton,wristReady && stimReady && idle && (!configured || !levelsReady))
        startButton.isEnabled = if (paused) resumeReady && wristReady && collecting && stimReady && idle && state?.intensity==0
            else !busy && wristReady && stimReady && configured && levelsReady && idle
        startButton.text=if(paused) "确认继续" else if(starting) "准备中…" else "开始闭环"
        stopButton.isEnabled=busy || devices.device2Connected.value==true || state!=null || engine?.phase==HeartRateLoopPhase.ERROR
        device.text="腕表：${if(collecting) "采集中" else if(wristReady) "已连接" else "未连接"}  ·  刺激器：${if(stimReady) state!!.state.label else "未连接"}"
        val instruction=when {
            engine?.phase==HeartRateLoopPhase.ERROR && !engine.stopConfirmed -> "请先确认刺激器已停止，再检查设备。"
            engine?.phase==HeartRateLoopPhase.ERROR && engine.stopConfirmed -> LoopStopPresentation.guidance(engine) ?: "请查看结束原因，排除问题后重新开始。"
            engine?.phase==HeartRateLoopPhase.ERROR && (!stimReady || !idle) -> "请确认刺激器已停止，再重新连接设备"
            !wristReady -> if(stimReady) "请连接腕表" else "第一步：连接腕表，再连接刺激器"
            !stimReady -> "请继续连接刺激器"
            !idle -> "请先点击停止，结束设备已有刺激"
            !configured -> "第二步：设置 A / B 参数与触发条件"
            !levelsReady -> "请在 A/B 参数中设置非零初始强度"
            else -> "准备就绪，点击开始后自动运行 A"
        }
        val disturbance=active?.latestSample?.disturbanceWarning(feedbackMetric.warmupSeconds)
        val operationHint=when {
            busy && switchingId!=null -> "正在切换至 ${if(switchingId==plan?.baseId) "A" else "B"} 模式，等待设备状态确认"
            busy && engine?.phase==HeartRateLoopPhase.STOPPING -> "正在停止，等待设备确认；设备回读前不视为已停止"
            busy && countdown!=null && !paused -> "${engine.detail} · 仍无有效反馈将在${countdown}秒后停刺激并保留实验"
            busy && disturbance!=null && !paused -> "$disturbance · App 暂停加档"
            busy && notice!=null -> notice
            busy && state?.intensity==0 -> "当前0档无输出 · 闭环继续，可点击＋调高"
            busy -> null
            else -> instruction
        }
        startReason.text = when {
            paused && (!stimReady || !idle || state?.intensity!=0) -> "等待刺激器待机零档确认"
            paused && (!wristReady || !collecting) -> "等待腕表恢复采集"
            paused && resumeReady -> "信号已恢复 · 确认后从 A 模式 ${plan?.level(plan.baseId)} 档继续"
            paused -> "刺激已停止 · ${engine?.detail}"
            starting -> "准备中，请等待"
            busy -> "实验运行中，请先停止后重新开始"
            else -> instruction
        }
        modeInfo.text=operationHint ?: ""
        modeInfo.visibility=if(operationHint==null || !busy) View.GONE else View.VISIBLE
        val hintColor=if(engine?.phase==HeartRateLoopPhase.ERROR || (busy && notice!=null)) "#B45309" else if(startButton.isEnabled) "#0F766E" else "#475569"
        modeInfo.setTextColor(android.graphics.Color.parseColor(hintColor))
        startReason.setTextColor(android.graphics.Color.parseColor(hintColor))
        val adjustable = active != null && !active.closed && stablePhase(active.engine.phase) &&
            !adjustingLevel && state?.state == TherapyState.RUNNING && state.modeId == currentParameterId
        decreaseButton.isEnabled = adjustable && (state?.intensity ?: 0)>0
        decreaseButton.text="−"
        increaseButton.isEnabled = adjustable && disturbance==null && (state?.intensity ?: 0) < activityController.maximumLevel
        intensityInfo.text=when {
            busy && switchingId!=null -> "模式切换中 · 暂停调档"
            adjustingLevel -> "调档中 · 实际 ${state?.intensity ?: "--"} 档"
            else -> "强度 ${state?.intensity ?: "--"} 档"
        }
        fun modeCard(target: TextView, name: String, idIndex: Int, levelIndex: Int) {
            val id = plan?.let { if(idIndex == 8) it.baseId else it.triggerId }
                ?: fields[idIndex].text.toString().toIntOrNull()
            val mode = savedModes[id]
            val level = if (plan != null && id != null) plan.level(id) else fields[levelIndex].text.toString().toIntOrNull()
            val running = busy && switchingId==null && engine?.phase!=HeartRateLoopPhase.STOPPING &&
                state?.state == TherapyState.RUNNING && currentParameterId == id
            val label=when { busy && switchingId!=null && switchingId==id -> "参数更新中"; running -> if(state?.intensity==0) "运行中·零输出" else "参数已回读"; state!=null && currentParameterId==id && state.state==TherapyState.PAUSED -> "已暂停"; active?.closed==true && plan!=null -> "本次已结束"; else -> "待运行" }
            target.text = if(mode==null) "${name}\n尚未设置" else
                "${name} · $label\n"+
                "${if(mode.type==0) "Tonic" else "Burst"} ${mode.parameters["freq"]?.toInt() ?: "--"} Hz · ${if(plan==null) "初始" else "目标"}$level 档"+
                if(idIndex==10) " · ${durationLabel(fields[3].text.toString().toIntOrNull() ?: 0)}" else ""
            target.setPadding(8.dp(), 5.dp(), 8.dp(), 5.dp())
            target.background = panelBackground(if(running) "#EFF6FF" else "#F1F5F9", if(running) "#2563EB" else "#E2E8F0")
            target.setTextColor(android.graphics.Color.parseColor(if(running) "#1D4ED8" else "#64748B"))
        }
        modeCard(modeA, "A基础参数", 8, 9); modeCard(modeB, "B触发参数", 10, 7)
        triggerRecords.text = if(triggerHistory.isEmpty()) "暂无触发记录" else triggerHistory.joinToString("\n")
        fun format(value: Double?) = value?.let { String.format(Locale.US, "%.1f", it) } ?: "--"
        val display = HeartRateThresholdPresentation.present(engine, sample, now, lastGoodHeartRate, feedbackMetric)
        heartTrend.intervalSeconds=feedbackMetric.intervalSeconds
        heartTrend.hasCurrentValue=reference!=null || !display.updating
        heartTrend.unavailableReason=when {
            sample==null || now-sample.receivedAtMs !in 0..1500 -> "等待采集数据"
            feedbackMetric.displayIssue(sample)!=null -> "数据质控未通过，等待有效${feedbackMetric.label}"
            else -> "等待有效${feedbackMetric.label}结果"
        }
        val baselineProgress=display.baselineProgress.takeIf { busy }
        val windowSeconds=model.repository.liveWindowSeconds
        val warming=baselineProgress?.paused==true && windowSeconds < feedbackMetric.warmupSeconds
        val baselineReason=when {
            disturbance!=null -> disturbance
            warming -> "正在建立计算窗口：${windowSeconds}/${feedbackMetric.warmupSeconds}秒；取得首个合格${feedbackMetric.label}窗口后直接建立基线，无需额外等待"
            sample==null || now-sample.receivedAtMs !in 0..1500 -> "等待腕表新数据，请检查连接与采集状态"
            feedbackMetric.controlIssue(sample)!=null -> "基线暂停 · ${feedbackMetric.controlIssue(sample)}"
            feedbackMetric==FeedbackMetric.RMSSD && sample.rmssdStatus!=null -> "${sample.rmssdStatus}；满足条件后自动继续累计"
            else -> "等待有效${feedbackMetric.label}计算结果，合格后自动继续累计"
        }
        baselineHint.visibility=if(baselineProgress==null) View.GONE else View.VISIBLE
        baselineBar.visibility=baselineHint.visibility
        baselineProgress?.let {
            baselineHint.text="${if(warming) "准备基线窗口（无需额外累计）" else if(it.paused) "等待有效数据，基线暂停累计" else "基线采集中"} · 已完成 ${it.completedSeconds}/${it.totalSeconds} 秒 · 还需 ${it.remainingSeconds} 秒"
            if (disturbance!=null) baselineHint.text="基线暂停 · $disturbance"
            baselineHint.setTextColor(android.graphics.Color.parseColor(if(it.paused) "#B45309" else "#2563EB"))
            baselineBar.max=it.totalSeconds;baselineBar.progress=it.completedSeconds
        }
        if (reference!=null) showMetric(thresholdInfo,"${feedbackMetric.label}参考",format(reference),"#92400E")
        else showMetric(thresholdInfo,display.historyAgeSeconds?.let { "${feedbackMetric.label}（${it}秒前）" } ?: "当前${feedbackMetric.label}",format(display.heartRate),if(display.historyAgeSeconds!=null)"#94A3B8" else "#2563EB")
        showMetric(thresholdValue,"触发阈值",format(display.threshold),"#DC2626")
        heartTrend.threshold = display.threshold
        heartTrend.falling = fallingFeedback
        feedbackTiming.text="${if(fallingFeedback) "降低" else "升高"}触发 · 约${feedbackMetric.warmupSeconds}秒后出现，每${feedbackMetric.intervalSeconds}秒更新"
        val bandStage = when {
            busy && LoopTrendBandPolicy.triggerRunning(engine?.phase, intensityPlan?.triggerId,
                currentParameterId, state?.modeId, state?.state == TherapyState.RUNNING) -> HeartRateTrendView.Stage.STIMULATING
            busy && engine?.phase == HeartRateLoopPhase.STARTING -> HeartRateTrendView.Stage.CONFIRMING
            busy && engine?.phase == HeartRateLoopPhase.ARMED && engine.sustainedSeconds > 0 &&
                sample?.let(feedbackMetric::controlIssue) == null && sample?.receivedAtMs?.let { now-it in 0..1500 } == true &&
                sample?.let { feedbackMetric.value(it) }?.let { engine.isBeyond(it, engine.config.riseBpm) } == true -> HeartRateTrendView.Stage.CONFIRMING
            else -> null
        }
        heartTrend.setStage(now, bandStage)
        heartTrend.status = if(baselineProgress!=null) {
            if(baselineProgress.paused) baselineReason else "保持静息，完成后自动进入触发监测"
        } else if(busy) {
            if(reference!=null && engine?.phase == HeartRateLoopPhase.ARMED) "滤波参考 · 暂停新触发"
            else if(engine?.phase == HeartRateLoopPhase.STIMULATING && plan?.let { it.level(it.triggerId) } == 0)
                "B参数已更新·0档无输出" else display.status
        } else when {
            engine?.phase==HeartRateLoopPhase.ERROR && (!stimReady || !idle) -> "请检查刺激设备是否已停止"
            !wristReady -> "请先连接腕表"
            !collecting -> "开始后显示${feedbackMetric.label}趋势"
            else -> "仅采集 · 开始闭环后采集基线"
        }
        heartTrend.preparing = baselineProgress!=null
        heartTrend.preparationLabel=if(baselineProgress!=null) {
            val total=if(engine?.config?.initialWindowBaseline==true && feedbackMetric!=FeedbackMetric.HEART_RATE)feedbackMetric.warmupSeconds else baselineProgress.totalSeconds
            val done=if(warming)windowSeconds else baselineProgress.completedSeconds
            if (disturbance!=null) disturbance
            else if(warming || !baselineProgress.paused) "准备基线 ${done.coerceAtMost(total)}/${total}s" else "等待有效数据"
        } else ""
        heartTrend.statusColor = android.graphics.Color.parseColor(if(busy) display.accent else "#475569")
        heartTrend.invalidate()
        summary.textSize = 12f
        if (engine == null) {
            summary.text = if(collecting) "仅采集 · 未开始闭环" else "未开始"
            logText.text = "心率：${sample?.qualityIssue ?: "--"}\nRMSSD ${format(sample?.rmssd)} ms：${sample?.rmssdStatus ?: "--"}\n${heartbeatStatus.text}"
            return
        }
        val seconds = engine.remainingSeconds(now)
        val rmssd = sample?.rmssd?.let { "${format(it)} ms" } ?: lastRmssd?.let {
            val age = ((SystemClock.elapsedRealtime() - it.first) / 1000).coerceAtLeast(0)
            if(age <= 10) "${format(it.second)} ms（${age}秒前，当前无效）" else "--"
        } ?: "--"
        summary.text = when {
            paused -> "实验暂停 · 剩余 ${seconds / 60}:${(seconds % 60).toString().padStart(2,'0')} · 正式触发 ${engine.triggerCount}次"
            engine.phase == HeartRateLoopPhase.ERROR -> if(engine.stopConfirmed)"异常结束 · 设备已停止" else "异常结束 · 停止未确认"
            active.closed -> "已结束 · 正式触发 ${engine.triggerCount}次"
            baselineProgress!=null -> "运行中 · 准备基线"
            else -> "剩余 ${seconds / 60}:${(seconds % 60).toString().padStart(2,'0')} · 正式触发 ${engine.triggerCount}次"
        }
        logText.text = "基线 ${format(engine.baseline)} ${feedbackMetric.unit} · RMSSD $rmssd\n正式触发 ${engine.triggerCount} 次 / 参数已回读次数 ${engine.successfulTriggers} 次（参数更新，非实际输出次数）\n" +
            engine.detail + "\n" + (sample?.qualityIssue ?: "心率质控通过") + "\n" +
            (sample?.rmssdStatus ?: "RMSSD可用") + "\n" + recentEvents.joinToString("\n") +
            (lastFile?.let { "\n完整记录 ${it.name}" } ?: "")
    }
    private fun showMetric(target:TextView,label:String,value:String,color:String) {
        val text=android.text.SpannableString("$label  $value ${feedbackMetric.unit}")
        val start=label.length+2
        text.setSpan(android.text.style.AbsoluteSizeSpan(11,true),0,label.length,0)
        text.setSpan(android.text.style.ForegroundColorSpan(android.graphics.Color.parseColor("#64748B")),0,label.length,0)
        text.setSpan(android.text.style.AbsoluteSizeSpan(18,true),start,start+value.length,0)
        text.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),start,start+value.length,0)
        text.setSpan(android.text.style.ForegroundColorSpan(android.graphics.Color.parseColor(color)),start,start+value.length,0)
        text.setSpan(android.text.style.AbsoluteSizeSpan(12,true),start+value.length,text.length,0)
        target.includeFontPadding=false
        target.gravity=android.view.Gravity.CENTER_VERTICAL
        target.setPadding(5.dp(),0,0,0)
        target.text=text
    }
    private fun setupAccent(button:Button,emphasized:Boolean) {
        if(button.tag==emphasized)return
        button.tag=emphasized
        val states=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf())
        button.backgroundTintList=android.content.res.ColorStateList(states,intArrayOf(
            android.graphics.Color.parseColor("#E2E8F0"),android.graphics.Color.parseColor(if(emphasized)"#2563EB" else "#E8EEF8")))
        button.setTextColor(android.content.res.ColorStateList(states,intArrayOf(
            android.graphics.Color.parseColor("#64748B"),android.graphics.Color.parseColor(if(emphasized)"#FFFFFF" else "#1E40AF"))))
    }
    private fun showError(value: String) {
        if (view != null && ::summary.isInitialized) summary.text = value
        context?.let { Toast.makeText(it, value, Toast.LENGTH_LONG).show() }
    }
    override fun onDestroyView() {
        recordsSheet?.dismiss();recordsSheet=null
        exitDialog?.dismiss()
        exitDialog = null
        if (session == null || session?.closed == true) controlScope.cancel()
        super.onDestroyView()
    }
}
