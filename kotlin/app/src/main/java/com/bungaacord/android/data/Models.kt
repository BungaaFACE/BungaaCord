package com.bungaacord.android.data

data class UserProfile(
    val uuid: String,
    val username: String,
    val isAdmin: Boolean,
    val avatar: String?,
)

data class AdminUser(
    val uuid: String,
    val username: String,
    val isAdmin: Boolean,
)

data class VoiceRoom(
    val id: Int,
    val name: String,
)

data class RoomMember(
    val username: String,
    val userUuid: String,
    val micMuted: Boolean,
    val deafened: Boolean,
)

data class ChatAttachment(
    val url: String,
    val kind: String,
)

data class ChatHistory(
    val messages: List<ChatMessage>,
    val lastReadId: Int,
)

data class ReplyInfo(
    val id: Int,
    val username: String,
    val content: String,
    val deleted: Boolean,
)

data class ReactionUser(
    val uuid: String,
    val username: String,
)

data class MessageReaction(
    val emoji: String,
    val count: Int,
    val users: List<ReactionUser>,
)

data class ChatMessage(
    val id: Int?,
    val type: String,
    val content: String,
    val attachments: List<ChatAttachment>,
    val datetime: String,
    val userUuid: String,
    val username: String,
    val edited: Boolean,
    val reply: ReplyInfo?,
    val reactions: List<MessageReaction>,
)

data class PendingAttachment(
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val kind: String,
)

data class SessionState(
    val backendUrl: String = DEFAULT_BACKEND_URL,
    val userUuid: String = "",
    val trustSelfSigned: Boolean = true,
    val loggedIn: Boolean = false,
)

data class NotificationSettings(
    val enabled: Boolean = true,
    val sound: Boolean = true,
    val vibrate: Boolean = true,
    val preview: Boolean = true,
    val inAppSound: Boolean = true,
)

val DEFAULT_BACKEND_URL: String = com.bungaacord.android.BuildConfig.DEFAULT_BACKEND_URL
