package com.example.platform.sj01

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.platform.controller.MainActivity
import kotlinx.coroutines.*

class Sj01ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var manager: Sj01Manager
    override fun onCreate() {
        super.onCreate()
        manager = Sj01Manager.get(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("sj01", "SJ01 刺激设备连接", NotificationManager.IMPORTANCE_LOW))
        startForeground(4104, notification("三叉 / 迷走 / 正中设备连接管理"))
        scope.launch { manager.state.collect { state ->
            val text = state.devices.filter { it.address != null }.joinToString(" · ") {
                "${it.role.label}：${it.status?.state?.label ?: "状态未知"}"
            }
            getSystemService(NotificationManager::class.java).notify(4104, notification(text))
        } }
    }
    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, Sj01ConnectionService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, "sj01").setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("SJ01 三设备调控").setContentText(text).setContentIntent(open)
            .setOngoing(true).addAction(android.R.drawable.ic_media_pause, "停止全部刺激", stop).build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") manager.stopAll()
        return START_NOT_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { scope.cancel(); manager.closeConnections(); super.onDestroy() }
    companion object {
        fun ensureStarted(context: Context) { ContextCompat.startForegroundService(context, Intent(context, Sj01ConnectionService::class.java)) }
    }
}
