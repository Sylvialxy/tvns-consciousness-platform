package com.example.platform.sj01

import android.graphics.Color
import android.text.InputType
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.example.platform.controller.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object AirCurrentPanel {
    fun show(activity: MainActivity) {
        val controller = activity.tvnsController
        val root=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL;setPadding(24,16,24,16);setBackgroundColor(Color.WHITE) }
        fun label(value:String)=TextView(activity).apply { text=value;setTextColor(Color.parseColor("#0F172A"));root.addView(this) }
        label("仅适用 SJ01-Air-V3 / 3.3.1；当前交接协议不含闭环启停定义。原始码没有mA换算关系。")
        val state=label("正在查询能力…")
        val message=label("请先将设备切换到耳部模式，并断开USB。")
        label("原始DAC码（整数1～65535；0用于停止）")
        val target=EditText(activity).apply { inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL;setText("1");setTextColor(Color.BLACK);root.addView(this) }
        label("单次输出秒数（1～10）")
        val seconds=EditText(activity).apply { inputType=InputType.TYPE_CLASS_NUMBER;setText("2");setTextColor(Color.BLACK);root.addView(this) }
        val dialog=AlertDialog.Builder(activity).setTitle("原始DAC码控制 · 3.3.1").setView(ScrollView(activity).apply { addView(root) }).create()
        val job=SupervisorJob(activity.lifecycleScope.coroutineContext[Job])
        val scope=CoroutineScope(job+Dispatchers.Main.immediate)
        val lock=Mutex()
        var opened=false
        var available=true
        var status:AirCurrentProtocol.Status?=null
        var staged:Int?=null
        var stagedText:String?=null
        var actionBusy=false
        val controls=mutableListOf<Pair<Button,()->Boolean>>()
        fun update() { controls.forEach { (button,predicate)->button.isEnabled=!actionBusy && predicate() } }
        fun display(value:AirCurrentProtocol.Status) {
            status=value
            if(!value.owned || value.code==0) { staged=null;stagedText=null }
            state.text=when {
                value.output -> "${if(value.route==1) "EAR耳部" else "NECK颈部"}输出中 · 原始码${stagedText ?: "待核对"}"
                !value.owned -> "未接管；输出状态以硬件为准"
                value.zero -> "已接管 · 已确认停止并归零"
                value.busy -> "任务准备/运行/收尾中，等待状态确认"
                else -> "已接管 · 暂存码${value.code}（非mA）"
            }
            update()
        }
        fun action(block:suspend ()->Unit) {
            if(actionBusy)return
            actionBusy=true;update()
            scope.launch {
                try { lock.withLock { block() } }
                catch(e:CancellationException){throw e}
                catch(e:Exception){staged=null;message.text=e.message ?: "操作失败；状态待确认"}
                finally {actionBusy=false;update()}
            }
        }
        fun button(text:String, enabled:()->Boolean={opened}, block:()->Unit):Button = Button(activity).apply {
            this.text=text;setTextColor(Color.WHITE);setBackgroundColor(Color.parseColor("#2563EB"));root.addView(this)
            controls+=this to enabled;setOnClickListener{block()}
        }
        button("申请接管",{opened && available && status?.owned!=true}) { action {
            val result=controller.currentRequest(byteArrayOf(1));display(controller.currentRequest(byteArrayOf(0)))
            message.text=if(result.result==6) "请在15秒内开始并完成约2秒的机身Mode键长按；等待设备确认" else "请等待状态查询确认接管"
        } }
        button("− 1码",{opened && !actionBusy}) {
            runCatching { val ua=AirCurrentProtocol.rawCode(target.text.toString());target.setText((ua-1).coerceAtLeast(1).toString()) }.onFailure{message.text=it.message}
        }
        button("＋ 1码",{opened && !actionBusy}) {
            runCatching { val ua=AirCurrentProtocol.rawCode(target.text.toString());target.setText((ua+1).coerceAtMost(65535).toString()) }.onFailure{message.text=it.message}
        }
        button("暂存原始DAC码",{opened && available && status?.owned==true && status?.busy==false}) { action {
            staged=null
            val ua=AirCurrentProtocol.rawCode(target.text.toString())
            val result=controller.currentRequest(AirCurrentProtocol.rawTarget(ua))
            check(result.owned && !result.busy && result.code>0 && result.code==ua) { "暂存结果未确认" }
            display(result);staged=ua;stagedText=ua.toString()
            message.text="原始码${stagedText}已设置；尚未启动"
        } }
        button("启动限时输出",{opened && status?.owned==true && status?.busy==false && staged!=null}) { action {
            val ua=AirCurrentProtocol.rawCode(target.text.toString())
            check(staged==ua) { "目标已改变，请先重新设置" }
            val duration=seconds.text.toString().toIntOrNull()
            require(duration!=null && duration in 1..10) { "输出时长须为1～10秒" }
            try {
                controller.currentRequest(byteArrayOf(3,duration.toByte()))
                staged=null
                message.text="启动任务已接受；等待硬件输出确认"
                display(controller.currentRequest(byteArrayOf(0)))
            } catch(e:Exception) {
                staged=null
                runCatching { display(controller.currentRequest(byteArrayOf(0))) }
                runCatching { controller.currentRequest(AirCurrentProtocol.rawTarget(0)) }
                throw e
            }
        } }
        button("停止并归零") { action { staged=null;controller.currentRequest(AirCurrentProtocol.rawTarget(0));display(controller.currentRequest(byteArrayOf(0)));message.text="等待busy=0、门关闭、波形停止、设定码归零" } }
        button("释放并退出",{true}) { dialog.dismiss() }
        dialog.setOnDismissListener { job.cancel();if(opened)controller.closeCurrentControl() }
        dialog.show();update()
        scope.launch {
            try {
                controller.openCurrentControl();opened=true
                lock.withLock {
                    display(controller.currentRequest(byteArrayOf(0)))
                    available=true;message.text="已读取3.3.1原始DAC状态，请申请接管"
                }
                update()
                var renewed=0L
                while(isActive) {
                    delay(500)
                    if(lock.tryLock()) try {
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(status?.owned==true && now-renewed>=2000) {display(controller.currentRequest(byteArrayOf(5)));renewed=now}
                        display(controller.currentRequest(byteArrayOf(0)))
                    } finally {lock.unlock()}
                }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){available=false;staged=null;status=null;state.text="控制状态待确认 / 不可用";message.text=e.message;update();if(opened)controller.closeCurrentControl();opened=false}
        }
    }
}
