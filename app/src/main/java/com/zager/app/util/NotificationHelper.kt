package com.zager.app.util

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.zager.app.MainActivity
import com.zager.app.R
import java.util.concurrent.TimeUnit

object NotificationHelper {
    const val CHANNEL_REMINDERS = "zager_reminders"
    const val CHANNEL_MESSAGES = "zager_messages_v2"
    const val CHANNEL_CALLS = "zager_calls"
    const val CHANNEL_SERVICE = "zager_background_service"
    const val EXTRA_OPEN_FRIEND_ID = "open_friend_id"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val reminderChannel = NotificationChannel(
            CHANNEL_REMINDERS,
            "Nhắc nhở Zager",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Thông báo nhắc nhở lịch hẹn trên Zager"
            enableVibration(true)
        }

        val messageChannel = NotificationChannel(
            CHANNEL_MESSAGES,
            "Tin nhắn & Bóng chat Zager",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Thông báo tin nhắn mới và bong bóng chat nổi từ bạn bè"
            enableVibration(true)
            enableLights(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setAllowBubbles(true)
            }
        }

        val callChannel = NotificationChannel(
            CHANNEL_CALLS,
            "Cuộc gọi đến Zager",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Chuông báo cuộc gọi thoại và video trực tuyến"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 300, 500, 300, 500)
        }

        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE,
            "Kết nối chạy nền Zager",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "Giữ kết nối thời gian thực để nhận tin nhắn mọi lúc"
            setShowBadge(false)
        }

        manager.createNotificationChannel(reminderChannel)
        manager.createNotificationChannel(messageChannel)
        manager.createNotificationChannel(callChannel)
        manager.createNotificationChannel(serviceChannel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun buildServiceNotification(context: Context): Notification {
        ensureChannels(context)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            9999,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_zager_notification)
            .setContentTitle("Zager đang hoạt động")
            .setContentText("Sẵn sàng nhận tin nhắn & cuộc gọi mọi lúc")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build()
    }

    private fun createAvatarIcon(name: String, colorHex: Long): IconCompat {
        val size = 128
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorHex.toInt()
            style = Paint.Style.FILL
        }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, bgPaint)

        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "Z"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 58f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val baseline = size / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(initial, size / 2f, baseline, textPaint)
        return IconCompat.createWithAdaptiveBitmap(bitmap)
    }

    fun showMessageNotification(
        context: Context,
        title: String,
        messagePreview: String,
        friendId: String = "zager_general",
        avatarColor: Long = 0xFF22D3EE,
        timestamp: Long = System.currentTimeMillis()
    ) {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) return

        val shortcutId = "zager_chat_$friendId"
        val notifId = (friendId.hashCode() and 0x7FFFFFFF) % 50000 + 2000
        val avatarIcon = createAvatarIcon(title, avatarColor)

        val senderPerson = Person.Builder()
            .setKey(friendId)
            .setName(title)
            .setIcon(avatarIcon)
            .setImportant(true)
            .build()

        val mePerson = Person.Builder()
            .setKey("me")
            .setName("Bạn")
            .build()

        val targetIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(EXTRA_OPEN_FRIEND_ID, friendId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        // Push dynamic long-lived shortcut required for Android 11+ Chat Bubbles
        runCatching {
            val shortcut = ShortcutInfoCompat.Builder(context, shortcutId)
                .setShortLabel(title.take(24))
                .setLongLabel(title)
                .setIcon(avatarIcon)
                .setPerson(senderPerson)
                .setLongLived(true)
                .setIntent(targetIntent)
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
        }

        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            targetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bubbleFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val bubblePendingIntent = PendingIntent.getActivity(
            context,
            notifId + 50000,
            targetIntent,
            bubbleFlags
        )

        val messagingStyle = NotificationCompat.MessagingStyle(mePerson)
            .addMessage(messagePreview, timestamp, senderPerson)

        val builder = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_zager_notification)
            .setContentTitle(title)
            .setContentText(messagePreview)
            .setStyle(messagingStyle)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setShortcutId(shortcutId)
            .addPerson(senderPerson)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bubbleMetadata = NotificationCompat.BubbleMetadata.Builder(bubblePendingIntent, avatarIcon)
                .setDesiredHeight(600)
                .setAutoExpandBubble(false)
                .setSuppressNotification(false)
                .build()
            builder.setBubbleMetadata(bubbleMetadata)
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, builder.build())
        }
    }

    fun showIncomingCallNotification(
        context: Context,
        callId: String,
        callerName: String,
        isVideo: Boolean
    ) {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val notifId = (callId.hashCode() and 0x7FFFFFFF) % 40000 + 60000
        val pi = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val kind = if (isVideo) "Cuộc gọi video đến trên Zager" else "Cuộc gọi thoại đến trên Zager"
        val notification = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_zager_notification)
            .setContentTitle(callerName)
            .setContentText(kind)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
    }

    fun showReminderNotification(
        context: Context,
        title: String,
        body: String,
        notificationId: Int = (System.currentTimeMillis() % 100000).toInt()
    ) {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) return

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_zager_notification)
            .setContentTitle(title)
            .setContentText(body.ifBlank { "Bạn có một lời nhắc trên Zager" })
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    fun scheduleReminder(
        context: Context,
        reminderId: Long,
        title: String,
        note: String,
        delayMillis: Long
    ) {
        ensureChannels(context)
        val safeDelay = delayMillis.coerceAtLeast(1_000L)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(safeDelay, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    ReminderWorker.KEY_TITLE to title,
                    ReminderWorker.KEY_NOTE to note,
                    ReminderWorker.KEY_ID to reminderId.toInt()
                )
            )
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }
}
