package de.tonbruecke.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Haelt den Prozess am Leben, solange die Aufnahmekette offen ist. Ohne diesen
 * Dienst wuerde Android das Mikrofon stummschalten, sobald die App in den
 * Hintergrund geht.
 */
class AudioService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Abschliessen kann Sekunden dauern (MP3 spielt den Rest aus).
            // Auf dem Hauptthread wuerde Android die App als haengend melden.
            startInForeground()
            Thread({
                try {
                    AudioEngine.stopRecording()
                    AudioEngine.closeChain(applicationContext)
                } finally {
                    stopSelf()
                }
            }, "tonbruecke-stop").start()
            return START_NOT_STICKY
        }
        startInForeground()
        return START_STICKY
    }

    private fun startInForeground() {
        createChannel()
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, AudioService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Tonbrücke läuft")
            .setContentText("Eingang offen, Live-Ausgabe aktiv")
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Beenden", stop)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Aufnahme", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Zeigt an, dass eine Aufnahme oder Live-Ausgabe läuft"
                setShowBadge(false)
            }
        )
    }

    companion object {
        private const val CHANNEL_ID = "tonbruecke_aufnahme"
        private const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "de.tonbruecke.app.STOP"

        fun start(context: Context) {
            val i = Intent(context, AudioService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AudioService::class.java))
        }
    }
}
