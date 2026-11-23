package com.example.platform.ui.widgets

import android.content.Context
import android.util.AttributeSet
import android.graphics.Color
import android.widget.LinearLayout
import android.widget.TextView
import android.view.Gravity
import com.google.android.material.button.MaterialButton

/** Displays acknowledged device levels only; taps request one level without optimistic updates. */
class IntensityStepperView @JvmOverloads constructor(context:Context,attrs:AttributeSet?=null):LinearLayout(context,attrs) {
    private val minus=MaterialButton(context)
    private val plus=MaterialButton(context)
    private val label=TextView(context)
    private var actual:Int?=null
    private var maximum=20
    private var pending=false
    var onIntensityChangeListener:((Float)->Unit)?=null
    init {
        gravity=Gravity.CENTER_VERTICAL;orientation=HORIZONTAL
        val dp=resources.displayMetrics.density
        setPadding((8*dp).toInt(),0,(8*dp).toInt(),0)
        setBackgroundColor(Color.WHITE)
        listOf(minus,plus).forEach {
            it.isAllCaps=false;it.textSize=20f
            it.setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(Color.rgb(100,116,139),Color.rgb(29,78,216))))
            it.minWidth=0;it.minimumWidth=0;it.setPadding(0,0,0,0)

            it.backgroundTintList=android.content.res.ColorStateList.valueOf(Color.rgb(219,234,254))
            it.cornerRadius=(10*dp).toInt()
        }
        minus.text="−";plus.text="＋"
        label.textSize=15f;label.gravity=Gravity.CENTER;label.setTextColor(Color.rgb(30,41,59))
        addView(minus,LayoutParams((48*dp).toInt(),(48*dp).toInt()))
        addView(label,LayoutParams(0,(56*dp).toInt(),1f))
        addView(plus,LayoutParams((48*dp).toInt(),(48*dp).toInt()))
        minus.setOnClickListener { request(-1) };plus.setOnClickListener { request(1) }
        render()
    }
    private fun request(delta:Int) {
        val target=(actual ?: return)+delta
        if(pending || !isEnabled || target !in 0..maximum)return
        pending=true;render();onIntensityChangeListener?.invoke(target.toFloat())
    }
    fun setIntensity(value:Float?) { actual=value?.toInt();render() }
    fun setMaximum(value:Int) { maximum=value;render() }
    fun setPending(value:Boolean) { pending=value;render() }
    fun getIntensity():Float=actual?.toFloat() ?: 0f
    override fun setEnabled(enabled:Boolean) { super.setEnabled(enabled);render() }
    private fun render() {
        label.text=if(actual==null) "设备实际 — 档 · 未连接" else if(pending) "设备实际 $actual 档\n调档中 · 等待确认" else "设备实际 $actual 档"
        minus.isEnabled=isEnabled && !pending && (actual ?: 0)>0
        plus.isEnabled=isEnabled && !pending && actual!=null && actual!!<maximum
    }
}
