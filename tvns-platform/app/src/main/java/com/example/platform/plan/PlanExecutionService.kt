package com.example.platform.plan

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.platform.controller.MainActivity
import kotlinx.coroutines.*

class PlanExecutionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: PlanExecutionManager
    private lateinit var wakeLock: PowerManager.WakeLock
    override fun onCreate() {
        super.onCreate()
        manager = PlanExecutionManager.get(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("plan_execution", "刺激方案执行与记录", NotificationManager.IMPORTANCE_LOW))
        startForeground(4110, notification("正在执行方案与记录数据"))
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pns:plan-execution")
        wakeLock.setReferenceCounted(false); wakeLock.acquire()
        scope.launch { manager.session.collect { session ->
            getSystemService(NotificationManager::class.java).notify(4110, notification("${session.plan?.name ?: "方案"} · ${session.state.phase.label}"))
        } }
    }
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 4110, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 4110, Intent(this, PlanExecutionService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, "plan_execution").setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("方案执行与监测").setContentText(text).setContentIntent(open).setOnlyAlertOnce(true)
            .setOngoing(true).addAction(android.R.drawable.ic_media_pause, "中止并停止全部", stop).build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") manager.stop("通知栏中止方案")
        return START_NOT_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        if (manager.active) manager.stop("执行服务退出，方案中止")
        scope.cancel(); if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }
    companion object {
        fun ensureStarted(context: Context) { ContextCompat.startForegroundService(context, Intent(context, PlanExecutionService::class.java)) }
        fun finish(context: Context) { context.stopService(Intent(context, PlanExecutionService::class.java)) }
    }
}
