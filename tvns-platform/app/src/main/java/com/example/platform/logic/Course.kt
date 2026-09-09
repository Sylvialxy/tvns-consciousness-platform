package com.example.platform.logic

data class Course(
    val id: Long,
    val name: String,
    val status: String, // "进行中", "已完成"
    val progress: String, // "2/6"
    val createTime: String = "2026-01-27" // 如果没有，给个默认值
)

