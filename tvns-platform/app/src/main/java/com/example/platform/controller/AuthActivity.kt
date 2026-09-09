package com.example.platform.controller

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.viewmodel.AuthUiState
import com.example.platform.viewmodel.AuthViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class AuthActivity : AppCompatActivity() {

    // 使用 ViewModel
    private val viewModel: AuthViewModel by viewModels()

    // UI 控件引用
    private lateinit var etAccount: EditText
    private lateinit var etPass: EditText
    private lateinit var btnLogin: Button
    private lateinit var btnRegister: Button
    private lateinit var tvForget: TextView

    // 简单的 Loading 弹窗
    private var loadingDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_auth) // 你的 XML 文件名
        // 1. 设置沉浸式状态栏 (要在 setContentView 之前)
        setupImmersiveStatusBar()

        // 2. 初始化视图
        initViews()

        // 3. 设置点击事件
        setupListeners()

        // 4. 观察数据状态
        observeState()
    }

    private fun setupImmersiveStatusBar() {
        // 让内容延伸到状态栏区域
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT

        // 设置状态栏文字颜色（你的背景是深色的，所以文字要白色/浅色）
        // 如果背景是浅色，需要设为 true (黑色文字)
        window.insetsController?.setSystemBarsAppearance(
            0, // 0 代表浅色文字 (Dark Theme 模式)
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        )
    }

    private fun initViews() {
        // 对应 XML 中的 ID
        etAccount = findViewById(R.id.uname) // 注意：XML里 id 是 uname
        etPass = findViewById(R.id.pwd)       // 注意：XML里 id 是 pwd
        btnLogin = findViewById(R.id.btn_login)
        btnRegister = findViewById(R.id.btn_register)
        tvForget = findViewById(R.id.tv_forget) // 如果 XML 里有这个 ID
    }

    private fun setupListeners() {
        // 登录按钮点击
        btnLogin.setOnClickListener {
            // 直接跳过
            navigateToMain()

            val account = etAccount.text.toString().trim()
            val pass = etPass.text.toString().trim()

            if (validateInput(account, pass)) {
                viewModel.login(account, pass)
            }

        }

        // 注册按钮点击
        btnRegister.setOnClickListener {
            val account = etAccount.text.toString().trim()
            val pass = etPass.text.toString().trim()

            if (validateInput(account, pass)) {
                // 这里可以直接调注册，或者弹窗确认密码
                viewModel.register(account, pass)
            }
        }

        // 忘记密码
        tvForget.setOnClickListener {
            Toast.makeText(this, "请联系管理员重置密码", Toast.LENGTH_SHORT).show()
        }
    }

    private fun validateInput(acc: String, pass: String): Boolean {
        if (acc.isEmpty()) {
            etAccount.error = "请输入账号"
            return false
        }
        if (pass.isEmpty()) {
            etPass.error = "请输入密码"
            return false
        }
        return true
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    when (state) {
                        is AuthUiState.Idle -> {
                            hideLoading()
                        }
                        is AuthUiState.Loading -> {
                            showLoading()
                        }
                        is AuthUiState.Success -> {
                            hideLoading()
                            if (state.isRegister) {
                                Toast.makeText(this@AuthActivity, "注册成功，已自动登录", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(this@AuthActivity, "登录成功", Toast.LENGTH_SHORT).show()
                            }
                            navigateToMain()
                            viewModel.resetState()
                        }
                        is AuthUiState.Error -> {
                            hideLoading()
                            showErrorDialog(state.msg)
                            viewModel.resetState() // 重置状态，避免配置变化再次弹出
                        }
                    }
                }
            }
        }
    }

    private fun navigateToMain() {
        val intent = Intent(this, PatientActivity::class.java)
        startActivity(intent)
        finish() // 销毁登录页，防止返回键回来
        // 添加淡入淡出动画
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    // ================== 辅助 UI 方法 ==================

    private fun showLoading() {
        if (loadingDialog == null) {
            // 创建一个简单的圆形进度条弹窗
            val progressBar = android.widget.ProgressBar(this)
            progressBar.setPadding(30, 30, 30, 30)

            loadingDialog = MaterialAlertDialogBuilder(this)
                .setTitle("正在处理")
                .setView(progressBar)
                .setCancelable(false)
                .create()
        }
        loadingDialog?.show()
    }

    private fun hideLoading() {
        loadingDialog?.dismiss()
    }

    private fun showErrorDialog(msg: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("提示")
            .setMessage(msg)
            .setPositiveButton("确定", null)
            .show()
    }
}