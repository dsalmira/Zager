package com.zager.app.data

enum class MessageType {
    TEXT,
    IMAGE,
    VIDEO,
    FILE,
    CALL
}

enum class AccentPreset(
    val key: String,
    val labelVi: String,
    val colorHex: Long
) {
    CYAN("cyan", "Xanh Ngọc", 0xFF22D3EE),
    VIOLET("violet", "Tím Khói", 0xFFA78BFA),
    EMERALD("emerald", "Xanh Lá", 0xFF34D399),
    AMBER("amber", "Hổ Phách", 0xFFFBBF24),
    ROSE("rose", "Hồng San Hô", 0xFFFB7185),
    BLUE("blue", "Xanh Dương", 0xFF60A5FA);

    companion object {
        fun fromKey(key: String?): AccentPreset =
            entries.firstOrNull { it.key == key } ?: CYAN
    }
}

data class UserAccount(
    val id: String,
    val username: String,
    val displayName: String,
    val bio: String,
    val avatarColor: Long,
    val createdAt: Long
)

data class Friend(
    val id: String,
    val username: String,
    val displayName: String,
    val bio: String,
    val avatarColor: Long,
    val isOnline: Boolean,
    val lastMessage: String,
    val lastMessageTime: Long,
    val unreadCount: Int = 0
)

data class SearchUserResult(
    val id: String,
    val username: String,
    val displayName: String,
    val bio: String,
    val avatarColor: Long,
    val isOnline: Boolean,
    val isFriend: Boolean
)

data class ChatMessage(
    val id: String,
    val fromUserId: String,
    val toUserId: String,
    val type: MessageType,
    val content: String,
    val fileId: String? = null,
    val fileName: String? = null,
    val fileSizeBytes: Long = 0L,
    val mimeType: String? = null,
    val timestamp: Long
)

data class IncomingCallOffer(
    val callId: String,
    val fromUserId: String,
    val fromDisplayName: String,
    val isVideo: Boolean
)

data class IncomingP2PFileOffer(
    val transferId: String,
    val fromUserId: String,
    val fromDisplayName: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val mimeType: String
)

data class ReminderItem(
    val id: Long,
    val title: String,
    val note: String,
    val triggerTimeMillis: Long,
    val isDone: Boolean
)
