package com.example.platform.sj01

import android.content.res.ColorStateList
import android.graphics.Color
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip

/** Explicit palettes keep controls legible regardless of the host theme's surface colors. */
object Sj01ControlStyle {
    enum class Tone(val color: String) {
        PRIMARY("#2456A6"), START("#166534"), STOP("#B3261E"), SECONDARY("#475569")
    }

    fun button(button: MaterialButton, tone: Tone = Tone.PRIMARY) {
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        val active = Color.parseColor(tone.color)
        val text = ColorStateList(states, intArrayOf(Color.parseColor("#526174"), Color.WHITE))
        button.apply {
            backgroundTintList = ColorStateList(states, intArrayOf(Color.parseColor("#E2E8F0"), active))
            setTextColor(text)
            iconTint = text
            strokeColor = ColorStateList(states, intArrayOf(Color.parseColor("#94A3B8"), active))
            strokeWidth = resources.displayMetrics.density.toInt().coerceAtLeast(1)
            cornerRadius = (8 * resources.displayMetrics.density).toInt()
            rippleColor = ColorStateList.valueOf(Color.parseColor("#33FFFFFF"))
            alpha = 1f
        }
    }

    fun chip(chip: Chip) {
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked), intArrayOf())
        chip.apply {
            chipBackgroundColor = ColorStateList(states, intArrayOf(Color.parseColor("#E2E8F0"),
                Color.parseColor("#2456A6"), Color.parseColor("#E5EAF1")))
            setTextColor(ColorStateList(states, intArrayOf(Color.parseColor("#526174"),
                Color.WHITE, Color.parseColor("#334155"))))
            chipStrokeColor = ColorStateList(states, intArrayOf(Color.parseColor("#94A3B8"),
                Color.parseColor("#2456A6"), Color.parseColor("#64748B")))
            chipStrokeWidth = resources.displayMetrics.density
            checkedIconTint = ColorStateList.valueOf(Color.WHITE)
        }
    }
}
