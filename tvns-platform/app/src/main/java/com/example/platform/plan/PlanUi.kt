package com.example.platform.plan

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.example.platform.sj01.Sj01ControlStyle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/** Shared visual language. These helpers never read or change stimulation state. */
object PlanUi {
    data class Workspace(val root: LinearLayout, val body: LinearLayout, val footer: LinearLayout)
    fun workspace(context: Context): Workspace {
        val body = column(context).apply {
            setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 8))
        }
        val root = column(context).apply {
            setBackgroundColor(canvas)
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val footer = column(context).apply {
            setPadding(dp(context, 18), dp(context, 8), dp(context, 18), dp(context, 10))
            background = surface(context, Color.WHITE, 0, border); elevation = dp(context, 5).toFloat()
        }
        root.addView(footer, LinearLayout.LayoutParams(-1, -2))
        return Workspace(root, body, footer)
    }
    val ink = Color.parseColor("#19364A")
    val muted = Color.parseColor("#617587")
    val primary = Color.parseColor("#137D87")
    val canvas = Color.parseColor("#F2F6FA")
    val border = Color.parseColor("#DCE5ED")
    fun dp(context: Context, value: Int) = (context.resources.displayMetrics.density * value).toInt()
    fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun surface(context: Context, color: Int = Color.WHITE, radius: Int = 12, outline: Int? = null) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(context, radius).toFloat()
            if (outline != null) setStroke(dp(context, 1).coerceAtLeast(1), outline)
        }
    fun screen(context: Context): Pair<ScrollView, LinearLayout> {
        val body = ContentColumn(context).apply {
            orientation = LinearLayout.VERTICAL
            val side = if (context.resources.configuration.screenWidthDp >= 600) 24 else 18
            setPadding(dp(context, side), dp(context, 22), dp(context, side), dp(context, 32))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        }
        val frame = FrameLayout(context).apply { addView(body) }
        val scroll = ScrollView(context).apply {
            isFillViewport = true; setBackgroundColor(canvas); isVerticalScrollBarEnabled = false
            clipToPadding = false; addView(frame, FrameLayout.LayoutParams(-1, -2))
        }
        return scroll to body
    }
    fun text(parent: LinearLayout, value: String, size: Float = 14f, bold: Boolean = false): TextView =
        TextView(parent.context).apply {
            text = value; textSize = size; setTextColor(if (size <= 13f) muted else ink)
            typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
            includeFontPadding = false; setLineSpacing(dp(context, 3).toFloat(), 1.06f)
            setPadding(0, dp(context, 4), 0, dp(context, 6))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
    fun header(parent: LinearLayout, title: String, subtitle: String, eyebrow: String = "外周神经刺激研究") {
        text(parent, title, 23f, true).apply { setPadding(0, dp(context, 2), 0, dp(context, 4)) }
        text(parent, subtitle, 13f).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { bottomMargin = dp(context, 6) }
        }
    }
    fun section(parent: LinearLayout, title: String, subtitle: String? = null) {
        text(parent, title, 17f, true).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { topMargin = dp(context, 12); bottomMargin = dp(context, 3) }
        }
        subtitle?.let { text(parent, it, 13f) }
    }
    fun card(parent: LinearLayout): LinearLayout {
        val context = parent.context
        val body = column(context).apply { setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10)) }
        val card = MaterialCardView(context).apply {
            radius = dp(context, 16).toFloat(); cardElevation = dp(context, 1).toFloat()
            strokeColor = border; strokeWidth = dp(context, 1).coerceAtLeast(1)
            setCardBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 8); topMargin = dp(context, 2) }
            addView(body)
        }
        parent.addView(card); return body
    }
    fun badge(parent: LinearLayout, label: String, tint: Int = primary): TextView =
        text(parent, label, 11f, true).apply {
            setTextColor(tint)
            background = surface(context, Color.argb(18, Color.red(tint), Color.green(tint), Color.blue(tint)), 6)
            setPadding(dp(context, 9), dp(context, 5), dp(context, 9), dp(context, 5))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(context, 8); bottomMargin = dp(context, 5) }
        }
    fun note(parent: LinearLayout, value: String): TextView = text(parent, value, 12f).apply {
        background = surface(context, Color.parseColor("#EAF2F6"), 10)
        setPadding(dp(context, 10), dp(context, 7), dp(context, 10), dp(context, 7))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 6); bottomMargin = dp(context, 6) }
    }
    fun button(parent: LinearLayout, label: String, tone: Sj01ControlStyle.Tone = Sj01ControlStyle.Tone.SECONDARY,
        action: () -> Unit): MaterialButton = MaterialButton(parent.context).apply {
        text = label; textSize = 14f; isAllCaps = false; minWidth = 0
        minimumHeight = dp(context, 48); minHeight = dp(context, 48)
        insetTop = dp(context, 3); insetBottom = dp(context, 3)
        setPadding(dp(context, 12), paddingTop, dp(context, 12), paddingBottom)
        Sj01ControlStyle.button(this, tone)
        layoutParams = if (parent.orientation == LinearLayout.HORIZONTAL) LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = dp(context, 6); topMargin = dp(context, 4)
        } else LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 4) }
        setOnClickListener { action() }; parent.addView(this)
    }
    fun input(parent: LinearLayout, label: String, value: String = "", number: Boolean = false): TextInputEditText {
        val box = TextInputLayout(parent.context).apply {
            hint = label; boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(dp(context, 10).toFloat(), dp(context, 10).toFloat(), dp(context, 10).toFloat(), dp(context, 10).toFloat())
            boxStrokeColor = primary; defaultHintTextColor = ColorStateList.valueOf(muted)
            hintTextColor = ColorStateList.valueOf(primary); setBoxBackgroundColor(Color.WHITE)
            boxStrokeWidth = dp(context, 1).coerceAtLeast(1)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10); bottomMargin = dp(context, 4) }
        }
        val edit = TextInputEditText(parent.context).apply {
            background = null
            setText(value); textSize = 14f; setTextColor(ink); maxLines = 3
            minimumHeight = dp(context, 54); setPadding(dp(context, 14), dp(context, 14), dp(context, 14), dp(context, 14))
            if (number) { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; maxLines = 1 }
        }
        box.addView(edit, LinearLayout.LayoutParams(-1, -2)); parent.addView(box); return edit
    }
    fun spinner(parent: LinearLayout, label: String, items: List<String>, selected: Int = 0, choose: (Int) -> Unit): Spinner {
        if (label.isNotEmpty()) text(parent, label, 12f, true)
        val adapter = object : ArrayAdapter<String>(parent.context, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    setTextColor(ink); textSize = 14f; setPadding(dp(context, 12), dp(context, 14), dp(context, 28), dp(context, 14))
                    maxLines = 2
                }
            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getDropDownView(position, convertView, parent) as TextView).apply {
                    setTextColor(ink); setBackgroundColor(Color.WHITE); textSize = 14f
                    setPadding(dp(context, 14), dp(context, 14), dp(context, 14), dp(context, 14))
                }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val frame = FrameLayout(parent.context).apply {
            background = surface(context, Color.parseColor("#F8FAFC"), 10, border)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 6) }
        }
        val spinner = Spinner(parent.context).apply {
            this.adapter = adapter; setSelection(selected.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
            minimumHeight = dp(context, 50)
            backgroundTintList = ColorStateList.valueOf(primary)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, view: View?, position: Int, id: Long) { choose(position) }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
        }
        frame.addView(spinner, FrameLayout.LayoutParams(-1, -2))
        parent.addView(frame); return spinner
    }
    fun row(parent: LinearLayout) = LinearLayout(parent.context).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    fun columns(parent: LinearLayout, count: Int): List<LinearLayout> {
        val row = row(parent)
        return (0 until count).map { index ->
            column(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index > 0) marginStart = dp(context, 8)
                    if (index < count - 1) marginEnd = dp(context, 8)
                }
                row.addView(this)
            }
        }
    }
    fun tabs(parent: LinearLayout, labels: List<String>, pages: List<View>, selected: Int = 0) {
        val bar = row(parent)
        val buttons = mutableListOf<MaterialButton>()
        fun select(index: Int) {
            pages.forEachIndexed { i, page -> page.visibility = if (i == index) View.VISIBLE else View.GONE }
            buttons.forEachIndexed { i, button ->
                Sj01ControlStyle.button(button, if (i == index) Sj01ControlStyle.Tone.PRIMARY else Sj01ControlStyle.Tone.SECONDARY)
                button.isSelected = i == index
            }
        }
        labels.forEachIndexed { i, label -> buttons.add(button(bar, label) { select(i) }) }
        select(selected.coerceIn(0, pages.lastIndex))
    }
    /** Pages long lists without making the workspace itself scroll. */
    fun pager(parent: LinearLayout, count: Int, pageSize: Int, initialPage: Int = 0, onPageChanged: (Int) -> Unit = {}, render: (LinearLayout, IntRange) -> Unit) {
        val content = column(parent.context)
        parent.addView(content)
        val navigation = row(parent)
        val last = ((count - 1).coerceAtLeast(0)) / pageSize
        var page = initialPage.coerceIn(0, last)
        lateinit var previous: MaterialButton
        lateinit var next: MaterialButton
        val label = TextView(parent.context).apply { gravity = Gravity.CENTER; setTextColor(muted); textSize = 12f }
        fun refresh() {
            content.removeAllViews()
            onPageChanged(page)
            render(content, (page * pageSize) until minOf(count, (page + 1) * pageSize))
            label.text = "${page + 1} / ${last + 1}"
            previous.isEnabled = page > 0; next.isEnabled = page < last
        }
        previous = button(navigation, "上一页") { page--; refresh() }
        navigation.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        next = button(navigation, "下一页") { page++; refresh() }
        navigation.visibility = if (count > pageSize) View.VISIBLE else View.GONE
        refresh()
    }
    fun stat(parent: LinearLayout, value: String, label: String): TextView {
        val number = text(parent, value, 25f, true).apply { setTextColor(ink); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        text(parent, label, 11f)
        return number
    }
    fun time(seconds: Long): String = "%d:%02d".format(seconds / 60, seconds % 60)
}

/** Keeps tablet forms readable in portrait and landscape without restricting smaller screens. */
class ContentColumn @JvmOverloads constructor(context: Context, attrs: android.util.AttributeSet? = null) : LinearLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtMost(PlanUi.dp(context, 960))
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
    }
}
