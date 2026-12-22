package com.example.platform.ui.fragments

import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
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
    private lateinit var emptyText: TextView
    private lateinit var recordsScroll: NestedScrollView
    private lateinit var recordsContainer: LinearLayout

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        emptyText = view.findViewById(R.id.empty_text)
        recordsScroll = view.findViewById(R.id.records_scroll)
        recordsContainer = view.findViewById(R.id.records_container)
        view.findViewById<View>(R.id.btn_return).setOnClickListener {
            parentFragmentManager.popBackStack()
        }
        refreshRecords()
    }

    private fun refreshRecords() {
        val records = sessionRoot().listFiles()?.filter { it.isDirectory }
            ?.sortedByDescending { it.name }.orEmpty()
        recordsContainer.removeAllViews()
        emptyText.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
        recordsScroll.visibility = if (records.isEmpty()) View.GONE else View.VISIBLE
        records.forEach { recordsContainer.addView(createRecordCard(it)) }
    }

    private fun createRecordCard(directory: File): View {
        val sessionId = directory.name
        val ecgFile = File(directory, "session_" + sessionId + "_ecg.csv")
        val eventsFile = File(directory, "session_" + sessionId + "_events.csv")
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
            text = formatSessionTime(sessionId)
            textSize = 17f
            setTextColor(android.graphics.Color.parseColor("#1E293B"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        body.addView(TextView(requireContext()).apply {
            text = "会话编号：" + sessionId + "\nECG：" + fileSize(ecgFile) + "　事件：" + fileSize(eventsFile)
            textSize = 13f
            setTextColor(android.graphics.Color.parseColor("#64748B"))
            setPadding(0, dp(6), 0, dp(8))
        })
        val buttons = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        buttons.addView(MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "导出"
            setTextColor(android.graphics.Color.parseColor("#4F46E5"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            setOnClickListener { exportRecord(sessionId, ecgFile, eventsFile) }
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

    private fun exportRecord(sessionId: String, ecgFile: File, eventsFile: File) {
        if (!ecgFile.exists() || !eventsFile.exists()) {
            Toast.makeText(requireContext(), "记录文件不完整", Toast.LENGTH_SHORT).show()
            return
        }
        if(exporting) { Toast.makeText(requireContext(),"正在导出，请稍候",Toast.LENGTH_SHORT).show();return }
        val settings=com.example.platform.wristband.WristbandOutputSettings(requireContext())
        val rates=intArrayOf(250,125,500,1000)
        var selected=rates.indexOf(settings.rateHz)
        val chooser=MaterialAlertDialogBuilder(requireContext()).setTitle("选择导出采样率")
            .setSingleChoiceItems(rates.map { if(it==250) "原始采样率（250 Hz，不重采样）" else "$it Hz" }.toTypedArray(),selected) { _,index -> selected=index }
            .setNegativeButton("取消",null)
            .setPositiveButton("开始导出") { _,_ ->
                val rate=rates[selected]
                val appContext=requireContext().applicationContext
                exporting=true
                val progress=MaterialAlertDialogBuilder(requireContext()).setTitle("正在导出 $rate Hz")
                    .setMessage("正在重采样并写入下载目录。大文件可能需要较长时间，请稍候。")
                    .setCancelable(false).show()
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val path=withContext(Dispatchers.IO) {
                            WristbandCsvExporter(appContext).export(WristbandSessionFiles(sessionId,ecgFile,eventsFile),rate)
                        }
                        progress.dismiss()
                        val result=MaterialAlertDialogBuilder(requireContext()).setTitle("导出完成 · $rate Hz")
                            .setMessage(if(rate==250) "原始CSV已直接复制（未重采样）：$path\n250 Hz / 4 ms" else "保存位置：$path\n\n验证：ECG文件的 output_rate_hz 应为 $rate；相邻 estimated_time_ms 相差约 ${1000.0/rate} ms。原始采样率 source_rate_hz 为250。")
                            .setPositiveButton("知道了",null).show()
                        tintRecordDialog(result)
                    } catch(error:Exception) {
                        progress.dismiss()
                        if(isAdded) {
                            val result=MaterialAlertDialogBuilder(requireContext()).setTitle("导出未完成")
                                .setMessage(error.message ?: "请重试，原始记录仍保留")
                                .setPositiveButton("知道了",null).show()
                            tintRecordDialog(result)
                        }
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
                if (directory.deleteRecursively()) {
                    Toast.makeText(requireContext(), "记录已删除", Toast.LENGTH_SHORT).show()
                    refreshRecords()
                } else Toast.makeText(requireContext(), "删除失败", Toast.LENGTH_SHORT).show()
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
