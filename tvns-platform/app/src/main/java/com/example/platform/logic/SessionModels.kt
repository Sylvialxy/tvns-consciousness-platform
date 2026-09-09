package com.example.platform.logic

enum class SessionStatus {
    LOCKED,       // 未解锁 (上一疗程未完成)
    PENDING,      // 待进行 (点击跳转 MainActivity)
    NEED_UPLOAD,  // 干预已做，但 ECG 文件未上传 (异常中断后的补救)
    DONE          // 已完成 (可查看报告)
}

data class SessionDto(
    val id: Long,
    val courseId: Long,
    val orderIndex: Int,    // 1 - 6
    val status: SessionStatus,
    val executionDate: String?, // "2026-01-27"
    val reportUrl: String?      // 后端生成的报告链接
)

data class UploadResponse(val success: Boolean, val reportUrl: String)