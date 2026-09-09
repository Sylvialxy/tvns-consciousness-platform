package com.example.platform.controller

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.platform.R
import com.example.platform.ui.SimpleActionAdapter
import com.example.platform.viewmodel.CourseViewModel

class CourseActivity : AppCompatActivity() {

    private val viewModel: CourseViewModel by viewModels()
    private lateinit var adapter: SimpleActionAdapter

    // 记录当前正在上传的 ID
    private var pendingUploadSessionId: Long = -1

    // 文件选择器注册
    private val filePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && pendingUploadSessionId != -1L) {
            viewModel.uploadEcgFile(this, pendingUploadSessionId, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_course)

        val courseId = intent.getLongExtra("COURSE_ID", -1)
        setupRecyclerView()

        viewModel.loadSessions(courseId)

        lifecycleScope.launchWhenStarted {
            viewModel.sessions.collect { adapter.submitList(it) }
        }

        lifecycleScope.launchWhenStarted {
            viewModel.uiEvent.collect { Toast.makeText(this@CourseActivity, it, Toast.LENGTH_SHORT).show() }
        }

        findViewById<View>(R.id.toolbar).setOnClickListener { finish() }
    }

    private fun setupRecyclerView() {
        val recycler = findViewById<RecyclerView>(R.id.recycler_sessions)
        recycler.layoutManager = LinearLayoutManager(this)

        adapter = SimpleActionAdapter(
            onStartClick = { session ->
                // === 核心：跳转到主界面开始干预 ===
                val intent = Intent(this, MainActivity::class.java)
                intent.putExtra("SESSION_ID", session.id)
                intent.putExtra("PARAM_CONFIG", "default_strategy") // 传递参数
                startActivity(intent)
            },
            onUploadClick = { session ->
                // 启动文件选择
                pendingUploadSessionId = session.id
                filePicker.launch("*/*") // 限制文件类型
            },
            onReportClick = { session ->
                // 查看报告
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(session.reportUrl))
                startActivity(intent)
            }
        )
        recycler.adapter = adapter
    }
}