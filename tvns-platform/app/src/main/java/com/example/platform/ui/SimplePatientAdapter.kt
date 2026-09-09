package com.example.platform.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.platform.R
import com.example.platform.logic.Patient


class SimplePatientAdapter(
    private val onItemClick: (Patient) -> Unit
) : ListAdapter<Patient, SimplePatientAdapter.PatientViewHolder>(PatientDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PatientViewHolder {
        // 加载 item_patient_card.xml 布局
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_patient_card, parent, false)
        return PatientViewHolder(view, onItemClick)
    }

    override fun onBindViewHolder(holder: PatientViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    // ViewHolder 负责持有视图引用并绑定数据
    class PatientViewHolder(
        itemView: View,
        private val onItemClick: (Patient) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {

        // 获取 XML 中的控件引用
        private val tvName: TextView = itemView.findViewById(R.id.tv_name)
        private val tvMeta: TextView = itemView.findViewById(R.id.tv_meta)
        private val tvDiagnosis: TextView = itemView.findViewById(R.id.tv_diagnosis)
        // iv_avatar 暂时使用默认图，如果后续有图片加载库(Glide/Coil)，在这里处理

        fun bind(patient: Patient) {
            tvName.text = patient.name

            // 拼接基础信息： "男 | 34岁"
            tvMeta.text = "${patient.gender} | ${patient.age}岁"

            // 诊断标签
            tvDiagnosis.text = patient.diagnosis

            // 设置整个卡片的点击事件
            itemView.setOnClickListener {
                onItemClick(patient)
            }
        }
    }

    // DiffUtil 回调：用于计算新旧列表差异，实现高效动画刷新
    class PatientDiffCallback : DiffUtil.ItemCallback<Patient>() {
        override fun areItemsTheSame(oldItem: Patient, newItem: Patient): Boolean {
            // 判断是否是同一个对象（通常比较 ID）
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: Patient, newItem: Patient): Boolean {
            // 判断内容是否发生变化（用于决定是否需要重新渲染 UI）
            return oldItem == newItem
        }
    }
}