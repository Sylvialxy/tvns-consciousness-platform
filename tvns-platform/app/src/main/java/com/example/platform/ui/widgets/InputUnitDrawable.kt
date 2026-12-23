package com.example.platform.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** A non-editable suffix; numeric values remain parseable without stripping units. */
class InputUnitDrawable(context: Context, private val unit: String) : Drawable() {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=Color.parseColor("#64748B")
        textSize=12*context.resources.displayMetrics.scaledDensity
    }
    private val width=paint.measureText(unit).toInt()+2
    private val height=(paint.fontMetrics.bottom-paint.fontMetrics.top).toInt()+2
    init { setBounds(0,0,width,height) }
    override fun getIntrinsicWidth()=width
    override fun getIntrinsicHeight()=height
    override fun draw(canvas: Canvas) { canvas.drawText(unit,bounds.left.toFloat(),bounds.top-paint.fontMetrics.top,paint) }
    override fun setAlpha(alpha: Int) { paint.alpha=alpha;invalidateSelf() }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter=filter;invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.TRANSLUCENT
}
