package com.example.platform.viewmodel

import androidx.lifecycle.ViewModel
import com.example.platform.logic.Course
import com.example.platform.logic.Patient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

// PatientViewModel.kt
class PatientViewModel : ViewModel() {
    // 受试者列表流
    private val _patients = MutableStateFlow<List<Patient>>(emptyList())
    val patients = _patients.asStateFlow()

    // 选中受试者的疗程列表流
    private val _courses = MutableStateFlow<List<Course>>(emptyList())
    val courses = _courses.asStateFlow()

    init {
        // 模拟初始数据
        _patients.value = listOf(
            Patient(1, "陈浩", "男", 31, "焦虑"),
            Patient(2, "刘芳", "女", 28, "失眠")
        )
    }

    // 新增受试者
    fun addPatient(name: String, gender: String, age: Int, diagnosis: String) {
        val newId = (_patients.value.maxOfOrNull { it.id } ?: 0) + 1
        val newPatient = Patient(newId, name, gender, age, diagnosis)
        _patients.value = _patients.value + newPatient
    }

    // 加载某人的疗程
    fun loadCourses(patientId: Long) {
        // 模拟 API 调用
        _courses.value = listOf(
            Course(101, "2025秋季干预", "已完成", "6/6"),
            Course(102, "2026春季标准疗程", "进行中", "2/6")
        )
    }

    // 新建疗程
    fun createCourse(patientId: Long) {
        val newCourse = Course(System.currentTimeMillis(), "新标准疗程", "进行中", "0/6")
        _courses.value = listOf(newCourse) + _courses.value
    }
}