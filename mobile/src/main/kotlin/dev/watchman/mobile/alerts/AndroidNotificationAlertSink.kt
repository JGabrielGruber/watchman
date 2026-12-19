package dev.watchman.mobile.alerts

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.watchman.core.AlarmLevel
import dev.watchman.core.AlertEvent
import dev.watchman.core.AlertSink

class AndroidNotificationAlertSink(
    private val context: Context,
) : AlertSink {

    init {
        ensureChannels()
    }

    override suspend fun dispatch(event: AlertEvent) {
        if (event.level == AlarmLevel.LOG_ONLY) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val channelId = channelIdFor(event.level)
        val priority = when (event.level) {
            AlarmLevel.SILENT -> NotificationCompat.PRIORITY_LOW
            AlarmLevel.GENTLE -> NotificationCompat.PRIORITY_DEFAULT
            AlarmLevel.ATTENTION -> NotificationCompat.PRIORITY_HIGH
            AlarmLevel.URGENT, AlarmLevel.CRITICAL -> NotificationCompat.PRIORITY_MAX
            AlarmLevel.LOG_ONLY -> NotificationCompat.PRIORITY_MIN
        }

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(event.ruleName)
            .setContentText(event.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(event.message))
            .setPriority(priority)
            .setAutoCancel(true)
            .setCategory(
                when (event.level) {
                    AlarmLevel.URGENT, AlarmLevel.CRITICAL -> NotificationCompat.CATEGORY_ALARM
                    else -> NotificationCompat.CATEGORY_STATUS
                },
            )
            .build()

        NotificationManagerCompat.from(context).notify(event.id.hashCode(), notification)
    }

    private fun ensureChannels() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val channels = listOf(
            NotificationChannel(CHANNEL_SILENT, "Watchman · Silent", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(CHANNEL_GENTLE, "Watchman · Gentle", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CHANNEL_ATTENTION, "Watchman · Attention", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
            },
            NotificationChannel(CHANNEL_URGENT, "Watchman · Urgent", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setSound(alarmSound, alarmAttrs)
            },
            NotificationChannel(CHANNEL_CRITICAL, "Watchman · Critical", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setSound(alarmSound, alarmAttrs)
            },
        )
        manager.createNotificationChannels(channels)
    }

    private fun channelIdFor(level: AlarmLevel): String = when (level) {
        AlarmLevel.SILENT -> CHANNEL_SILENT
        AlarmLevel.GENTLE -> CHANNEL_GENTLE
        AlarmLevel.ATTENTION -> CHANNEL_ATTENTION
        AlarmLevel.URGENT -> CHANNEL_URGENT
        AlarmLevel.CRITICAL -> CHANNEL_CRITICAL
        AlarmLevel.LOG_ONLY -> CHANNEL_SILENT
    }

    private companion object {
        const val CHANNEL_SILENT = "watchman_silent"
        const val CHANNEL_GENTLE = "watchman_gentle"
        const val CHANNEL_ATTENTION = "watchman_attention"
        const val CHANNEL_URGENT = "watchman_urgent"
        const val CHANNEL_CRITICAL = "watchman_critical"
    }
}
