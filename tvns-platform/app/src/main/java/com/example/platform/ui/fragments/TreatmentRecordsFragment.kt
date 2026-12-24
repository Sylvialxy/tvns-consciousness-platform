package com.example.platform.ui.fragments

import android.content.ContentValues
import android.provider.MediaStore
import com.example.platform.wristband.SessionBackup
import kotlinx.coroutines.ensureActive
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.platform.R
import com.example.platform.wristband.WristbandCsvExporter
import com.example.platform.wristband.WristbandSessionFiles
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

class TreatmentRecordsFragment : Fragment(R.layout.fragment_treatment_records) {
    private var exporting=false
    private var deleting=false
    private lateinit var count: TextView
    private lateinit var date: MaterialButton
    private lateinit var backup: MaterialButton
    private lateinit var more: MaterialButton
    private val selectedIds = linkedSetOf<String>()
    private lateinit var selectionRow: LinearLayout
    private lateinit var selectAll: MaterialButton
    private lateinit var exportSelected: MaterialButton
    private lateinit var clearSelection: MaterialButton
    private var day: String? = null
    private lateinit var emptyText: TextView
    private lateinit var recordsScroll: NestedScrollView
    private lateinit var recordsContainer: LinearLayout
    private var loadJob: kotlinx.coroutines.Job? = null
    private data class RecordItem(val directory: File, val title: String, val description: String)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        count = view.findViewById(R.id.records_count)
        date = view.findViewById(R.id.records_date)
        backup = view.findViewById(R.id.records_backup)
        more = view.findViewById(R.id.records_more)
        selectionRow = view.findViewById(R.id.record_selection_row)
        selectAll = view.findViewById(R.id.records_select_all)
        exportSelected = view.findViewById(R.id.records_export_selected)
        clearSelection = view.findViewById(R.id.records_clear)
        savedInstanceState?.getStringArrayList("selectedSessions")?.let { selectedIds.addAll(it) }
        day = savedInstanceState?.getString("filterDay") ?: day
        emptyText = view.findViewById(R.id.empty_text)
        recordsScroll = view.findViewById(R.id.records_scroll)
        recordsContainer = view.findViewById(R.id.records_container)
        view.findViewById<View>(R.id.btn_return).setOnClickListener {
            parentFragmentManager.popBackStack()
        }
        refreshRecords()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("filterDay",day)
        outState.putStringArrayList("selectedSessions", ArrayList(selectedIds))
    }

    private fun refreshRecords() {
        loadJob?.cancel()
        val root = sessionRoot()
        recordsContainer.removeAllViews()
        selectionRow.visibility = View.GONE
        count.text = "正在统计记录…"
        more.visibility = View.GONE
        date.isEnabled = false
        backup.isEnabled = false
        emptyText.text = "正在读取记录…"
        emptyText.visibility = View.VISIBLE
        recordsScroll.visibility = View.GONE
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val records = try {
                withContext(Dispatchers.IO) {
                    if (!root.exists()) emptyList() else
                        (root.listFiles() ?: error("无法读取目录")).filter { it.isDirectory }.sortedByDescending { it.name }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                count.text = "记录数量未知"
                emptyText.text = "记录读取失败，请返回后重试"
                return@launch
            }
            displayRecords(records)
        }
    }

    private fun displayRecords(all: List<File>) {
        val dates = SessionBackup.dates(all)
        val records = SessionBackup.select(all,day)
        selectedIds.retainAll(all.map { it.name }.toSet())
        selectionRow.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        selectAll.isEnabled = records.isNotEmpty()
        selectAll.text = if (day == null) "全选" else "全选当天"
        selectAll.setOnClickListener {
            selectedIds.addAll(records.map { it.name })
            syncSelection()
        }
        clearSelection.setOnClickListener {
            selectedIds.clear()
            syncSelection()
        }
        exportSelected.setOnClickListener {
            exportRecords(all.filter { it.name in selectedIds }, true)
        }
        updateSelection()
        fun label(key: String) = "${key.take(4)}-${key.substring(4,6)}-${key.takeLast(2)}"
        date.text = (day?.let { label(it) } ?: "全部日期") + " ▾"
        date.isEnabled = all.isNotEmpty()
        date.setOnClickListener {
            val keys = dates.keys.toList()
            val options = listOf("全部日期（${all.size}）") + keys.map { "${label(it)}（${dates[it]}）" }
            MaterialAlertDialogBuilder(requireContext()).setTitle("按采集日期筛选")
                .setItems(options.toTypedArray()) { _, i ->
                    loadJob?.cancel()
                    day = keys.getOrNull(i-1)
                    displayRecords(all)
                }.show()
        }
        backup.isEnabled = records.isNotEmpty()
        backup.text = "批量备份（${records.size}）"
        backup.setOnClickListener { backupRecords(records) }
        recordsContainer.removeAllViews()
        recordsScroll.scrollTo(0,0)
        recordsScroll.visibility = if (records.isEmpty()) View.GONE else View.VISIBLE
        emptyText.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
        emptyText.text = if (day == null) "暂无治疗记录" else "当天暂无记录，请选择其他日期"
        var shown = 0
        fun updateCount() {
            count.text = "共 ${all.size} 条 · 当前 ${records.size} 条 · 已显示 $shown 条"
            more.visibility = if (shown < records.size) View.VISIBLE else View.GONE
            more.text = "加载更多（$shown/${records.size}）"
            more.isEnabled = true
        }
        fun appendPage() {
            val end = minOf(shown+20,records.size)
            more.isEnabled = false
            more.text = "正在加载…"
            loadJob = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val page = withContext(Dispatchers.IO) {
                        records.subList(shown,end).map { dir ->
                            val id = dir.name
                            val events = File(dir,"session_${id}_events.csv")
                            val loopType = readLoopType(events)
                            val ecg = File(dir,"session_${id}_ecg.csv")
                            RecordItem(dir,formatSessionTime(id),"会话编号：$id\n闭环类型：$loopType\nECG：${fileSize(ecg)}　事件：${fileSize(events)}")
                        }
                    }
                    for (item in page) {
                        recordsContainer.addView(createRecordCard(item))
                        shown++
                        if (shown % 4 == 0) kotlinx.coroutines.delay(16)
                    }
                    updateCount()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    updateCount()
                    more.text = "加载失败，点击重试"
                }
            }
        }
        more.setOnClickListener { appendPage() }
        updateCount()
        if (records.isNotEmpty()) appendPage()
    }

    private fun backupRecords(records: List<File>) {
        if (exporting || deleting || records.isEmpty()) return
        exporting = true
        val resolver = requireContext().applicationContext.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(java.util.Date())
        val name = "tVNS_${day ?: "all"}_$stamp.zip"
        val folder = "${Environment.DIRECTORY_DOWNLOADS}/tVNS/Backups"
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val progress = MaterialAlertDialogBuilder(requireContext()).setTitle("正在备份原始记录")
            .setMessage("0 / ${records.size} 条").setCancelable(false).show()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val missing = withContext(Dispatchers.IO) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME,name)
                        put(MediaStore.Downloads.MIME_TYPE,"application/zip")
                        put(MediaStore.Downloads.RELATIVE_PATH,folder)
                        put(MediaStore.Downloads.IS_PENDING,1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)
                        ?: error("无法新建备份文件")
                    var published = false
                    try {
                        val worker = coroutineContext
                        var last = 0
                        val stream = resolver.openOutputStream(uri) ?: error("无法写入下载目录")
                        val incomplete = SessionBackup.write(records,stream) { done ->
                            worker.ensureActive()
                            if (done != last) {
                                last = done
                                main.post {
                                    if (progress.isShowing) progress.setMessage("$done / ${records.size} 条")
                                }
                            }
                        }
                        worker.ensureActive()
                        check(resolver.update(uri,ContentValues().apply {
                            put(MediaStore.Downloads.IS_PENDING,0)
                        },null,null) > 0) { "无法保存备份" }
                        published = true
                        incomplete
                    } finally {
                        if (!published) runCatching { resolver.delete(uri,null,null) }
                    }
                }
                val warning = if (missing.isEmpty()) "" else
                    "\n${missing.size} 条缺少或含空的 ECG / 事件文件，详见 incomplete_sessions.txt。"
                val result = MaterialAlertDialogBuilder(requireContext())
                    .setTitle(if (missing.isEmpty()) "备份完成" else "备份含不完整记录")
                    .setMessage("共 ${records.size} 条，原始文件未改动。$warning\n$folder/$name")
                    .setPositiveButton("知道了",null).show()
                tintRecordDialog(result)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                Toast.makeText(requireContext(),"备份未完成，原始记录保留。${e.message}",Toast.LENGTH_LONG).show()
            } finally {
                exporting = false
                progress.dismiss()
            }
        }
    }

    private fun readLoopType(events: File): String {
        if (!events.isFile) return "无事件记录"
        val starts = linkedSetOf<String>()
        val baselines = linkedSetOf<String>()
        val metricPattern = Regex("""(?:^|;)metric=([^;]+)""")
        return try {
            events.useLines { lines ->
                lines.forEach { line ->
                    // The first five fields contain metadata. Details can contain commas.
                    val columns = line.split(',', limit = 6)
                    if (columns.size != 6 || columns[3].trim('"') != "CLOSED_LOOP") return@forEach
                    val target = when (columns[2].trim('"')) {
                        "SESSION_START" -> starts
                        "METRIC_BASELINE" -> baselines
                        else -> return@forEach
                    }
                    val metric = metricPattern.find(columns[5])?.groupValues?.get(1)?.trim('"', ' ')
                    target.add(when (metric?.uppercase(Locale.ROOT)) {
                        "心率", "HEART_RATE" -> "心率"
                        "RMSSD" -> "RMSSD"
                        "NUHF" -> "nuHF"
                        "LF/HF", "LF_HF" -> "LF/HF"
                        else -> "指标未记录"
                    })
                }
            }
            starts.ifEmpty { baselines }.joinToString(" / ").ifEmpty { "未记录闭环" }
        } catch (_: java.io.IOException) {
            "事件读取失败"
        }
    }

    private fun createRecordCard(item: RecordItem): View {
        val directory=item.directory
        val sessionId = directory.name
        val card = MaterialCardView(requireContext()).apply {
            radius = dp(14).toFloat()
            cardElevation = dp(2).toFloat()
            setCardBackgroundColor(android.graphics.Color.WHITE)
            strokeColor = android.graphics.Color.parseColor("#E2E8F0")
            strokeWidth = dp(1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val body = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        body.addView(TextView(requireContext()).apply {
            text = item.title
            textSize = 17f
            setTextColor(android.graphics.Color.parseColor("#1E293B"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        body.addView(TextView(requireContext()).apply {
            text = item.description
            textSize = 13f
            setTextColor(android.graphics.Color.parseColor("#64748B"))
            setPadding(0, dp(6), 0, dp(8))
        })
        val buttons = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        buttons.addView(CheckBox(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(0,dp(48),1f)
            text = "选择"
            id = R.id.session_select
            isSaveEnabled = false
            tag = sessionId
            contentDescription = "选择 ${item.title}"
            setTextColor(android.graphics.Color.parseColor("#16458A"))
            buttonTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#16458A"))
            isChecked = sessionId in selectedIds
            setOnCheckedChangeListener { _, checked ->
                if (checked) selectedIds.add(sessionId) else selectedIds.remove(sessionId)
                updateSelection()
            }
        })
        buttons.addView(MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "导出"
            setTextColor(android.graphics.Color.parseColor("#4F46E5"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            setOnClickListener { exportRecords(listOf(directory), false) }
        })
        buttons.addView(MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "删除"
            setTextColor(android.graphics.Color.parseColor("#C62828"))
            setOnClickListener { confirmDelete(directory) }
        })
        body.addView(buttons)
        card.addView(body)
        return card
    }

    private fun updateSelection() {
        exportSelected.text = "导出所选（${selectedIds.size}）"
        exportSelected.isEnabled = selectedIds.isNotEmpty()
        exportSelected.alpha = if (selectedIds.isEmpty()) 0.65f else 1f
        clearSelection.isEnabled = selectedIds.isNotEmpty()
    }

    private fun syncSelection() {
        for (i in 0 until recordsContainer.childCount) {
            val box = recordsContainer.getChildAt(i).findViewById<CheckBox>(R.id.session_select)
            box.isChecked = (box.tag as String) in selectedIds
        }
        updateSelection()
    }

    private fun exportRecords(dirs: List<File>, batch: Boolean) {
        if (dirs.isEmpty() || deleting || exporting) return
        val settings=com.example.platform.wristband.WristbandOutputSettings(requireContext())
        val rates=intArrayOf(250,125,500,1000)
        var selected=rates.indexOf(settings.rateHz).coerceAtLeast(0)
        val chooser=MaterialAlertDialogBuilder(requireContext()).setTitle("导出 ${dirs.size} 条记录 · 选择采样率")
            .setSingleChoiceItems(rates.map { if(it==250) "原始采样率（250 Hz，不重采样）" else "$it Hz" }.toTypedArray(),selected) { _,index -> selected=index }
            .setNegativeButton("取消",null)
            .setPositiveButton("开始导出") { _,_ ->
                val rate=rates[selected]
                val appContext=requireContext().applicationContext
                exporting=true
                val progress=MaterialAlertDialogBuilder(requireContext()).setTitle("正在导出 $rate Hz")
                    .setMessage("正在准备文件…").setCancelable(false).show()
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val exporter = WristbandCsvExporter(appContext)
                        val failed = mutableListOf<String>()
                        var path = "Download/tVNS"
                        for ((index,dir) in dirs.withIndex()) {
                            val id = dir.name
                            progress.setMessage("第 ${index+1} / ${dirs.size} 条\n$id")
                            try {
                                path = withContext(Dispatchers.IO) {
                                    val ecg = File(dir,"session_${id}_ecg.csv")
                                    val events = File(dir,"session_${id}_events.csv")
                                    check(ecg.isFile && events.isFile && ecg.length()>0 && events.length()>0) {
                                        "记录文件不完整"
                                    }
                                    exporter.export(WristbandSessionFiles(id,ecg,events),rate)
                                }
                                if (batch) selectedIds.remove(id)
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) { failed.add("$id · ${e.message ?: "写入失败"}") }
                        }
                        if (batch) syncSelection()
                        progress.dismiss()
                        val location = if (dirs.size==1) path else "Download/tVNS/会话编号/${rate}Hz"
                        val message = buildString {
                            append("成功 ${dirs.size-failed.size} 条，失败 ${failed.size} 条")
                            if (failed.size < dirs.size) append("\n保存位置：$location")
                            if (rate==250) append("\n原始采样率，不重采样")
                            if (failed.isNotEmpty()) {
                                if (batch) append("\n失败记录仍已勾选，可重试。")
                                append("\n"+failed.joinToString("\n"))
                            }
                        }
                        val result=MaterialAlertDialogBuilder(requireContext())
                            .setTitle(if (failed.isEmpty()) "导出完成 · $rate Hz" else "导出未全部完成")
                            .setMessage(message).setPositiveButton("知道了",null).show()
                        tintRecordDialog(result)
                    } finally { exporting=false;progress.dismiss() }
                }
            }.show()
        tintRecordDialog(chooser)
    }

    private fun tintRecordDialog(dialog: androidx.appcompat.app.AlertDialog) {
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)?.setTextColor(android.graphics.Color.parseColor("#475569"))
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setTextColor(android.graphics.Color.parseColor("#1D4ED8"))
    }

    private fun confirmDelete(directory: File) {
        if(exporting) { Toast.makeText(requireContext(),"请等待导出完成后再删除",Toast.LENGTH_SHORT).show();return }
        val dialog=MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除治疗记录")
            .setMessage("将删除 App 内保存的 ECG 和事件数据。下载目录中已经导出的副本不会被删除。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    if (exporting || deleting) return@launch
                    deleting = true
                    val deleted = try { withContext(Dispatchers.IO) { directory.deleteRecursively() } }
                        finally { deleting = false }
                    if(deleted) { Toast.makeText(requireContext(),"记录已删除",Toast.LENGTH_SHORT).show();refreshRecords() }
                    else Toast.makeText(requireContext(),"删除失败",Toast.LENGTH_SHORT).show()
                }
            }.show()
        tintRecordDialog(dialog)
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setTextColor(android.graphics.Color.parseColor("#B91C1C"))
    }

    private fun sessionRoot(): File = File(
        requireContext().getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: requireContext().filesDir, "tVNS/sessions"
    )

    private fun formatSessionTime(sessionId: String): String = try {
        val input = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
        val output = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        output.format(checkNotNull(input.parse(sessionId)))
    } catch (_: Exception) { sessionId }

    private fun fileSize(file: File): String {
        if (!file.exists()) return "缺失"
        val kb = file.length() / 1024.0
        return if (kb < 1024) String.format(Locale.US, "%.1f KB", kb)
        else String.format(Locale.US, "%.1f MB", kb / 1024.0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
