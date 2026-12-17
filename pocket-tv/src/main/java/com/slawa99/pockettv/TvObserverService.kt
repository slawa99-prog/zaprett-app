package com.slawa99.pockettv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.Looper

/** Keeps only this attempt alive while the viewer sees the external TV app.
 * Same disposable process as VideoProbeActivity. No started service is redelivered. */
class TvObserverService : Service() {
    internal companion object {
        var ready: (() -> Unit)? = null
        var expired: (() -> Unit)? = null
        private const val CHANNEL = "visible_video_check"
    }
    private val timer = Handler(Looper.getMainLooper())
    private fun expire() {
        expired?.invoke()
        stopSelf()
    }
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Проверка видео", NotificationManager.IMPORTANCE_LOW))
            val note = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("SV Pocket · Проверка YouTube")
                .setContentText("Идёт видеотест. Для отмены вернитесь в SV Pocket.")
                .setOngoing(true).setOnlyAlertOnce(true).build()
            if (android.os.Build.VERSION.SDK_INT >= 34)
                startForeground(620, note, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            else startForeground(620, note)
            timer.postDelayed({ expire() }, 105_000)
            val notify = ready
            ready = null
            if (notify == null) stopSelf() else notify()
        } catch (_: RuntimeException) { expire() }
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int) = expire()
    override fun onDestroy() { timer.removeCallbacksAndMessages(null); super.onDestroy() }
}
