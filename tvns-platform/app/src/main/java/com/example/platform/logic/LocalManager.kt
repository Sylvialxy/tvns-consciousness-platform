package com.example.platform.logic

import android.content.Context
import android.content.SharedPreferences

class LocalManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("user_session", Context.MODE_PRIVATE)

    companion object {
        const val KEY_IS_LOGGED_IN = "is_logged_in"
        const val KEY_USERNAME = "username"
        const val KEY_TOKEN = "auth_token"
    }

    // 保存登录信息
    fun saveLoginSession(username: String, token: String) {
        val editor = prefs.edit()
        editor.putBoolean(KEY_IS_LOGGED_IN, true)
        editor.putString(KEY_USERNAME, username)
        editor.putString(KEY_TOKEN, token)
        editor.apply()
    }

    // 获取当前用户名
    fun getUsername(): String? {
        return prefs.getString(KEY_USERNAME, "未知用户")
    }

    // 检查是否登录
    fun isLoggedIn(): Boolean {
        return prefs.getBoolean(KEY_IS_LOGGED_IN, false)
    }

    // 登出（清除数据）
    fun logout() {
        val editor = prefs.edit()
        editor.clear() // 清除所有数据
        editor.apply()
    }
}