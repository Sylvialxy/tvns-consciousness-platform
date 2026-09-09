package com.example.platform.controller

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.platform.R
import com.example.platform.logic.LocalManager
import com.example.platform.logic.Patient
import com.example.platform.ui.fragments.PatientCoreFragment
import com.example.platform.ui.fragments.PatientListFragment

import com.google.android.material.dialog.MaterialAlertDialogBuilder

class PatientActivity : AppCompatActivity() {

    private lateinit var localManager: LocalManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_patient)

        // 1. 初始化 SessionManager
        localManager = LocalManager(this)

        // 2. 检查登录状态 (防止未登录直接进入此页面)
        if (!localManager.isLoggedIn()) {
            // performLogout() // 如果没登录数据，直接踢回登录页
            // return
        }

        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        // 设置 Toolbar 标题
        supportActionBar?.title = "受试者管理"
        // 设置 Toolbar 副标题：显示当前登录用户
        // supportActionBar?.subtitle = "操作员: ${localManager.getUsername()}"

        toolbar.setNavigationOnClickListener { onBackPressed() }

        // 初始加载列表 Fragment
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, PatientListFragment())
                .commit()
        }

        // 监听回退栈变化，用于动态修改 Toolbar 标题
        supportFragmentManager.addOnBackStackChangedListener {
            if (supportFragmentManager.backStackEntryCount == 0) {
                supportActionBar?.title = "受试者管理"
                supportActionBar?.setDisplayHomeAsUpEnabled(false) // 列表页不显示返回箭头
            } else {
                supportActionBar?.setDisplayHomeAsUpEnabled(true) // 详情页显示返回箭头
            }
        }
    }

    // --- 菜单逻辑开始 ---

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_patient_activity, menu)

        val userItem = menu?.findItem(R.id.action_user_info)
        val actionView = userItem?.actionView

        if (actionView != null) {
            val tvName = actionView.findViewById<TextView>(R.id.tv_user_name)
            //tvName.text = localManager.getUsername()

            // === 修改处：点击显示底部面板 ===
            actionView.setOnClickListener {
                showProfileBottomSheet()
            }
        }
        return true
    }

    // 显示底部面板的方法
    private fun showProfileBottomSheet() {
        val bottomSheetDialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        // 绑定布局
        val view = layoutInflater.inflate(R.layout.layout_profile_bottom_sheet, null)
        bottomSheetDialog.setContentView(view)

        // 设置数据
        val tvName = view.findViewById<TextView>(R.id.tv_sheet_name)
        // tvName.text = localManager.getUsername()

        // 绑定退出事件
        view.findViewById<android.view.View>(R.id.btn_sheet_logout).setOnClickListener {
            bottomSheetDialog.dismiss() // 先关闭面板
            showLogoutConfirmDialog()   // 再弹确认框
        }

        bottomSheetDialog.show()
    }

    // 4. 处理菜单点击
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { // 处理 Toolbar 返回箭头
                onBackPressed()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    // --- 业务逻辑 ---

    private fun showLogoutConfirmDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("退出登录")
            .setMessage("确定要注销当前账号吗？")
            .setPositiveButton("退出") { _, _ ->
                performLogout()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun performLogout() {
        // 1. 清除本地保存的状态
        localManager.logout()

        // 2. 跳转回登录页面 (AuthActivity)
        // 假设您的登录 Activity 叫 AuthActivity
        val intent = Intent(this, AuthActivity::class.java)
        // 清空任务栈，防止用户按返回键回到已登出的页面
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)
        finish()
    }

    fun navigateToDetail(patient: Patient) {
        val fragment = PatientCoreFragment.newInstance(
            patient.id, patient.name, patient.age, patient.gender, patient.diagnosis
        )

        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                android.R.anim.slide_in_left, android.R.anim.slide_out_right,
                android.R.anim.slide_in_left, android.R.anim.slide_out_right
            )
            .replace(R.id.fragment_container, fragment)
            .addToBackStack(null)
            .commit()

        supportActionBar?.title = "${patient.name} 的档案"
        supportActionBar?.setDisplayHomeAsUpEnabled(true) // 确保进入详情页显示返回箭头
    }
}