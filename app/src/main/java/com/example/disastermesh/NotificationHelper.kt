package com.example.disastermesh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object NotificationHelper {

    private const val MESSAGE_CHANNEL_ID = "disastermesh_messages"
    private const val SOS_CHANNEL_ID = "disastermesh_sos"
    private const val SERVICE_CHANNEL_ID = "disastermesh_service"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val manager = context.getSystemService(
            Context.NOTIFICATION_SERVICE
        ) as NotificationManager

        val messageChannel = NotificationChannel(
            MESSAGE_CHANNEL_ID,
            "Messages",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Incoming DisasterMesh messages"
            enableVibration(true)
        }

        val sosChannel = NotificationChannel(
            SOS_CHANNEL_ID,
            "Emergency SOS Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Incoming emergency SOS alerts"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 600)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val serviceChannel = NotificationChannel(
            SERVICE_CHANNEL_ID,
            "DisasterMesh Mesh Network",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps DisasterMesh mesh network active in background"
        }

        manager.createNotificationChannel(messageChannel)
        manager.createNotificationChannel(sosChannel)
        manager.createNotificationChannel(serviceChannel)
    }

    fun createServiceNotification(context: Context): Notification {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, SERVICE_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("DisasterMesh Active")
            .setContentText("Mesh network running in background")
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    fun showMessage(
        context: Context,
        sender: String,
        message: String,
        messageId: String
    ) {
        showNotification(
            context = context,
            channelId = MESSAGE_CHANNEL_ID,
            notificationId = notificationId("message", messageId),
            title = sender,
            content = message,
            smallIcon = android.R.drawable.ic_dialog_info,
            isSos = false
        )
    }

    fun showSos(
        context: Context,
        sender: String,
        message: String,
        messageId: String
    ) {
        showNotification(
            context = context,
            channelId = SOS_CHANNEL_ID,
            notificationId = notificationId("sos", messageId),
            title = "EMERGENCY SOS — $sender",
            content = message,
            smallIcon = android.R.drawable.ic_dialog_alert,
            isSos = true
        )
    }

    private fun showNotification(
        context: Context,
        channelId: String,
        notificationId: Int,
        title: String,
        content: String,
        smallIcon: Int,
        isSos: Boolean
    ) {
        val manager = context.getSystemService(
            Context.NOTIFICATION_SERVICE
        ) as NotificationManager

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        builder
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(
                Notification.BigTextStyle().bigText(content)
            )
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)

        if (isSos) {
            builder
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setDefaults(Notification.DEFAULT_ALL)
        } else {
            builder
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setPriority(Notification.PRIORITY_DEFAULT)
                .setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
        }

        try {
            manager.notify(notificationId, builder.build())
        } catch (_: SecurityException) {
            // Notification permission is not granted.
        }
    }

    private fun notificationId(type: String, messageId: String): Int {
        return ("$type:$messageId").hashCode() and 0x7FFFFFFF
    }
}
