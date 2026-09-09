package com.example.platform.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch



class AuthViewModel : ViewModel() {

    private val _uiState = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val uiState = _uiState.asStateFlow()

    // 登录逻辑
    fun login(account: String, pass: String) {
        viewModelScope.launch {
            _uiState.value = AuthUiState.Loading
            // 模拟网络请求延迟
            delay(1500)

            if (account.isNotEmpty() && pass == "123456") { // 模拟校验
                _uiState.value = AuthUiState.Success("fake_token_login", isRegister = false)
            } else {
                _uiState.value = AuthUiState.Error("账号或密码错误 (测试密码: 123456)")
            }
        }
    }

    // 注册逻辑
    fun register(account: String, pass: String) {
        viewModelScope.launch {
            _uiState.value = AuthUiState.Loading
            delay(1500)

            if (pass.length >= 6) {
                _uiState.value = AuthUiState.Success("fake_token_register", isRegister = true)
            } else {
                _uiState.value = AuthUiState.Error("注册失败：密码长度需大于6位")
            }
        }
    }

    // 重置状态（防止旋转屏幕等情况重复触发）
    fun resetState() {
        _uiState.value = AuthUiState.Idle
    }
}