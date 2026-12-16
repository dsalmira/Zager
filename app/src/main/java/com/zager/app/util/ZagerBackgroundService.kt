package com.zager.app.util

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.zager.app.ZagerApp
import com.zager.app.data.MessageType
import com.zager.app.data.RealtimeEvent
import com.zager.app.data.ZagerPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ZagerBackgroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seenMessageIds = HashSet<String>()
    private val lastFriendMsgTime = HashMap<String, Long>()
    private var startedCollectors = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationHelper.buildServiceNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(FOREGROUND_ID, notification)
        }

        val token = ZagerApp.prefs.getAuthToken()
        if (token.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!startedCollectors) {
            startedCollectors = true
            startEventCollector()
            startKeepAliveLoop()
        } else {
            ZagerApp.api.ensureWebSocketConnected(ZagerPreferences.DEFAULT_SERVER_URL, token)
        }

        return START_STICKY
    }

    private fun startEventCollector() {
        serviceScope.launch {
            ZagerApp.api.events.collect { event ->
                val settings = ZagerApp.prefs.settings.value
                if (!settings.notificationsEnabled) return@collect
                val meId = ZagerApp.prefs.getSavedUserId()

                when (event) {
                    is RealtimeEvent.NewMessage -> {
                        val msg = event.message
                        if (msg.fromUserId == meId) return@collect
                        if (!seenMessageIds.add(msg.id)) return@collect
                        lastFriendMsgTime[msg.fromUserId] = msg.timestamp

                        val viewingSameChat = ZagerApp.isAppInForeground &&
                            ZagerApp.activeChatFriendId == msg.fromUserId
                        if (!viewingSameChat) {
                            val preview = when (msg.type) {
                                MessageType.TEXT -> msg.content
                                MessageType.IMAGE -> "[Hình ảnh] ${msg.fileName ?: ""}"
                                MessageType.VIDEO -> "[Video] ${msg.fileName ?: ""}"
                                MessageType.FILE -> "[Tệp] ${msg.fileName ?: ""}"
                                MessageType.CALL -> msg.content
                            }
                            NotificationHelper.showMessageNotification(
                                context = applicationContext,
                                title = event.senderName,
                                messagePreview = preview,
                                friendId = msg.fromUserId,
                                timestamp = msg.timestamp
                            )
                        }
                    }

                    is RealtimeEvent.CallInvite -> {
                        if (!ZagerApp.isAppInForeground) {
                            NotificationHelper.showIncomingCallNotification(
                                context = applicationContext,
                                callId = event.offer.callId,
                                callerName = event.offer.fromDisplayName,
                                isVideo = event.offer.isVideo
                            )
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private fun startKeepAliveLoop() {
        serviceScope.launch {
            var initializedSnapshot = false
            while (isActive) {
                val token = ZagerApp.prefs.getAuthToken()
                if (token.isNullOrBlank()) {
                    stopSelf()
                    return@launch
                }

                if (!ZagerApp.api.wsConnected.value) {
                    ZagerApp.api.ensureWebSocketConnected(ZagerPreferences.DEFAULT_SERVER_URL, token)
                }

                // Safety fallback poll in case mobile sleep dropped a WebSocket frame
                if (!ZagerApp.isAppInForeground && ZagerApp.prefs.settings.value.notificationsEnabled) {
                    ZagerApp.api.getFriends(ZagerPreferences.DEFAULT_SERVER_URL, token).onSuccess { list ->
                        if (!initializedSnapshot) {
                            list.forEach { f -> lastFriendMsgTime[f.id] = f.lastMessageTime }
                            initializedSnapshot = true
                        } else {
                            for (f in list) {
                                val prev = lastFriendMsgTime[f.id] ?: 0L
                                if (f.lastMessageTime > prev && !f.lastMessage.startsWith("Bạn: ")) {
                                    lastFriendMsgTime[f.id] = f.lastMessageTime
                                    NotificationHelper.showMessageNotification(
                                        context = applicationContext,
                                        title = f.displayName,
                                        messagePreview = f.lastMessage,
                                        friendId = f.id,
                                        avatarColor = f.avatarColor,
                                        timestamp = f.lastMessageTime
                                    )
                                }
                            }
                        }
                    }
                } else if (!initializedSnapshot) {
                    ZagerApp.api.getFriends(ZagerPreferences.DEFAULT_SERVER_URL, token).onSuccess { list ->
                        list.forEach { f -> lastFriendMsgTime[f.id] = f.lastMessageTime }
                        initializedSnapshot = true
                    }
                }

                delay(15_000L)
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val FOREGROUND_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, ZagerBackgroundService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, ZagerBackgroundService::class.java))
            }
        }
    }
}
