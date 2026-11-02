package com.example.platform.sj01

import android.content.res.ColorStateList
import android.graphics.Color
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip

/** Explicit palettes keep controls legible regardless of the host theme's surface colors. */
object Sj01ControlStyle {
    enum class Tone(val color: String) {
        PRIMARY("#137D87"), START("#15765D"), STOP("#B93F48"), SECONDARY("#425E73")
    }

    fun button(button: MaterialButton, tone: Tone = Tone.PRIMARY) {
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        val active = Color.parseColor(tone.color)
        val quiet = tone == Tone.SECONDARY
        val text = ColorStateList(states, intArrayOf(Color.parseColor("#718292"), if (quiet) active else Color.WHITE))
        button.apply {
            backgroundTintList = ColorStateList(states, intArrayOf(Color.parseColor("#EAF0F5"), if (quiet) Color.WHITE else active))
            setTextColor(text)
            iconTint = text
            strokeColor = ColorStateList(states, intArrayOf(Color.parseColor("#D5DFE8"), if (quiet) Color.parseColor("#CBD9E3") else active))
            strokeWidth = resources.displayMetrics.density.toInt().coerceAtLeast(1)
            cornerRadius = (10 * resources.displayMetrics.density).toInt()
            rippleColor = ColorStateList.valueOf(Color.parseColor(if (quiet) "#18137D87" else "#33FFFFFF"))
            elevation = 0f
            alpha = 1f
        }
    }

    fun chip(chip: Chip) {
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked), intArrayOf())
        chip.apply {
            chipBackgroundColor = ColorStateList(states, intArrayOf(Color.parseColor("#E2E8F0"),
                Color.parseColor("#137D87"), Color.parseColor("#EFF4F8")))
            setTextColor(ColorStateList(states, intArrayOf(Color.parseColor("#526174"),
                Color.WHITE, Color.parseColor("#334155"))))
            chipStrokeColor = ColorStateList(states, intArrayOf(Color.parseColor("#94A3B8"),
                Color.parseColor("#137D87"), Color.parseColor("#CBD9E3")))
            chipStrokeWidth = resources.displayMetrics.density
            checkedIconTint = ColorStateList.valueOf(Color.WHITE)
        }
    }
}
