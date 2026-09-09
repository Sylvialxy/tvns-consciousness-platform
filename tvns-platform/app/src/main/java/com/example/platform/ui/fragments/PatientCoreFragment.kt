package com.example.platform.ui.fragments

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.platform.R
import com.example.platform.controller.CourseActivity
import com.example.platform.ui.SimpleCourseAdapter
import com.example.platform.viewmodel.PatientViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class PatientCoreFragment : Fragment() {

    private val viewModel: PatientViewModel by activityViewModels()
    private var patientId: Long = 0

    // 伴生对象用于传参
    companion object {
        fun newInstance(id: Long, name: String, age: Int, gender: String, diag: String): PatientCoreFragment {
            val fragment = PatientCoreFragment()
            val args = Bundle()
            args.putLong("id", id)
            args.putString("name", name)
            args.putInt("age", age)
            args.putString("gender", gender)
            args.putString("diag", diag)
            fragment.arguments = args
            return fragment
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_patient_core, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val args = arguments ?: return
        patientId = args.getLong("id")

        // 1. 绑定个人信息
        view.findViewById<TextView>(R.id.tv_detail_name).text = args.getString("name")
        view.findViewById<TextView>(R.id.tv_detail_info).text =
            "${args.getString("gender")} | ${args.getInt("age")}岁 | 诊断: ${args.getString("diag")}"

        // 2. 初始化疗程列表
        val recycler = view.findViewById<RecyclerView>(R.id.recycler_courses)
        recycler.layoutManager = LinearLayoutManager(context)

        val adapter = SimpleCourseAdapter { course ->
            // 点击疗程，跳转到具体的“会话时间轴 Activity” (这是之前完成的功能)
            val intent = Intent(context, CourseActivity::class.java)
            intent.putExtra("course_id", course.id)
            startActivity(intent)
            Toast.makeText(context, "进入疗程: ${course.name}", Toast.LENGTH_SHORT).show()
        }
        recycler.adapter = adapter

        // 3. 加载数据
        viewModel.loadCourses(patientId)
        lifecycleScope.launchWhenStarted {
            viewModel.courses.collect { adapter.submitList(it) }
        }

        // 4. 新建疗程
        view.findViewById<View>(R.id.btn_create_course).setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("新建标准疗程")
                .setMessage("确定要为该受试者创建新的6次标准干预疗程吗？")
                .setPositiveButton("创建") { _, _ ->
                    viewModel.createCourse(patientId)
                    Toast.makeText(context, "疗程已创建", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }
}