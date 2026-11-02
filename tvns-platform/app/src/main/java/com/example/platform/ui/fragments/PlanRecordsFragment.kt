package com.example.platform.ui.fragments

import android.graphics.Color
import android.os.Bundle
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.platform.controller.MainActivity
import com.example.platform.plan.*
import com.example.platform.sj01.Sj01ControlStyle
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PlanRecordsFragment : Fragment() {
    private lateinit var manager: PlanExecutionManager
    private lateinit var recordsBox: FrameLayout
    private lateinit var count: TextView
    private lateinit var pageLabel: TextView
    private lateinit var previous: MaterialButton
    private lateinit var next: MaterialButton
    private lateinit var cardsButton: MaterialButton
    private lateinit var tableButton: MaterialButton
    private lateinit var acquisitionHint: TextView
    private var records = emptyList<RunRecordSummary>()
    private var table = false
    private var filter = 0
    private var first = 0
    private var capacity = 1
    private var loading = true
    private var exporting: String? = null
    private val preferences get() = requireContext().getSharedPreferences("record_display", 0)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        manager = PlanExecutionManager.get(requireContext())
        table = state?.getBoolean("table") ?: preferences.getBoolean("table", false)
        filter = (state?.getInt("filter") ?: 0).coerceIn(0, 2)
        first = (state?.getInt("first") ?: 0).coerceAtLeast(0)
        loading = true
        val workspace = PlanUi.workspace(requireContext())
        val body = workspace.body
        PlanUi.header(body, "执行记录与导出", "查看实验结果与关联采集；卡片 / 表格可切换。")
        val acquisition = PlanUi.row(body)
        PlanUi.button(acquisition, "腕带 ECG 原始记录") { (requireActivity() as MainActivity).showTreatmentRecordsFragment() }
        PlanUi.button(acquisition, "猫眼 EEG 原始记录") { (requireActivity() as MainActivity).showCatEyeRecordsFragment() }
        acquisitionHint = PlanUi.text(body, "方案 ZIP 不含原始 ECG / EEG，请从上方分别导出。", 12f)
        val tools = PlanUi.row(body)
        cardsButton = PlanUi.button(tools, "卡片视图") { changeView(false) }
        tableButton = PlanUi.button(tools, "表格视图") { changeView(true) }
        PlanUi.button(tools, "筛选 / 刷新") {
            AlertDialog.Builder(requireContext()).setTitle("筛选执行记录")
                .setSingleChoiceItems(arrayOf("全部记录", "已完成", "异常 / 待核对"), filter) { dialog, index ->
                    filter = index; first = 0; dialog.dismiss(); render()
                }.setNeutralButton("刷新记录") { _, _ -> load() }.setNegativeButton("取消", null).show()
        }
        count = PlanUi.text(body, "正在读取记录…", 12f)
        recordsBox = FrameLayout(requireContext())
        body.addView(recordsBox, LinearLayout.LayoutParams(-1, 0, 1f))
        recordsBox.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) render()
        }
        val paging = PlanUi.row(workspace.footer)
        previous = PlanUi.button(paging, "上一页") { first = (first - capacity).coerceAtLeast(0); render() }
        pageLabel = PlanUi.text(paging, "", 12f).apply {
            gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        next = PlanUi.button(paging, "下一页") { first += capacity; render() }
        render()
        return workspace.root
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) { load() }
    override fun onSaveInstanceState(out: Bundle) {
        out.putBoolean("table", table); out.putInt("filter", filter); out.putInt("first", first)
        super.onSaveInstanceState(out)
    }
    private fun changeView(value: Boolean) {
        table = value; preferences.edit().putBoolean("table", value).apply()
        // Keep the first visible record when changing density or orientation.
        render()
    }
    private fun load() {
        loading = true; render()
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                val all = manager.runsRoot.listFiles()?.filter { it.isDirectory }?.map(RunRecordSummary::read)
                    ?.sortedWith(compareByDescending<RunRecordSummary> { runCatching { java.time.Instant.parse(it.startedAt).toEpochMilli() }.getOrDefault(it.directory.lastModified()) }
                        .thenByDescending { it.directory.name }).orEmpty()
                val root = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
                Triple(all, File(root, "tVNS/sessions").listFiles()?.count { it.isDirectory } ?: 0,
                    File(root, "tVNS/cateye").listFiles()?.count { it.isDirectory } ?: 0)
            } }
            loading = false
            result.onSuccess { (all, ecg, eeg) ->
                records = all
                acquisitionHint.text = "ECG $ecg 条 · EEG $eeg 条 · 原始信号另行导出"
            }.onFailure {
                Toast.makeText(context, "读取记录失败：${it.message}", Toast.LENGTH_LONG).show()
            }
            render()
        }
    }
    private fun filtered() = records.filter { when (filter) {
        1 -> it.result == "COMPLETED"
        2 -> it.needsReview
        else -> true
    } }
    private fun render() {
        if (!::recordsBox.isInitialized || !::previous.isInitialized) return
        Sj01ControlStyle.button(cardsButton, if (!table) Sj01ControlStyle.Tone.PRIMARY else Sj01ControlStyle.Tone.SECONDARY)
        Sj01ControlStyle.button(tableButton, if (table) Sj01ControlStyle.Tone.PRIMARY else Sj01ControlStyle.Tone.SECONDARY)
        cardsButton.isSelected = !table; tableButton.isSelected = table
        val shown = filtered()
        first = first.coerceIn(0, (shown.size - 1).coerceAtLeast(0))
        val width = recordsBox.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val height = recordsBox.height
        val columns = if (!table && width >= dp(900)) 2 else 1
        // Reserve a complete touch target for every action. Font scaling reduces density.
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        val rowHeight = if (table) (dp(64) * scale).toInt() else (dp(184) * scale).toInt()
        capacity = ((height - if (table) dp(42) else 0) / rowHeight).coerceAtLeast(1) * columns
        val end = minOf(shown.size, first + capacity)
        count.text = if (loading) "正在读取记录…" else
            "${arrayOf("全部记录", "已完成", "异常 / 待核对")[filter]} ${shown.size} 条 · 最近优先" +
                if (table && width < dp(800)) " · 表格可左右滑动" else ""
        previous.isEnabled = !loading && first > 0
        next.isEnabled = !loading && end < shown.size
        pageLabel.text = if (shown.isEmpty()) "0 条" else "${first + 1}–$end / ${shown.size}"
        recordsBox.removeAllViews()
        if (loading || shown.isEmpty()) {
            val empty = PlanUi.column(requireContext())
            recordsBox.addView(empty)
            PlanUi.text(empty, if (loading) "读取中" else if (records.isEmpty()) "暂无执行记录" else "没有符合筛选的记录", 18f, true)
            PlanUi.text(empty, if (records.isEmpty()) "方案执行后会生成记录；保存草稿不会生成执行记录。" else "可在“筛选 / 刷新”中切换为全部记录。", 13f)
            return
        }
        val visible = shown.subList(first, end)
        if (table) renderTable(visible, rowHeight, width) else {
            val list = PlanUi.column(requireContext())
            recordsBox.addView(list, FrameLayout.LayoutParams(-1, -1))
            visible.chunked(columns).forEach { row ->
                val cells = PlanUi.columns(list, columns)
                row.forEachIndexed { i, record -> renderCard(cells[i], record, rowHeight) }
            }
        }
    }
    private fun renderCard(parent: LinearLayout, record: RunRecordSummary, height: Int) {
        val box = PlanUi.card(parent)
        (box.parent as View).layoutParams = LinearLayout.LayoutParams(-1, height - dp(8)).apply { bottomMargin = dp(8) }
        box.setPadding(dp(12), dp(8), dp(12), dp(8))
        val heading = PlanUi.row(box)
        label(heading, record.title, 16f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        PlanUi.badge(heading, record.resultLabel, tint(record))
        label(box, "${record.time(true)} · ${record.subject.ifBlank { "受试者未填写" }} · ${record.plan?.group?.label ?: "类别待核对"}", 12f)
        label(box, record.stopLabel, 13f, true).setTextColor(stopTint(record))
        label(box, "关联采集 ECG ${record.ecg.size} / EEG ${record.eeg.size}", 12f)
        val actions = PlanUi.row(box)
        PlanUi.button(actions, "查看详情") { details(record) }
        PlanUi.button(actions, "导出方案 ZIP", Sj01ControlStyle.Tone.PRIMARY) { export(record) }
    }
    private fun renderTable(records: List<RunRecordSummary>, rowHeight: Int, availableWidth: Int) {
        val scroll = HorizontalScrollView(requireContext()).apply { isFillViewport = true }
        recordsBox.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val list = PlanUi.column(requireContext())
        val widths = intArrayOf(116, 220, 86, 106, 104, 168)
        val total = maxOf(dp(widths.sum()), availableWidth)
        scroll.addView(list, FrameLayout.LayoutParams(total, -2))
        fun tableRow(background: Int, height: Int): LinearLayout = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(background)
            list.addView(this, LinearLayout.LayoutParams(-1, height))
        }
        fun cell(row: LinearLayout, index: Int): LinearLayout = PlanUi.column(requireContext()).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0)
            row.addView(this, LinearLayout.LayoutParams(if (index == 1) total - dp(widths.sum() - widths[1]) else dp(widths[index]), -1))
        }
        val header = tableRow(Color.parseColor("#E6EFF4"), dp(42))
        listOf("执行时间", "方案 / 受试者", "执行结果", "停止确认", "关联采集", "操作").forEachIndexed { i, title -> label(cell(header, i), title, 12f, true) }
        records.forEachIndexed { index, record ->
            val row = tableRow(if (index % 2 == 0) Color.WHITE else Color.parseColor("#F7FAFC"), rowHeight)
            label(cell(row, 0), record.time(true), 12f).apply { maxLines = 2 }
            val identity = cell(row, 1)
            label(identity, record.title, 14f, true)
            label(identity, record.subject.ifBlank { "受试者未填写" }, 12f)
            label(cell(row, 2), record.resultLabel, 12f, true).setTextColor(tint(record))
            label(cell(row, 3), record.stopLabel, 12f, true).apply { maxLines = 2; setTextColor(stopTint(record)) }
            label(cell(row, 4), "ECG ${record.ecg.size} / EEG ${record.eeg.size}", 12f).apply { maxLines = 2 }
            val actions = PlanUi.row(cell(row, 5))
            PlanUi.button(actions, "详情") { details(record) }.textSize = 12f
            PlanUi.button(actions, "导出", Sj01ControlStyle.Tone.PRIMARY) { export(record) }.textSize = 12f
        }
    }
    private fun label(parent: LinearLayout, text: String, size: Float, bold: Boolean = false) = PlanUi.text(parent, text, size, bold).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(3), 0, dp(3))
        if (parent.orientation == LinearLayout.HORIZONTAL) layoutParams = LinearLayout.LayoutParams(-2, -2)
    }
    private fun tint(record: RunRecordSummary) = Color.parseColor(when (record.result) {
        "COMPLETED" -> "#15765D"
        "FAULTED", "INTERRUPTED" -> "#B93F48"
        "ABORTED" -> "#9A681B"
        else -> "#137D87"
    })
    private fun stopTint(record: RunRecordSummary) = if (record.result == "IN_PROGRESS") PlanUi.primary
        else Color.parseColor(if (record.stopped == true) "#15765D" else "#B93F48")
    private fun details(record: RunRecordSummary) {
        AlertDialog.Builder(requireContext()).setTitle(record.title)
            .setMessage("${record.time()}\n受试者：${record.subject.ifBlank { "未填写" }} · 操作人员：${record.operator.ifBlank { "未填写" }}\n" +
                "${record.resultLabel} · ${record.stopLabel}\n${record.message}\n" +
                "${record.plan?.group?.label ?: "类别待核对"} · 方案 V${record.plan?.revision ?: "—"}\n\n" +
                record.plan?.stages?.mapIndexed { i, step -> "${i + 1} ${step.label} · ${PlanUi.time(step.durationSeconds.toLong())}" }?.joinToString("\n").orEmpty() +
                "\n\n本次 ZIP 包含方案、事件、HRV 与关联清单；原始 ECG / EEG 需分别导出。")
            .setPositiveButton("导出方案 ZIP") { _, _ -> export(record) }
            .setNeutralButton("采集 / 事件") { _, _ -> more(record) }
            .setNegativeButton("关闭", null).show()
    }
    private fun more(record: RunRecordSummary) {
        AlertDialog.Builder(requireContext()).setTitle("${record.title} · 查看")
            .setItems(arrayOf("关联原始采集会话", "计划与原始执行事件（前120条）")) { _, index ->
                if (index == 0) {
                    val text = buildString {
                        record.ecg.forEach { append("ECG · ${File(it).name} · ${if (File(it).isDirectory) "文件存在" else "文件缺失"}\n") }
                        record.eeg.forEach { (address, path) -> append("EEG $address · ${File(path).name} · ${if (File(path).isDirectory) "文件存在" else "文件缺失"}\n") }
                    }.ifBlank { "本次执行没有关联采集会话。" }
                    AlertDialog.Builder(requireContext()).setTitle("关联采集")
                        .setMessage(text + "\n\n原始文件从页面上方 ECG / EEG 入口导出；关联不代表设备时间同步。")
                        .setPositiveButton("关闭", null).show()
                } else viewLifecycleOwner.lifecycleScope.launch {
                    val events = withContext(Dispatchers.IO) { runCatching {
                        val file = File(record.directory, "events.jsonl")
                        if (file.isFile) file.useLines { it.take(120).joinToString("\n") } else "暂无事件文件"
                    }.getOrElse { "事件读取失败：${it.message}" } }
                    AlertDialog.Builder(requireContext()).setTitle("原始执行事件").setMessage(events).setPositiveButton("关闭", null).show()
                }
            }.setNegativeButton("关闭", null).show()
    }
    private fun export(record: RunRecordSummary) {
        if (exporting != null) return
        if (manager.recordingInProgress && manager.session.value.runId == record.directory.name) {
            Toast.makeText(requireContext(), "执行及记录收尾完成后才可导出", Toast.LENGTH_LONG).show(); return
        }
        exporting = record.directory.name
        Toast.makeText(requireContext(), "正在导出方案记录…", Toast.LENGTH_SHORT).show()
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { RunExporter.export(context, record.directory) } }
            exporting = null
            AlertDialog.Builder(requireContext()).setTitle(if (result.isSuccess) "方案记录已导出" else "导出失败")
                .setMessage(result.getOrElse { it.message ?: "无法导出" }).setPositiveButton("确定", null).show()
        }
    }
    private fun dp(value: Int) = PlanUi.dp(requireContext(), value)
}
