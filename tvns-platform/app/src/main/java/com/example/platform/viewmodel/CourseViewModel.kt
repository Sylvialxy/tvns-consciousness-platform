package com.example.platform.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.platform.logic.SessionDto
import com.example.platform.logic.SessionStatus
import com.example.platform.logic.api.CourseService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class CourseViewModel() : ViewModel() {

    private val _sessions = MutableStateFlow<List<SessionDto>>(emptyList())
    val sessions = _sessions.asStateFlow()

    private val _uiEvent = MutableSharedFlow<String>() // 用于 Toast
    val uiEvent = _uiEvent.asSharedFlow()

    fun loadSessions(courseId: Long) {
        viewModelScope.launch {
            // 模拟 API 返回 6 个 Session
            val list = mutableListOf<SessionDto>()
            for (i in 1..6) {
                val status = when (i) {
                    1 -> SessionStatus.DONE // 第1次已完成
                    2 -> SessionStatus.NEED_UPLOAD // 第2次做了但没上传
                    3 -> SessionStatus.PENDING // 第3次待做
                    else -> SessionStatus.LOCKED // 后续锁定
                }
                list.add(SessionDto(i.toLong(), courseId, i, status,
                    if(status == SessionStatus.DONE) "2026-01-26" else null,
                    if(status == SessionStatus.DONE) "http://fake.url/report.pdf" else null
                ))
            }
            _sessions.value = list
        }
    }

    // 上传 ECG 文件
    fun uploadEcgFile(context: Context, sessionId: Long, uri: Uri) {
        viewModelScope.launch {
            try {
                // 1. Uri 转 File Part (省略具体 FileUtils 实现)
                // val body = FileUtils.prepareFilePart(context, uri, "ecg_file")

                _uiEvent.emit("正在上传并分析...")
                delay(2000) // 模拟网络

                // 2. 模拟成功，更新本地状态
                _sessions.value = _sessions.value.map {
                    if (it.id == sessionId) it.copy(status = SessionStatus.DONE, reportUrl = "new_report") else it
                }
                _uiEvent.emit("上传成功，报告已生成")

            } catch (e: Exception) {
                _uiEvent.emit("上传失败: ${e.message}")
            }
        }
    }
}