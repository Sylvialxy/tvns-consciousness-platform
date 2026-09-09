package com.example.platform.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.platform.R
import com.example.platform.controller.PatientActivity
import com.example.platform.ui.SimplePatientAdapter
import com.example.platform.viewmodel.PatientViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class PatientListFragment : Fragment() {

    private val viewModel: PatientViewModel by activityViewModels() // 共享 Activity 的 ViewModel

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_patient_list, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val recyclerView = view.findViewById<RecyclerView>(R.id.recycler_patients)
        recyclerView.layoutManager = LinearLayoutManager(context)

        // 简单的 Adapter 实现 (仅作逻辑演示，需自行完善 ViewHolder)
        val adapter = SimplePatientAdapter { patient ->
            (activity as? PatientActivity)?.navigateToDetail(patient)
        }
        recyclerView.adapter = adapter

        // 观察数据
        lifecycleScope.launchWhenStarted {
            viewModel.patients.collect { adapter.submitList(it) }
        }

        // FAB 点击新增
        view.findViewById<View>(R.id.fab_add_patient).setOnClickListener {
            showAddPatientDialog()
        }

        (activity as? AppCompatActivity)?.supportActionBar?.title = "受试者管理"
    }

    private fun showAddPatientDialog() {
        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_add_patient, null)

        // 获取控件
        val etName = dialogView.findViewById<EditText>(R.id.et_input_name)
        val etAge = dialogView.findViewById<EditText>(R.id.et_input_age)
        val rgGender = dialogView.findViewById<RadioGroup>(R.id.rg_gender)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("录入新受试者")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text.toString().trim()
                val ageStr = etAge.text.toString().trim()

                // 获取选中的性别
                val gender = if (rgGender.checkedRadioButtonId == R.id.rb_male) "男" else "女"

                if (name.isNotEmpty() && ageStr.isNotEmpty()) {
                    val age = ageStr.toIntOrNull() ?: 0
                    viewModel.addPatient(name, gender, age, "待诊断")
                    Toast.makeText(context, "添加成功", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "请补全信息", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}