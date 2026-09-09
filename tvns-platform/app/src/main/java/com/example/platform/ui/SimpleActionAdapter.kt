package com.example.platform.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.platform.R
import com.example.platform.logic.SessionDto
import com.example.platform.logic.SessionStatus
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip

class SimpleActionAdapter(
    private val onStartClick: (SessionDto) -> Unit,
    private val onUploadClick: (SessionDto) -> Unit,
    private val onReportClick: (SessionDto) -> Unit
) : ListAdapter<SessionDto, SimpleActionAdapter.ViewHolder>(SessionDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        // 确保这里的 layout 文件名与你项目中的一致
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_session_action, parent, false)
        return ViewHolder(view, onStartClick, onUploadClick, onReportClick)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ViewHolder(
        view: View,
        private val onStartClick: (SessionDto) -> Unit,
        private val onUploadClick: (SessionDto) -> Unit,
        private val onReportClick: (SessionDto) -> Unit
    ) : RecyclerView.ViewHolder(view) {

        private val tvIndex: TextView = view.findViewById(R.id.tv_index_circle)
        private val tvDate: TextView = view.findViewById(R.id.tv_date)
        private val chipStatus: Chip = view.findViewById(R.id.chip_status)
        private val btnStart: Button = view.findViewById(R.id.btn_start)
        private val btnUpload: Button = view.findViewById(R.id.btn_upload)
        private val btnReport: Button = view.findViewById(R.id.btn_report)

        // 更安全的方式：如果根布局就是 CardView，直接转换 itemView
        // 或者给 XML 中的 CardView 加 ID (如 android:id="@+id/card_root")
        private val card: MaterialCardView = view as MaterialCardView

        fun bind(item: SessionDto) {
            val context = itemView.context

            tvIndex.text = item.orderIndex.toString()

            // 修复 1: 使用 ContextCompat 替代过时的 getDrawable
            val bgDrawable = if (item.status == SessionStatus.DONE) {
                ContextCompat.getDrawable(context, R.drawable.shape_circle_bg_green)
            } else {
                ContextCompat.getDrawable(context, R.drawable.shape_circle_bg_blue)
            }
            tvIndex.background = bgDrawable

            tvDate.text = item.executionDate ?: "未开始"

            // 重置状态
            btnStart.visibility = View.GONE
            btnUpload.visibility = View.GONE
            btnReport.visibility = View.GONE
            card.alpha = 1.0f
            // 确保 Card 可点击 (如果之前的状态禁用了它)
            card.isEnabled = true

            // 修复 2: 使用 helper 方法设置 Chip 背景色
            fun setChipColor(bgColorRes: Int, textColorHex: String) {
                val colorStateList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, bgColorRes)
                )
                chipStatus.chipBackgroundColor = colorStateList
                chipStatus.setTextColor(Color.parseColor(textColorHex))
            }

            when (item.status) {
                SessionStatus.DONE -> {
                    chipStatus.text = "已完成"
                    setChipColor(R.color.medical_green_light, "#2E7D32")
                    btnReport.visibility = View.VISIBLE
                }
                SessionStatus.PENDING -> {
                    chipStatus.text = "待进行"
                    setChipColor(R.color.medical_blue_light, "#006CBA")
                    btnStart.visibility = View.VISIBLE
                }
                SessionStatus.NEED_UPLOAD -> {
                    chipStatus.text = "待上传"
                    setChipColor(R.color.orange_100, "#EF6C00")
                    btnUpload.visibility = View.VISIBLE
                }
                SessionStatus.LOCKED -> {
                    chipStatus.text = "未解锁"
                    setChipColor(R.color.grey_200, "#9E9E9E") // 假设你定义了灰色文字颜色
                    card.alpha = 0.6f
                    card.isEnabled = false // 锁定状态不可点击
                }
            }

            // 点击事件绑定
            // 注意：这里需要检查状态，防止快速点击或锁定状态下的误触
            btnStart.setOnClickListener { onStartClick(item) }
            btnUpload.setOnClickListener { onUploadClick(item) }
            btnReport.setOnClickListener { onReportClick(item) }
        }
    }

    // 修复 3: 补全 DiffCallback
    class SessionDiffCallback : DiffUtil.ItemCallback<SessionDto>() {
        override fun areItemsTheSame(oldItem: SessionDto, newItem: SessionDto): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: SessionDto, newItem: SessionDto): Boolean {
            return oldItem == newItem
        }
    }
}