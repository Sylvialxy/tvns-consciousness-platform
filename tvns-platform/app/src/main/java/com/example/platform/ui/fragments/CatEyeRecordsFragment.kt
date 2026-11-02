package com.example.platform.ui.fragments

import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.platform.cateye.CatEyeAcquisitionService
import com.example.platform.cateye.CatEyeSessionExporter
import com.example.platform.plan.PlanUi
import com.example.platform.sj01.Sj01ControlStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class CatEyeRecordsFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val (scroll, body) = PlanUi.screen(requireContext())
        PlanUi.header(body, "猫眼 EEG 采集记录", "每台猫眼每次采集单独保存，可导出原始数据与事件。")
        PlanUi.note(body, "导出的 EEG 是未标定原始值；方案执行记录中的关联不表示多设备同步。采集中请先到设备管理页停止，再导出。")

        val root = File(requireContext().getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: requireContext().filesDir, "tVNS/cateye")
        val sessions = root.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }.orEmpty()
        PlanUi.section(body, "采集会话", "共 ${sessions.size} 条 · 按开始时间排列")
        if (sessions.isEmpty()) {
            PlanUi.text(PlanUi.card(body), "暂无猫眼采集记录。请先连接设备并开始 EEG 采集。", 14f)
        } else {
            PlanUi.pager(body, sessions.size, 5) { list, indices ->
                indices.forEach { index ->
                    val directory = sessions[index]
                    val eeg = File(directory, "eeg.csv")
                    val notify = File(directory, "notify.csv")
                    val events = File(directory, "events.csv")
                    val card = PlanUi.card(list)
                    val startEpoch = directory.name.substringBefore('_').toLongOrNull()
                    val startTime = startEpoch?.let {
                        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(
                            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
                    } ?: directory.name
                    val firstEvent = events.takeIf { it.isFile }?.bufferedReader()?.use { reader ->
                        reader.readLine()
                        reader.readLine()
                    }.orEmpty()
                    val name = firstEvent.substringAfter("device=", "猫眼")
                        .substringBefore(";address=").trim('"')
                    val address = directory.name.substringAfterLast('_')
                        .takeIf { it.length == 12 }?.chunked(2)?.joinToString(":") ?: directory.name
                    val openSession = CatEyeAcquisitionService.devices.value.orEmpty()
                        .firstOrNull { it.directory == directory.absolutePath }
                    val active = openSession?.recording == true
                    val finalized = hasStopEvent(events)
                    PlanUi.text(card, "$name · $startTime", 16f, true)
                    PlanUi.text(card, "设备 $address · ${when {
                        active -> "采集中"
                        openSession != null && !openSession.finalized -> "正在保存收尾"
                        finalized -> "已停止"
                        else -> "未找到正常停止事件，请核对完整性"
                    }}", 13f)
                    PlanUi.text(card, "EEG ${size(eeg)}  ·  原始通知 ${size(notify)}  ·  事件 ${size(events)}", 12f)
                    PlanUi.button(card, "导出本次 EEG ZIP", Sj01ControlStyle.Tone.PRIMARY) {
                        val stillOpen = CatEyeAcquisitionService.devices.value.orEmpty()
                            .any { it.directory == directory.absolutePath && !it.finalized }
                        if (stillOpen) {
                            Toast.makeText(requireContext(), "记录仍在写入或收尾，请停止并稍后重试", Toast.LENGTH_LONG).show()
                        } else {
                            val app = requireContext().applicationContext
                            viewLifecycleOwner.lifecycleScope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { CatEyeSessionExporter.export(app, directory) }
                                }
                                Toast.makeText(requireContext(), result.fold(
                                    onSuccess = { "已导出到 $it" },
                                    onFailure = { "导出失败：${it.message}" }
                                ), Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
        return scroll
    }

    private fun hasStopEvent(file: File): Boolean = file.isFile && file.useLines { lines ->
        lines.any { it.contains(",\"USER_STOP\",") || it.contains(",\"USER_DISCONNECT\",") || it.contains(",\"USER_END_ALL\",") }
    }

    private fun size(file: File): String = if (!file.isFile) "缺失" else {
        val amount = file.length() / 1024.0
        if (amount < 1024) String.format(Locale.US, "%.1f KB", amount)
        else String.format(Locale.US, "%.1f MB", amount / 1024.0)
    }
}
