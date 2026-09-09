package com.example.platform.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.platform.R
import com.example.platform.logic.Course

import com.google.android.material.chip.Chip
import com.google.android.material.progressindicator.LinearProgressIndicator

class SimpleCourseAdapter(
    private val onItemClick: (Course) -> Unit
) : ListAdapter<Course, SimpleCourseAdapter.CourseViewHolder>(CourseDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CourseViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_course_card, parent, false)
        return CourseViewHolder(view, onItemClick)
    }

    override fun onBindViewHolder(holder: CourseViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class CourseViewHolder(
        itemView: View,
        private val onItemClick: (Course) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {

        // 绑定 XML 中的控件
        private val tvName: TextView = itemView.findViewById(R.id.tv_course_name)
        private val tvTime: TextView = itemView.findViewById(R.id.tv_create_time)
        private val chipStatus: Chip = itemView.findViewById(R.id.chip_status)
        private val tvProgressVal: TextView = itemView.findViewById(R.id.tv_progress_value)
        private val progressBar: LinearProgressIndicator = itemView.findViewById(R.id.progress_course)
        private val cardView: View = itemView.findViewById(R.id.card_course)

        fun bind(item: Course) {
            tvName.text = item.name
            tvTime.text = "创建于 ${item.createTime}" // 简单的格式化
            tvProgressVal.text = item.progress

            // 1. 处理进度条逻辑 (解析 "2/6")
            try {
                val parts = item.progress.split("/")
                if (parts.size == 2) {
                    val current = parts[0].trim().toInt()
                    val total = parts[1].trim().toInt()
                    // 防止除零错误
                    val percent = if (total > 0) (current * 100 / total) else 0
                    progressBar.progress = percent
                }
            } catch (e: Exception) {
                progressBar.progress = 0
            }

            // 2. 处理状态样式 (颜色区分)
            if (item.status == "已完成") {
                chipStatus.text = "已完成"
                // 灰色/绿色系
                chipStatus.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#E0E0E0"))
                chipStatus.setTextColor(Color.parseColor("#616161"))
                progressBar.setIndicatorColor(Color.parseColor("#4CAF50")) // 完成变为绿色
            } else {
                chipStatus.text = "进行中"
                // 医疗蓝色系 (与 item_course_card.xml 默认一致)
                chipStatus.chipBackgroundColor = ColorStateList.valueOf(Color.parseColor("#E3F2FD"))
                chipStatus.setTextColor(Color.parseColor("#006CBA"))
                progressBar.setIndicatorColor(Color.parseColor("#006CBA"))
            }

            // 3. 点击事件
            cardView.setOnClickListener {
                onItemClick(item)
            }
        }
    }

    // DiffUtil 用于比对数据，优化列表刷新性能
    class CourseDiffCallback : DiffUtil.ItemCallback<Course>() {
        override fun areItemsTheSame(oldItem: Course, newItem: Course): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: Course, newItem: Course): Boolean {
            return oldItem == newItem
        }
    }
}