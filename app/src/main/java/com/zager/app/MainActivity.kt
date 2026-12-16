package com.zager.app

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.zager.app.data.ChatMessage
import com.zager.app.data.Friend
import com.zager.app.data.IncomingCallOffer
import com.zager.app.data.IncomingP2PFileOffer
import com.zager.app.data.MessageType
import com.zager.app.data.RealtimeEvent
import com.zager.app.data.ReminderItem
import com.zager.app.data.UserAccount
import com.zager.app.data.ZagerApiClient
import com.zager.app.data.ZagerPreferences
import com.zager.app.ui.screens.AuthScreen
import com.zager.app.ui.screens.CallScreen
import com.zager.app.ui.screens.ChatScreen
import com.zager.app.ui.screens.FriendsScreen
import com.zager.app.ui.screens.RemindersScreen
import com.zager.app.ui.screens.SettingsScreen
import com.zager.app.ui.theme.ZagerTheme
import com.zager.app.util.FileUtils
import com.zager.app.util.NotificationHelper
import com.zager.app.util.P2PFileTransferHost
import com.zager.app.util.P2PTransferSession
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

private sealed interface ZagerRoute {
    data object Friends : ZagerRoute
    data class Chat(val friendId: String) : ZagerRoute
    data class Call(
        val peerId: String,
        val peerName: String,
        val callId: String,
        val isVideo: Boolean,
        val isCaller: Boolean
    ) : ZagerRoute
    data object Reminders : ZagerRoute
    data object Settings : ZagerRoute
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        NotificationHelper.ensureChannels(this)

        val prefs = ZagerPreferences(applicationContext)
        val api = ZagerApiClient()
        setContent {
            ZagerOnlineApp(prefs = prefs, api = api)
        }
    }
}

@Composable
private fun ZagerOnlineApp(
    prefs: ZagerPreferences,
    api: ZagerApiClient
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val settings by prefs.settings.collectAsState()
    val wsConnected by api.wsConnected.collectAsState()

    var restoringSession by remember { mutableStateOf(true) }
    var authToken by remember { mutableStateOf<String?>(null) }
    var currentUser by remember { mutableStateOf<UserAccount?>(null) }
    var friends by remember { mutableStateOf<List<Friend>>(emptyList()) }
    var chatMessages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var reminders by remember { mutableStateOf(prefs.loadReminders()) }
    var uploadProgress by remember { mutableStateOf<Float?>(null) }
    var transferStatusText by remember { mutableStateOf<String?>(null) }

    var route by remember { mutableStateOf<ZagerRoute>(ZagerRoute.Friends) }
    var incomingCall by remember { mutableStateOf<IncomingCallOffer?>(null) }
    var callConnected by remember { mutableStateOf(false) }
    val remoteSignals = remember { MutableSharedFlow<String>(extraBufferCapacity = 32) }

    // P2P Unlimited File Transfer State
    var incomingP2POffer by remember { mutableStateOf<IncomingP2PFileOffer?>(null) }
    var activeP2PSession by remember { mutableStateOf<P2PTransferSession?>(null) }
    var p2pAccepted by remember { mutableStateOf(false) }
    val p2pSignals = remember { MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 64) }

    fun refreshFriendsList() {
        val tok = authToken ?: return
        scope.launch {
            api.getFriends(settings.serverUrl, tok).onSuccess { friends = it }
        }
    }

    fun openChat(friendId: String) {
        val tok = authToken ?: return
        route = ZagerRoute.Chat(friendId)
        scope.launch {
            api.getMessages(settings.serverUrl, tok, friendId).onSuccess { chatMessages = it }
        }
    }

    LaunchedEffect(Unit) {
        val savedToken = prefs.getAuthToken()
        if (!savedToken.isNullOrBlank() && settings.serverUrl.isNotBlank()) {
            api.getMe(settings.serverUrl, savedToken)
                .onSuccess { user ->
                    authToken = savedToken
                    currentUser = user
                    api.connectWebSocket(settings.serverUrl, savedToken)
                    api.getFriends(settings.serverUrl, savedToken).onSuccess { friends = it }
                }
                .onFailure { prefs.clearAuthToken() }
        }
        restoringSession = false
    }

    LaunchedEffect(api) {
        api.events.collect { event ->
            when (event) {
                is RealtimeEvent.NewMessage -> {
                    val msg = event.message
                    val activeChat = route as? ZagerRoute.Chat
                    val meId = currentUser?.id
                    val peerId = if (msg.fromUserId == meId) msg.toUserId else msg.fromUserId

                    if (activeChat != null && activeChat.friendId == peerId) {
                        if (chatMessages.none { it.id == msg.id }) chatMessages = chatMessages + msg
                    } else if (msg.fromUserId != meId && settings.notificationsEnabled) {
                        val preview = when (msg.type) {
                            MessageType.TEXT -> msg.content
                            MessageType.IMAGE -> "[Hình ảnh] ${msg.fileName ?: ""}"
                            MessageType.VIDEO -> "[Video] ${msg.fileName ?: ""}"
                            MessageType.FILE -> "[Tệp] ${msg.fileName ?: ""}"
                            MessageType.CALL -> msg.content
                        }
                        NotificationHelper.showMessageNotification(context, event.senderName, preview)
                    }
                    refreshFriendsList()
                }

                is RealtimeEvent.FriendAdded -> {
                    if (friends.none { it.id == event.friend.id }) {
                        friends = listOf(event.friend) + friends
                    }
                }

                is RealtimeEvent.Presence -> {
                    friends = friends.map {
                        if (it.id == event.userId) it.copy(isOnline = event.isOnline) else it
                    }
                }

                is RealtimeEvent.CallInvite -> {
                    incomingCall = event.offer
                    if (settings.notificationsEnabled) {
                        val kind = if (event.offer.isVideo) "Cuộc gọi video đến" else "Cuộc gọi thoại đến"
                        NotificationHelper.showMessageNotification(context, event.offer.fromDisplayName, kind)
                    }
                }

                is RealtimeEvent.CallAccept -> {
                    val activeCall = route as? ZagerRoute.Call
                    if (activeCall != null && activeCall.callId == event.callId) callConnected = true
                }

                is RealtimeEvent.CallReject -> {
                    val activeCall = route as? ZagerRoute.Call
                    if (activeCall != null && activeCall.callId == event.callId) {
                        Toast.makeText(context, "Đối phương đã từ chối cuộc gọi", Toast.LENGTH_SHORT).show()
                        callConnected = false
                        route = ZagerRoute.Chat(activeCall.peerId)
                    }
                }

                is RealtimeEvent.CallEnd -> {
                    val activeCall = route as? ZagerRoute.Call
                    if (activeCall != null && activeCall.callId == event.callId) {
                        Toast.makeText(context, "Cuộc gọi đã kết thúc", Toast.LENGTH_SHORT).show()
                        callConnected = false
                        route = ZagerRoute.Chat(activeCall.peerId)
                    }
                    if (incomingCall?.callId == event.callId) incomingCall = null
                }

                is RealtimeEvent.WebRtcSignal -> remoteSignals.tryEmit(event.signalJson)

                is RealtimeEvent.P2PFileOffer -> {
                    incomingP2POffer = event.offer
                    if (settings.notificationsEnabled) {
                        NotificationHelper.showMessageNotification(
                            context,
                            event.offer.fromDisplayName,
                            "Muốn gửi tệp P2P: ${event.offer.fileName}"
                        )
                    }
                }

                is RealtimeEvent.P2PFileAccept -> {
                    if (activeP2PSession?.transferId == event.transferId) {
                        p2pAccepted = true
                        uploadProgress = 0.02f
                        transferStatusText = "Đang kết nối P2P trực tiếp..."
                    }
                }

                is RealtimeEvent.P2PFileReject -> {
                    if (activeP2PSession?.transferId == event.transferId) {
                        Toast.makeText(context, "Đối phương đã từ chối nhận tệp P2P", Toast.LENGTH_SHORT).show()
                        activeP2PSession = null
                        p2pAccepted = false
                        uploadProgress = null
                        transferStatusText = null
                    }
                }

                is RealtimeEvent.P2PFileSignal -> {
                    p2pSignals.tryEmit(event.transferId to event.signalJson)
                }
            }
        }
    }

    ZagerTheme(darkTheme = settings.darkMode, accentPreset = settings.accentPreset) {
        if (restoringSession) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@ZagerTheme
        }

        val user = currentUser
        val token = authToken
        if (user == null || token == null) {
            AuthScreen(
                serverUrl = settings.serverUrl,
                selectedAccent = settings.accentPreset,
                onSelectAccent = { prefs.setAccentPreset(it) },
                onUpdateServerUrl = { prefs.setServerUrl(it) },
                onTestServer = { url -> api.checkHealth(url) },
                onRegister = { url, username, displayName, password, bio, avatarColor ->
                    val res = api.register(url, username, displayName, password, bio, avatarColor)
                    res.fold(
                        onSuccess = { (tok, acc) ->
                            prefs.saveAuthToken(tok)
                            authToken = tok
                            currentUser = acc
                            api.connectWebSocket(url, tok)
                            route = ZagerRoute.Friends
                            api.getFriends(url, tok).onSuccess { friends = it }
                            null
                        },
                        onFailure = { it.message ?: "Không thể kết nối Cloudflare" }
                    )
                },
                onLogin = { url, username, password ->
                    val res = api.login(url, username, password)
                    res.fold(
                        onSuccess = { (tok, acc) ->
                            prefs.saveAuthToken(tok)
                            authToken = tok
                            currentUser = acc
                            api.connectWebSocket(url, tok)
                            route = ZagerRoute.Friends
                            api.getFriends(url, tok).onSuccess { friends = it }
                            null
                        },
                        onFailure = { it.message ?: "Không thể đăng nhập" }
                    )
                }
            )
            return@ZagerTheme
        }

        BackHandler(enabled = route !is ZagerRoute.Friends) {
            route = when (val r = route) {
                is ZagerRoute.Call -> {
                    api.sendWsPayload(
                        JSONObject().apply {
                            put("type", "call_end")
                            put("toUserId", r.peerId)
                            put("callId", r.callId)
                        }
                    )
                    callConnected = false
                    ZagerRoute.Chat(r.peerId)
                }
                else -> ZagerRoute.Friends
            }
        }

        // Hidden P2P WebRTC DataChannel Host
        val p2pSession = activeP2PSession
        if (p2pSession != null) {
            P2PFileTransferHost(
                context = context,
                session = p2pSession,
                peerAccepted = p2pAccepted,
                remoteSignals = p2pSignals,
                onSendSignal = { tid, peerId, sigJson ->
                    api.sendWsPayload(
                        JSONObject().apply {
                            put("type", "p2p_file_signal")
                            put("toUserId", peerId)
                            put("transferId", tid)
                            put("signal", JSONObject(sigJson))
                        }
                    )
                },
                onProgress = { p, label ->
                    uploadProgress = p
                    transferStatusText = label
                },
                onCompleted = { success, msg ->
                    scope.launch {
                        if (success && p2pSession.isSender) {
                            api.sendMessage(
                                baseUrl = settings.serverUrl,
                                token = token,
                                toUserId = p2pSession.peerId,
                                type = MessageType.FILE,
                                content = p2pSession.fileName,
                                fileName = p2pSession.fileName,
                                fileSizeBytes = p2pSession.fileSizeBytes,
                                mimeType = p2pSession.mimeType
                            )
                        }
                        activeP2PSession = null
                        p2pAccepted = false
                        uploadProgress = null
                        transferStatusText = null
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                }
            )
        }

        when (val activeRoute = route) {
            is ZagerRoute.Friends -> {
                FriendsScreen(
                    currentUser = user,
                    friends = friends,
                    wsConnected = wsConnected,
                    pendingReminderCount = reminders.count { !it.isDone },
                    onRefresh = {
                        if (!wsConnected) api.connectWebSocket(settings.serverUrl, token)
                        refreshFriendsList()
                    },
                    onSelectFriend = { friend -> openChat(friend.id) },
                    onSearchUsers = { q -> api.searchUsers(settings.serverUrl, token, q) },
                    onAddFriendByUsername = { uname ->
                        val res = api.addFriend(settings.serverUrl, token, uname)
                        res.onSuccess { refreshFriendsList() }
                        res
                    },
                    onOpenReminders = { route = ZagerRoute.Reminders },
                    onOpenSettings = { route = ZagerRoute.Settings }
                )
            }

            is ZagerRoute.Chat -> {
                val friend = friends.firstOrNull { it.id == activeRoute.friendId }
                if (friend == null) {
                    route = ZagerRoute.Friends
                } else {
                    ChatScreen(
                        currentUserId = user.id,
                        friend = friend,
                        messages = chatMessages,
                        uploadProgress = uploadProgress,
                        transferStatusText = transferStatusText,
                        resolveFileUrl = { fileId -> api.fileUrl(settings.serverUrl, fileId) },
                        onBack = { route = ZagerRoute.Friends },
                        onSendText = { text ->
                            scope.launch {
                                api.sendMessage(
                                    baseUrl = settings.serverUrl,
                                    token = token,
                                    toUserId = friend.id,
                                    type = MessageType.TEXT,
                                    content = text
                                ).onSuccess { msg ->
                                    if (chatMessages.none { it.id == msg.id }) chatMessages = chatMessages + msg
                                    refreshFriendsList()
                                }.onFailure {
                                    Toast.makeText(context, it.message ?: "Lỗi gửi tin", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        onSendMedia = { type, uri ->
                            scope.launch {
                                uploadProgress = 0.01f
                                transferStatusText = "Đang tải lên Cloudflare..."
                                val uploaded = api.uploadFileChunked(
                                    context = context,
                                    baseUrl = settings.serverUrl,
                                    token = token,
                                    uri = uri,
                                    onProgress = { p ->
                                        uploadProgress = p
                                        transferStatusText = "Đang tải lên (${(p * 100).toInt()}%)..."
                                    }
                                )
                                uploadProgress = null
                                transferStatusText = null
                                uploaded.onSuccess { fileRes ->
                                    api.sendMessage(
                                        baseUrl = settings.serverUrl,
                                        token = token,
                                        toUserId = friend.id,
                                        type = type,
                                        content = fileRes.fileName,
                                        fileId = fileRes.fileId,
                                        fileName = fileRes.fileName,
                                        fileSizeBytes = fileRes.sizeBytes,
                                        mimeType = fileRes.mimeType
                                    ).onSuccess { msg ->
                                        if (chatMessages.none { it.id == msg.id }) chatMessages = chatMessages + msg
                                        refreshFriendsList()
                                    }
                                }.onFailure {
                                    Toast.makeText(context, it.message ?: "Lỗi tải tệp lên", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        onSendP2PFile = { uri ->
                            val meta = FileUtils.inspectUri(context, uri)
                            val tid = UUID.randomUUID().toString()
                            p2pAccepted = false
                            activeP2PSession = P2PTransferSession(
                                transferId = tid,
                                peerId = friend.id,
                                isSender = true,
                                fileUri = uri,
                                fileName = meta.displayName,
                                fileSizeBytes = meta.sizeBytes,
                                mimeType = meta.mimeType
                            )
                            uploadProgress = 0.01f
                            transferStatusText = "Đang chờ ${friend.displayName} chấp nhận nhận tệp P2P..."
                            api.sendWsPayload(
                                JSONObject().apply {
                                    put("type", "p2p_file_offer")
                                    put("toUserId", friend.id)
                                    put("transferId", tid)
                                    put("fileName", meta.displayName)
                                    put("fileSizeBytes", meta.sizeBytes)
                                    put("mimeType", meta.mimeType)
                                }
                            )
                        },
                        onStartCall = { isVideo ->
                            val newCallId = UUID.randomUUID().toString()
                            callConnected = false
                            api.sendWsPayload(
                                JSONObject().apply {
                                    put("type", "call_invite")
                                    put("toUserId", friend.id)
                                    put("callId", newCallId)
                                    put("isVideo", isVideo)
                                }
                            )
                            route = ZagerRoute.Call(
                                peerId = friend.id,
                                peerName = friend.displayName,
                                callId = newCallId,
                                isVideo = isVideo,
                                isCaller = true
                            )
                        }
                    )
                }
            }

            is ZagerRoute.Call -> {
                CallScreen(
                    peerName = activeRoute.peerName,
                    callId = activeRoute.callId,
                    isVideo = activeRoute.isVideo,
                    isCaller = activeRoute.isCaller,
                    callConnected = callConnected,
                    remoteSignals = remoteSignals,
                    onSendSignal = { signalJson ->
                        api.sendWsPayload(
                            JSONObject().apply {
                                put("type", "webrtc_signal")
                                put("toUserId", activeRoute.peerId)
                                put("callId", activeRoute.callId)
                                put("signal", JSONObject(signalJson))
                            }
                        )
                    },
                    onEndCall = { seconds ->
                        api.sendWsPayload(
                            JSONObject().apply {
                                put("type", "call_end")
                                put("toUserId", activeRoute.peerId)
                                put("callId", activeRoute.callId)
                            }
                        )
                        callConnected = false
                        val kind = if (activeRoute.isVideo) "Cuộc gọi video" else "Cuộc gọi thoại"
                        val summary = "$kind • ${String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)}"
                        scope.launch {
                            api.sendMessage(
                                baseUrl = settings.serverUrl,
                                token = token,
                                toUserId = activeRoute.peerId,
                                type = MessageType.CALL,
                                content = summary
                            )
                            openChat(activeRoute.peerId)
                        }
                    }
                )
            }

            is ZagerRoute.Reminders -> {
                RemindersScreen(
                    reminders = reminders,
                    onBack = { route = ZagerRoute.Friends },
                    onAddReminder = { title, note, delayMinutes ->
                        val delayMillis = delayMinutes * 60_000L
                        val item = ReminderItem(
                            id = System.currentTimeMillis(),
                            title = title,
                            note = note,
                            triggerTimeMillis = System.currentTimeMillis() + delayMillis,
                            isDone = false
                        )
                        reminders = (reminders + item).sortedBy { it.triggerTimeMillis }
                        prefs.saveReminders(reminders)
                        if (settings.notificationsEnabled) {
                            NotificationHelper.scheduleReminder(context, item.id, item.title, item.note, delayMillis)
                        }
                    },
                    onToggleDone = { id, done ->
                        reminders = reminders.map { if (it.id == id) it.copy(isDone = done) else it }
                        prefs.saveReminders(reminders)
                    },
                    onDeleteReminder = { id ->
                        reminders = reminders.filterNot { it.id == id }
                        prefs.saveReminders(reminders)
                    }
                )
            }

            is ZagerRoute.Settings -> {
                SettingsScreen(
                    currentUser = user,
                    settings = settings,
                    onBack = { route = ZagerRoute.Friends },
                    onToggleDarkMode = { prefs.setDarkMode(it) },
                    onSelectAccent = { prefs.setAccentPreset(it) },
                    onToggleNotifications = { prefs.setNotificationsEnabled(it) },
                    onLogout = {
                        api.disconnectWebSocket()
                        prefs.clearAuthToken()
                        authToken = null
                        currentUser = null
                        friends = emptyList()
                        chatMessages = emptyList()
                        route = ZagerRoute.Friends
                    }
                )
            }
        }

        // Incoming Call Dialog
        val offer = incomingCall
        if (offer != null) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text(if (offer.isVideo) "Cuộc gọi video đến" else "Cuộc gọi thoại đến") },
                text = { Text("${offer.fromDisplayName} đang gọi cho bạn trên Zager.") },
                confirmButton = {
                    Button(
                        onClick = {
                            incomingCall = null
                            callConnected = true
                            api.sendWsPayload(
                                JSONObject().apply {
                                    put("type", "call_accept")
                                    put("toUserId", offer.fromUserId)
                                    put("callId", offer.callId)
                                }
                            )
                            route = ZagerRoute.Call(
                                peerId = offer.fromUserId,
                                peerName = offer.fromDisplayName,
                                callId = offer.callId,
                                isVideo = offer.isVideo,
                                isCaller = false
                            )
                        }
                    ) { Text("Nghe máy") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            incomingCall = null
                            api.sendWsPayload(
                                JSONObject().apply {
                                    put("type", "call_reject")
                                    put("toUserId", offer.fromUserId)
                                    put("callId", offer.callId)
                                }
                            )
                        }
                    ) { Text("Từ chối") }
                }
            )
        }

        // Incoming P2P Unlimited File Dialog
        val p2pOffer = incomingP2POffer
        if (p2pOffer != null) {
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Nhận tệp P2P không giới hạn") },
                text = {
                    Text("${p2pOffer.fromDisplayName} muốn gửi trực tiếp tệp \"${p2pOffer.fileName}\" (${FileUtils.formatFileSize(p2pOffer.fileSizeBytes)}).")
                },
                confirmButton = {
                    Button(
                        onClick = {
                            incomingP2POffer = null
                            p2pAccepted = true
                            activeP2PSession = P2PTransferSession(
                                transferId = p2pOffer.transferId,
                                peerId = p2pOffer.fromUserId,
                                isSender = false,
                                fileName = p2pOffer.fileName,
                                fileSizeBytes = p2pOffer.fileSizeBytes,
                                mimeType = p2pOffer.mimeType
                            )
                            api.sendWsPayload(
                                JSONObject().apply {
                                    put("type", "p2p_file_accept")
                                    put("toUserId", p2pOffer.fromUserId)
                                    put("transferId", p2pOffer.transferId)
                                }
                            )
                        }
                    ) { Text("Nhận & Lưu") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            incomingP2POffer = null
                            api.sendWsPayload(
                                JSONObject().apply {
                                    put("type", "p2p_file_reject")
                                    put("toUserId", p2pOffer.fromUserId)
                                    put("transferId", p2pOffer.transferId)
                                }
                            )
                        }
                    ) { Text("Từ chối") }
                }
            )
        }
    }
}
