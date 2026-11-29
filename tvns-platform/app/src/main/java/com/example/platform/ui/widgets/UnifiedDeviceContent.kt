package com.example.platform.ui.widgets

import android.graphics.Color
import android.view.View
import android.widget.*
import androidx.lifecycle.ViewModelProvider
import com.example.platform.controller.MainActivity
import com.example.platform.sj01.Sj01Panel
import com.example.platform.viewmodel.DeviceViewModel
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.*

/** App-local device manager. Changing tabs never changes the experiment or BLE connections. */
class UnifiedDeviceContent(private val activity:MainActivity, initialTab:Int, close:()->Unit) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val model=ViewModelProvider(activity)[DeviceViewModel::class.java]
    private val controller get()=activity.tvnsController
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density).toInt()
    private fun column()=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL }
    private fun background()=android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.WHITE);cornerRadius=dp(14).toFloat();setStroke(dp(1),Color.parseColor("#E2E8F0"))
    }
    private fun label(size:Float=13f)=TextView(activity).apply {
        textSize=size;setTextColor(Color.parseColor("#334155"));setPadding(dp(5),dp(5),dp(5),dp(5))
    }
    private fun button(title:String, action:()->Unit)=MaterialButton(activity).apply {
        text=title;isAllCaps=false;textSize=13f;cornerRadius=dp(10)
        minWidth=0;minimumWidth=0;minHeight=0;minimumHeight=0;insetTop=0;insetBottom=0
        gravity=android.view.Gravity.CENTER;setPadding(dp(8),0,dp(8),0)
        val secondary=title=="关闭" || title.startsWith("采集详情")
        val colors=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf())
        val fill=if(secondary)"#E8EEF8" else if(title=="停止采集")"#BE123C" else "#2563EB"
        backgroundTintList=android.content.res.ColorStateList(colors,intArrayOf(Color.parseColor("#E2E8F0"),Color.parseColor(fill)))
        setTextColor(android.content.res.ColorStateList(colors,intArrayOf(Color.parseColor("#94A3B8"),if(secondary)Color.parseColor("#1D4ED8") else Color.WHITE)))
        setOnClickListener { action() }
    }
    val view=column().apply { setPadding(dp(12),dp(12),dp(12),dp(10));setBackgroundColor(Color.parseColor("#F8FAFC")) }
    private val wrist=column()
    private val stim=column()
    private val tabs=mutableListOf<MaterialButton>()
    var selectedTab=0
        private set
    private val wristState=label(22f)
    private val wristInfo=label()
    private val wristDetail=label(11f).apply { visibility=View.GONE }
    private lateinit var detailToggle:MaterialButton
    private val stimName=label()
    private val stimFrame=FrameLayout(activity)
    private var panel:Sj01Panel.EmbeddedPanel?=null
    private val empty=label(15f).apply { text="连接刺激设备后显示状态控制与模式管理";gravity=android.view.Gravity.CENTER }
    private var disconnecting=false
    private var disposed=false
    private val wristConnect=button("连接腕表") {
        if(!controller.isLoopOwned && !activity.isWristbandCollecting()) {
            if(model.device1Connected.value==true)activity.disconnectWristband() else activity.connectECGDevice()
        }
    }
    private val collect=button("开始采集") {
        if(model.device1Connected.value==true && !activity.isWristbandCollecting() && !controller.isLoopOwned)activity.ctrlECGCollect(true)
    }
    private val stopCollect=button("停止采集") {
        if(activity.isWristbandCollecting() && !controller.isLoopOwned)activity.ctrlECGCollect(false)
    }
    private val stimConnect=button("连接刺激设备") {
        if(controller.isLoopOwned || disconnecting)return@button
        if(controller.status.value==null)activity.connectVNSDevice()
        else if(!controller.isLoopOwned && !disconnecting)scope.launch {
            disconnecting=true;render()
            try { activity.disconnectStimulatorConfirmed() }
            catch(e:Exception) { if(e !is CancellationException)Toast.makeText(activity,e.message,Toast.LENGTH_LONG).show() }
            finally { disconnecting=false;render() }
        }
    }
    init {
        view.addView(label(21f).apply { text="设备管理";setTypeface(null,android.graphics.Typeface.BOLD) })
        val row=LinearLayout(activity)
        listOf("腕表","刺激设备").forEachIndexed { i,title ->
            val tab=button(title) { selectTab(i) };tabs+=tab
            row.addView(tab,LinearLayout.LayoutParams(0,dp(42),1f).apply { marginStart=dp(2);marginEnd=dp(2) })
        }
        view.addView(row)
        val frame=FrameLayout(activity).apply { addView(wrist);addView(stim) }
        view.addView(frame,LinearLayout.LayoutParams(-1,0,1f).apply { topMargin=dp(8) })
        val card=column().apply {
            background=background();setPadding(dp(10),dp(10),dp(10),dp(10))
            addView(LinearLayout(activity).apply {
                gravity=android.view.Gravity.CENTER_VERTICAL
                addView(wristState,LinearLayout.LayoutParams(0,-2,1f))
                addView(wristConnect,LinearLayout.LayoutParams(dp(104),dp(40)).apply { marginStart=dp(8) })
            })
            addView(wristInfo)
        }
        wrist.addView(card)
        detailToggle=button("采集详情 ▾") {
            val expanded=wristDetail.visibility!=View.VISIBLE
            wristDetail.visibility=if(expanded)View.VISIBLE else View.GONE
            detailToggle.text=if(expanded)"收起详情 ▴" else "采集详情 ▾"
        }
        wrist.addView(detailToggle,LinearLayout.LayoutParams(-1,dp(36)).apply { topMargin=dp(8) })
        wrist.addView(wristDetail)
        wrist.addView(View(activity),LinearLayout.LayoutParams(1,0,1f))
        wrist.addView(LinearLayout(activity).apply {
            addView(collect,LinearLayout.LayoutParams(0,dp(44),1f).apply { marginEnd=dp(4) })
            addView(stopCollect,LinearLayout.LayoutParams(0,dp(44),1f).apply { marginStart=dp(4) })
        },LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8);bottomMargin=dp(4) })
        stim.addView(LinearLayout(activity).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(stimName,LinearLayout.LayoutParams(0,-2,1f))
            addView(stimConnect,LinearLayout.LayoutParams(dp(128),dp(38)))
        })
        stim.addView(stimFrame,LinearLayout.LayoutParams(-1,0,1f))
        view.addView(button("关闭") { close() },LinearLayout.LayoutParams(-1,dp(42)).apply { topMargin=dp(8) })
        selectTab(initialTab);render()
        scope.launch { while(isActive) { render();delay(500) } }
    }
    fun selectTab(index:Int) {
        val tab=index.coerceIn(0,1)
        selectedTab=tab
        wrist.visibility=if(tab==0)View.VISIBLE else View.GONE
        stim.visibility=if(tab==1)View.VISIBLE else View.GONE
        tabs.forEachIndexed { i,b ->
            b.backgroundTintList=android.content.res.ColorStateList.valueOf(Color.parseColor(if(i==tab)"#2563EB" else "#E8EEF8"))
            b.setTextColor(if(i==tab)Color.WHITE else Color.parseColor("#1D4ED8"));b.isSelected=i==tab
        }
        activity.getSharedPreferences("device_floating_entry",0).edit().putInt("tab",tab).apply()
    }
    private fun render() {
        if(disposed)return
        val connected=model.device1Connected.value==true
        val collecting=activity.isWristbandCollecting()
        val owned=controller.isLoopOwned
        wristState.text=if(collecting)"正在采集 ECG" else if(connected)"腕表已连接" else "腕表未连接"
        wristInfo.text="${model.device1Name.value ?: "腕表采集设备"}\n${model.wristbandStatus.value ?: "等待连接"}"+
            if(owned)"\n闭环正在使用腕表，结束闭环后可停止采集或断开。" else if(collecting)"\n采集中；如需断开，请先停止采集。" else ""
        wristDetail.text=listOf(model.wristbandEcgStatistics.value,model.wristbandStatistics.value,model.wristbandRecordingStatus.value).filterNotNull().joinToString("\n")
        wristConnect.text=if(connected)"断开" else "连接腕表";wristConnect.isEnabled=!owned && !collecting
        connectionStyle(wristConnect,connected)
        collect.isEnabled=connected && !collecting && !owned
        stopCollect.isEnabled=connected && collecting && !owned
        val ready=controller.status.value!=null
        stimName.text="${model.device2Name.value ?: "刺激设备"} · ${if(ready)"已连接" else "未连接"}"
        stimConnect.text=if(disconnecting)"正在断开…" else if(ready)"断开连接" else "连接设备"
        connectionStyle(stimConnect,ready)
        stimConnect.isEnabled=!owned && !disconnecting
        if(ready && panel==null) {
            stimFrame.removeAllViews();panel=Sj01Panel.createEmbedded(activity,controller)
            stimFrame.addView(panel!!.view,FrameLayout.LayoutParams(-1,-1))
        } else if(!ready && (panel!=null || empty.parent==null)) {
            panel?.dispose?.invoke();panel=null;stimFrame.removeAllViews()
            stimFrame.addView(empty,FrameLayout.LayoutParams(-1,-1))
        }
    }
    private fun connectionStyle(button:MaterialButton, connected:Boolean) {
        if(button.tag==connected)return
        button.tag=connected
        val states=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf())
        button.backgroundTintList=android.content.res.ColorStateList(states,intArrayOf(Color.parseColor("#E2E8F0"),Color.parseColor(if(connected)"#FFF1F2" else "#2563EB")))
        button.setTextColor(android.content.res.ColorStateList(states,intArrayOf(Color.parseColor("#94A3B8"),if(connected)Color.parseColor("#BE123C") else Color.WHITE)))
    }
    fun dispose() { disposed=true;panel?.dispose?.invoke();panel=null;scope.cancel() }
}
