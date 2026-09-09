package com.example.platform.viewmodel

// 定义页面状态
sealed class AuthUiState {
    object Idle : AuthUiState()          // 空闲
    object Loading : AuthUiState()       // 加载中
    data class Success(val token: String, val isRegister: Boolean) : AuthUiState() // 成功
    data class Error(val msg: String) : AuthUiState() // 失败
}