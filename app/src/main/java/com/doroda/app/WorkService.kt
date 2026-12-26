package com.doroda.app

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Keeps the process alive while a download or export runs. */
class WorkService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("work", "Downloads", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "work").setContentTitle("Doroda is working")
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        return START_NOT_STICKY
    }
}
