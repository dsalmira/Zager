package com.zager.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.zager.app.util.ZagerBackgroundService
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        handleIncomingIntent(intent)

        setContent {
            ZagerOnlineApp(prefs = ZagerApp.prefs, api = ZagerApp.api)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val fid = intent?.getStringExtra(NotificationHelper.EXTRA_OPEN_FRIEND_ID)
        if (!fid.isNullOrBlank()) {
            ZagerApp.pendingOpenFriendId.value = fid
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun ZagerOnlineApp(
    prefs: ZagerPreferences,
    api: ZagerApiClient
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by prefs.settings.collectAsState()
    val wsConnected by api.wsConnected.collectAsState()
    val pendingOpenFriend by ZagerApp.pendingOpenFriendId.collectAsState()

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
    val remoteSignals = remember { MutableSharedFlow<Pair<String, String>>(replay = 64, extraBufferCapacity = 64) }

    // P2P Unlimited File Transfer State
    var incomingP2POffer by remember { mutableStateOf<IncomingP2PFileOffer?>(null) }
    var activeP2PSession by remember { mutableStateOf<P2PTransferSession?>(null) }
    var p2pAccepted by remember { mutableStateOf(false) }
    val p2pSignals = remember { MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 64) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> ZagerApp.isAppInForeground = true
                Lifecycle.Event.ON_PAUSE -> ZagerApp.isAppInForeground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            ZagerApp.isAppInForeground = false
        }
    }

    LaunchedEffect(route) {
        ZagerApp.activeChatFriendId = (route as? ZagerRoute.Chat)?.friendId
    }

    fun refreshFriendsList() {
        val tok = authToken ?: return
        scope.launch {
            api.getFriends(ZagerPreferences.DEFAULT_SERVER_URL, tok).onSuccess { friends = it }
        }
    }

    fun openChat(friendId: String) {
        val tok = authToken ?: return
        route = ZagerRoute.Chat(friendId)
        scope.launch {
            api.getMessages(ZagerPreferences.DEFAULT_SERVER_URL, tok, friendId).onSuccess { chatMessages = it }
        }
    }

    fun onAuthenticated(tok: String, acc: UserAccount) {
        prefs.saveAuthToken(tok)
        prefs.saveUserIdentity(acc.id, acc.displayName)
        authToken = tok
        currentUser = acc
        api.ensureWebSocketConnected(ZagerPreferences.DEFAULT_SERVER_URL, tok)
        if (settings.notificationsEnabled) {
            ZagerBackgroundService.start(context)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !NotificationHelper.hasNotificationPermission(context)) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(Unit) {
        val savedToken = prefs.getAuthToken()
        if (!savedToken.isNullOrBlank()) {
            api.getMe(ZagerPreferences.DEFAULT_SERVER_URL, savedToken)
                .onSuccess { user ->
                    onAuthenticated(savedToken, user)
                    api.getFriends(ZagerPreferences.DEFAULT_SERVER_URL, savedToken).onSuccess { friends = it }
                }
                .onFailure { prefs.clearAuthToken() }
        }
        restoringSession = false
    }

    // Open friend chat when tapped from a Notification or Android Chat Bubble
    LaunchedEffect(pendingOpenFriend, friends, authToken) {
        val targetId = pendingOpenFriend
        if (!targetId.isNullOrBlank() && authToken != null && friends.any { it.id == targetId }) {
            ZagerApp.pendingOpenFriendId.value = null
            openChat(targetId)
        }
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

                is RealtimeEvent.WebRtcSignal -> remoteSignals.tryEmit(event.callId to event.signalJson)

                is RealtimeEvent.P2PFileOffer -> {
                    incomingP2POffer = event.offer
                    if (settings.notificationsEnabled) {
                        NotificationHelper.showMessageNotification(
                            context = context,
                            title = event.offer.fromDisplayName,
                            messagePreview = "Muốn gửi tệp P2P: ${event.offer.fileName}",
                            friendId = event.offer.fromUserId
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
                selectedAccent = settings.accentPreset,
                onSelectAccent = { prefs.setAccentPreset(it) },
                onRegister = { username, displayName, password, bio, avatarColor ->
                    val res = api.register(
                        ZagerPreferences.DEFAULT_SERVER_URL,
                        username,
                        displayName,
                        password,
                        bio,
                        avatarColor
                    )
                    res.fold(
                        onSuccess = { (tok, acc) ->
                            onAuthenticated(tok, acc)
                            route = ZagerRoute.Friends
                            api.getFriends(ZagerPreferences.DEFAULT_SERVER_URL, tok).onSuccess { friends = it }
                            null
                        },
                        onFailure = { it.message ?: "Không thể kết nối máy chủ Zager" }
                    )
                },
                onLogin = { username, password ->
                    val res = api.login(ZagerPreferences.DEFAULT_SERVER_URL, username, password)
                    res.fold(
                        onSuccess = { (tok, acc) ->
                            onAuthenticated(tok, acc)
                            route = ZagerRoute.Friends
                            api.getFriends(ZagerPreferences.DEFAULT_SERVER_URL, tok).onSuccess { friends = it }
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
                                baseUrl = ZagerPreferences.DEFAULT_SERVER_URL,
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
                        api.ensureWebSocketConnected(ZagerPreferences.DEFAULT_SERVER_URL, token)
                        refreshFriendsList()
                    },
                    onSelectFriend = { friend -> openChat(friend.id) },
                    onSearchUsers = { q -> api.searchUsers(ZagerPreferences.DEFAULT_SERVER_URL, token, q) },
                    onAddFriendByUsername = { uname ->
                        val res = api.addFriend(ZagerPreferences.DEFAULT_SERVER_URL, token, uname)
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
                        resolveFileUrl = { fileId -> api.fileUrl(ZagerPreferences.DEFAULT_SERVER_URL, fileId) },
                        onBack = { route = ZagerRoute.Friends },
                        onSendText = { text ->
                            scope.launch {
                                api.sendMessage(
                                    baseUrl = ZagerPreferences.DEFAULT_SERVER_URL,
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
                                transferStatusText = "Đang tải lên..."
                                val uploaded = api.uploadFileChunked(
                                    context = context,
                                    baseUrl = ZagerPreferences.DEFAULT_SERVER_URL,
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
                                        baseUrl = ZagerPreferences.DEFAULT_SERVER_URL,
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
                            remoteSignals.resetReplayCache()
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
                                baseUrl = ZagerPreferences.DEFAULT_SERVER_URL,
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
                    onToggleNotifications = { enabled ->
                        prefs.setNotificationsEnabled(enabled)
                        if (enabled) ZagerBackgroundService.start(context)
                        else ZagerBackgroundService.stop(context)
                    },
                    onLogout = {
                        ZagerBackgroundService.stop(context)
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
                            remoteSignals.resetReplayCache()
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
