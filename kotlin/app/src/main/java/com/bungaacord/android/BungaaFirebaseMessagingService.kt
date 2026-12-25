package com.bungaacord.android

import com.bungaacord.android.data.ChatAttachment
import com.bungaacord.android.data.ChatMessage
import com.bungaacord.android.data.NotificationSettingsStore
import com.bungaacord.android.data.SessionStore
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class BungaaFirebaseMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        FcmSupport.registerToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        if (data["type"] == "chat_read") {
            val lastReadId = data["last_read_id"]?.toIntOrNull() ?: return
            ReadStateStore.setLastReadId(applicationContext, lastReadId)
            MessageNotifier.dropRead(applicationContext, lastReadId)
            return
        }
        if (AppVisibility.visible) return
        if (data["type"] != "chat_message") return

        runBlocking {
            val session = SessionStore(applicationContext).session.first()
            if (!session.loggedIn) return@runBlocking
            if (data["user_uuid"] == session.userUuid) return@runBlocking
            val settings = NotificationSettingsStore(applicationContext).settings.first()
            if (!settings.enabled) return@runBlocking

            val attachments = data["attachments"].orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { kind -> ChatAttachment(url = "", kind = kind) }
            MessageNotifier.show(
                applicationContext,
                ChatMessage(
                    id = data["id"]?.toIntOrNull(),
                    type = "chat_message",
                    content = data["content"].orEmpty(),
                    attachments = attachments,
                    datetime = "",
                    userUuid = data["user_uuid"].orEmpty(),
                    username = data["username"].orEmpty(),
                    edited = false,
                    reply = null,
                    reactions = emptyList(),
                ),
                settings,
            )
        }
    }
}
