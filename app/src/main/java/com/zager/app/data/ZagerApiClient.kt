package com.zager.app.data

import android.content.Context
import android.net.Uri
import com.zager.app.util.FileUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

sealed interface RealtimeEvent {
    data class NewMessage(val message: ChatMessage, val senderName: String) : RealtimeEvent
    data class FriendAdded(val friend: Friend) : RealtimeEvent
    data class Presence(val userId: String, val isOnline: Boolean) : RealtimeEvent
    data class CallInvite(val offer: IncomingCallOffer) : RealtimeEvent
    data class CallAccept(val callId: String, val fromUserId: String) : RealtimeEvent
    data class CallReject(val callId: String, val fromUserId: String) : RealtimeEvent
    data class CallEnd(val callId: String, val fromUserId: String) : RealtimeEvent
    data class WebRtcSignal(val callId: String, val fromUserId: String, val signalJson: String) : RealtimeEvent
    data class P2PFileOffer(val offer: IncomingP2PFileOffer) : RealtimeEvent
    data class P2PFileAccept(val transferId: String, val fromUserId: String) : RealtimeEvent
    data class P2PFileReject(val transferId: String, val fromUserId: String) : RealtimeEvent
    data class P2PFileSignal(val transferId: String, val fromUserId: String, val signalJson: String) : RealtimeEvent
}

data class UploadedFileResult(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long
)

class ZagerApiClient {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val binMediaType = "application/octet-stream".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null

    private val _wsConnected = MutableStateFlow(false)
    val wsConnected: StateFlow<Boolean> = _wsConnected.asStateFlow()

    private val _events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<RealtimeEvent> = _events.asSharedFlow()

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) error("Vui lòng nhập địa chỉ Server Cloudflare")
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun fileUrl(baseUrl: String, fileId: String): String =
        "${normalizeBaseUrl(baseUrl)}/api/files/$fileId"

    suspend fun checkHealth(baseUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/health")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Máy chủ phản hồi lỗi HTTP ${resp.code}")
                val json = JSONObject(body)
                val users = json.optInt("usersCount", 0)
                val online = json.optInt("onlineCount", 0)
                "Cloudflare Edge OK ($users tài khoản, $online đang trực tuyến)"
            }
        }
    }

    suspend fun register(
        baseUrl: String,
        username: String,
        displayName: String,
        password: String,
        bio: String,
        avatarColor: Long
    ): Result<Pair<String, UserAccount>> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("username", username)
                put("displayName", displayName)
                put("password", password)
                put("bio", bio)
                put("avatarColor", avatarColor)
            }.toString()
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/register")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) {
                    error(json.optString("error", "Đăng ký thất bại (HTTP ${resp.code})"))
                }
                val token = json.getString("token")
                val user = parseUser(json.getJSONObject("user"))
                token to user
            }
        }
    }

    suspend fun login(
        baseUrl: String,
        username: String,
        password: String
    ): Result<Pair<String, UserAccount>> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("username", username)
                put("password", password)
            }.toString()
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/login")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) {
                    error(json.optString("error", "Đăng nhập thất bại (HTTP ${resp.code})"))
                }
                val token = json.getString("token")
                val user = parseUser(json.getJSONObject("user"))
                token to user
            }
        }
    }

    suspend fun getMe(baseUrl: String, token: String): Result<UserAccount> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/me")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Phiên đăng nhập đã hết hạn")
                parseUser(JSONObject(text).getJSONObject("user"))
            }
        }
    }

    suspend fun getFriends(baseUrl: String, token: String): Result<List<Friend>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/friends")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Không thể tải danh sách bạn bè")
                val arr = JSONObject(text).getJSONArray("friends")
                buildList {
                    for (i in 0 until arr.length()) add(parseFriend(arr.getJSONObject(i)))
                }
            }
        }
    }

    suspend fun searchUsers(
        baseUrl: String,
        token: String,
        query: String
    ): Result<List<SearchUserResult>> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/users/search?q=$encoded")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Không thể tìm người dùng")
                val arr = JSONObject(text).getJSONArray("users")
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            SearchUserResult(
                                id = o.getString("id"),
                                username = o.getString("username"),
                                displayName = o.getString("displayName"),
                                bio = o.optString("bio", ""),
                                avatarColor = o.optLong("avatarColor", 0xFF22D3EE),
                                isOnline = o.optBoolean("isOnline", false),
                                isFriend = o.optBoolean("isFriend", false)
                            )
                        )
                    }
                }
            }
        }
    }

    suspend fun addFriend(
        baseUrl: String,
        token: String,
        username: String
    ): Result<Friend> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().put("username", username).toString()
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/friends/add")
                .header("Authorization", "Bearer $token")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) error(json.optString("error", "Không thể kết bạn"))
                parseFriend(json.getJSONObject("friend"))
            }
        }
    }

    suspend fun getMessages(
        baseUrl: String,
        token: String,
        friendId: String
    ): Result<List<ChatMessage>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/messages/$friendId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Không thể tải tin nhắn")
                val arr = JSONObject(text).getJSONArray("messages")
                buildList {
                    for (i in 0 until arr.length()) add(parseMessage(arr.getJSONObject(i)))
                }
            }
        }
    }

    suspend fun sendMessage(
        baseUrl: String,
        token: String,
        toUserId: String,
        type: MessageType,
        content: String,
        fileId: String? = null,
        fileName: String? = null,
        fileSizeBytes: Long = 0L,
        mimeType: String? = null
    ): Result<ChatMessage> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("toUserId", toUserId)
                put("type", type.name)
                put("content", content)
                if (fileId != null) put("fileId", fileId)
                if (fileName != null) put("fileName", fileName)
                put("fileSizeBytes", fileSizeBytes)
                if (mimeType != null) put("mimeType", mimeType)
            }.toString()

            val req = Request.Builder()
                .url("${normalizeBaseUrl(baseUrl)}/api/messages")
                .header("Authorization", "Bearer $token")
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                if (!resp.isSuccessful) error(json.optString("error", "Không thể gửi tin nhắn"))
                parseMessage(json.getJSONObject("message"))
            }
        }
    }

    /**
     * Chunked upload (512KB/chunk) into Cloudflare Durable Object SQLite so offline friends can receive media/files.
     */
    suspend fun uploadFileChunked(
        context: Context,
        baseUrl: String,
        token: String,
        uri: Uri,
        onProgress: (Float) -> Unit
    ): Result<UploadedFileResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBaseUrl(baseUrl)
            val meta = FileUtils.inspectUri(context, uri)
            val initPayload = JSONObject().apply {
                put("fileName", meta.displayName)
                put("mimeType", meta.mimeType)
                put("sizeBytes", meta.sizeBytes)
            }.toString()

            val initReq = Request.Builder()
                .url("$base/api/files/init")
                .header("Authorization", "Bearer $token")
                .post(initPayload.toRequestBody(jsonMediaType))
                .build()
            val fileId = client.newCall(initReq).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Không thể khởi tạo tải lên")
                JSONObject(txt).getString("fileId")
            }

            val chunkSize = 512 * 1024
            val buffer = ByteArray(chunkSize)
            var chunkIndex = 0
            var totalUploaded = 0L

            context.contentResolver.openInputStream(uri)?.use { input ->
                while (true) {
                    var offset = 0
                    while (offset < chunkSize) {
                        val read = input.read(buffer, offset, chunkSize - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    if (offset <= 0) break

                    val chunkBody = buffer.copyOf(offset).toRequestBody(binMediaType)
                    val chunkReq = Request.Builder()
                        .url("$base/api/files/chunk?fileId=$fileId&index=$chunkIndex")
                        .header("Authorization", "Bearer $token")
                        .post(chunkBody)
                        .build()
                    client.newCall(chunkReq).execute().use { resp ->
                        if (!resp.isSuccessful) error("Lỗi tải mảnh $chunkIndex (HTTP ${resp.code})")
                    }

                    chunkIndex++
                    totalUploaded += offset
                    if (meta.sizeBytes > 0L) {
                        onProgress((totalUploaded.toFloat() / meta.sizeBytes.toFloat()).coerceIn(0f, 0.98f))
                    }
                }
            } ?: error("Không thể đọc tệp từ thiết bị")

            val completePayload = JSONObject().apply {
                put("fileId", fileId)
                put("totalChunks", chunkIndex)
                put("sizeBytes", totalUploaded)
            }.toString()
            val completeReq = Request.Builder()
                .url("$base/api/files/complete")
                .header("Authorization", "Bearer $token")
                .post(completePayload.toRequestBody(jsonMediaType))
                .build()
            client.newCall(completeReq).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Không thể hoàn tất tải tệp")
                val json = JSONObject(txt)
                onProgress(1f)
                UploadedFileResult(
                    fileId = json.getString("fileId"),
                    fileName = json.optString("fileName", meta.displayName),
                    mimeType = json.optString("mimeType", meta.mimeType),
                    sizeBytes = json.optLong("sizeBytes", totalUploaded)
                )
            }
        }
    }

    @Synchronized
    fun ensureWebSocketConnected(baseUrl: String, token: String) {
        if (_wsConnected.value && webSocket != null) return
        connectWebSocket(baseUrl, token)
    }

    @Synchronized
    fun connectWebSocket(baseUrl: String, token: String) {
        disconnectWebSocket()
        val normalized = normalizeBaseUrl(baseUrl)
        val wsBase = when {
            normalized.startsWith("https://") -> normalized.replaceFirst("https://", "wss://")
            normalized.startsWith("http://") -> normalized.replaceFirst("http://", "ws://")
            else -> "wss://$normalized"
        }
        val req = Request.Builder()
            .url("$wsBase/ws?token=${URLEncoder.encode(token, "UTF-8")}")
            .build()

        webSocket = client.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    _wsConnected.value = true
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    runCatching {
                        val json = JSONObject(text)
                        when (json.optString("event")) {
                            "new_message" -> {
                                val msg = parseMessage(json.getJSONObject("message"))
                                _events.tryEmit(RealtimeEvent.NewMessage(msg, json.optString("senderName", "Zager")))
                            }
                            "friend_added" -> {
                                _events.tryEmit(RealtimeEvent.FriendAdded(parseFriend(json.getJSONObject("friend"))))
                            }
                            "presence" -> {
                                _events.tryEmit(
                                    RealtimeEvent.Presence(json.getString("userId"), json.optBoolean("isOnline", false))
                                )
                            }
                            "call_invite" -> {
                                _events.tryEmit(
                                    RealtimeEvent.CallInvite(
                                        IncomingCallOffer(
                                            callId = json.getString("callId"),
                                            fromUserId = json.getString("fromUserId"),
                                            fromDisplayName = json.optString("fromDisplayName", "Bạn bè"),
                                            isVideo = json.optBoolean("isVideo", false)
                                        )
                                    )
                                )
                            }
                            "call_accept" -> _events.tryEmit(RealtimeEvent.CallAccept(json.getString("callId"), json.getString("fromUserId")))
                            "call_reject" -> _events.tryEmit(RealtimeEvent.CallReject(json.getString("callId"), json.getString("fromUserId")))
                            "call_end" -> _events.tryEmit(RealtimeEvent.CallEnd(json.getString("callId"), json.getString("fromUserId")))
                            "webrtc_signal" -> _events.tryEmit(
                                RealtimeEvent.WebRtcSignal(json.getString("callId"), json.getString("fromUserId"), json.get("signal").toString())
                            )
                            "p2p_file_offer" -> _events.tryEmit(
                                RealtimeEvent.P2PFileOffer(
                                    IncomingP2PFileOffer(
                                        transferId = json.getString("transferId"),
                                        fromUserId = json.getString("fromUserId"),
                                        fromDisplayName = json.optString("fromDisplayName", "Bạn bè"),
                                        fileName = json.optString("fileName", "tep_p2p"),
                                        fileSizeBytes = json.optLong("fileSizeBytes", 0L),
                                        mimeType = json.optString("mimeType", "application/octet-stream")
                                    )
                                )
                            )
                            "p2p_file_accept" -> _events.tryEmit(
                                RealtimeEvent.P2PFileAccept(json.getString("transferId"), json.getString("fromUserId"))
                            )
                            "p2p_file_reject" -> _events.tryEmit(
                                RealtimeEvent.P2PFileReject(json.getString("transferId"), json.getString("fromUserId"))
                            )
                            "p2p_file_signal" -> _events.tryEmit(
                                RealtimeEvent.P2PFileSignal(json.getString("transferId"), json.getString("fromUserId"), json.get("signal").toString())
                            )
                        }
                    }
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    _wsConnected.value = false
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    _wsConnected.value = false
                }
            }
        )
    }

    fun disconnectWebSocket() {
        webSocket?.close(1000, "Logout")
        webSocket = null
        _wsConnected.value = false
    }

    fun sendWsPayload(json: JSONObject) {
        webSocket?.send(json.toString())
    }

    private fun parseUser(o: JSONObject): UserAccount = UserAccount(
        id = o.getString("id"),
        username = o.getString("username"),
        displayName = o.getString("displayName"),
        bio = o.optString("bio", "Đang sử dụng Zager"),
        avatarColor = o.optLong("avatarColor", 0xFF22D3EE),
        createdAt = o.optLong("createdAt", System.currentTimeMillis())
    )

    private fun parseFriend(o: JSONObject): Friend = Friend(
        id = o.getString("id"),
        username = o.getString("username"),
        displayName = o.getString("displayName"),
        bio = o.optString("bio", ""),
        avatarColor = o.optLong("avatarColor", 0xFF22D3EE),
        isOnline = o.optBoolean("isOnline", false),
        lastMessage = o.optString("lastMessage", "Bắt đầu cuộc trò chuyện trên Zager"),
        lastMessageTime = o.optLong("lastMessageTime", System.currentTimeMillis())
    )

    private fun parseMessage(o: JSONObject): ChatMessage = ChatMessage(
        id = o.getString("id"),
        fromUserId = o.getString("fromUserId"),
        toUserId = o.getString("toUserId"),
        type = runCatching { MessageType.valueOf(o.optString("type", "TEXT")) }
            .getOrDefault(MessageType.TEXT),
        content = o.optString("content", ""),
        fileId = if (o.isNull("fileId")) null else o.optString("fileId", null),
        fileName = if (o.isNull("fileName")) null else o.optString("fileName", null),
        fileSizeBytes = o.optLong("fileSizeBytes", 0L),
        mimeType = if (o.isNull("mimeType")) null else o.optString("mimeType", null),
        timestamp = o.optLong("timestamp", System.currentTimeMillis())
    )
}
