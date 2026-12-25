package com.bungaacord.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.bungaacord.android.data.ChatMessage
import com.bungaacord.android.data.NotificationSettings
import org.json.JSONArray
import org.json.JSONObject

object MessageNotifier {
    const val CHANNEL_ID = "chat_messages_v2"
    private const val CHANNEL_SOUND = "chat_messages_sound_v2"
    private const val CHANNEL_VIBRATE = "chat_messages_vibrate_v2"
    private const val CHANNEL_SILENT = "chat_messages_silent_v2"
    private val LEGACY_CHANNEL_IDS = listOf(
        "chat_messages",
        "chat_messages_sound",
        "chat_messages_vibrate",
        "chat_messages_silent",
    )
    private const val GROUP_KEY = "bungaacord_chat"
    private const val CHAT_NOTIFICATION_ID = 1001
    private const val PREFS_NAME = "bungaacord_notification_inbox"
    private const val PREFS_ITEMS = "items"
    private const val MAX_INBOX_ITEMS = 8
    private const val TEXT_LIMIT = 42

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        LEGACY_CHANNEL_IDS.forEach { manager.deleteNotificationChannel(it) }
        manager.createNotificationChannel(buildChannel(context, CHANNEL_ID, sound = true, vibrate = true))
        manager.createNotificationChannel(buildChannel(context, CHANNEL_SOUND, sound = true, vibrate = false))
        manager.createNotificationChannel(buildChannel(context, CHANNEL_VIBRATE, sound = false, vibrate = true))
        manager.createNotificationChannel(buildChannel(context, CHANNEL_SILENT, sound = false, vibrate = false))
    }

    fun show(
        context: Context,
        message: ChatMessage,
        settings: NotificationSettings = NotificationSettings(),
    ): Boolean {
        if (!settings.enabled) return false
        if (!canNotify(context)) return false
        val messageId = message.id
        if (messageId != null && messageId <= ReadStateStore.lastReadId(context)) return false
        ensureChannel(context)

        val item = InboxItem(
            id = message.id,
            username = message.username.ifBlank { context.getString(R.string.app_name) },
            text = notificationText(context, message, settings.preview),
            time = System.currentTimeMillis(),
        )
        val inbox = synchronized(this) {
            val next = (loadInbox(context) + item).takeLast(MAX_INBOX_ITEMS)
            saveInbox(context, next)
            next
        }
        publish(context, inbox, settings, alert = true)
        return true
    }

    fun dropRead(context: Context, lastReadId: Int) {
        val settings = NotificationSettings()
        val inbox = synchronized(this) {
            val next = loadInbox(context).filter { item ->
                val id = item.id
                id == null || id > lastReadId
            }
            saveInbox(context, next)
            next
        }
        if (inbox.isEmpty()) {
            NotificationManagerCompat.from(context).cancel(CHAT_NOTIFICATION_ID)
            return
        }
        publish(context, inbox, settings, alert = false)
    }

    fun cancelAll(context: Context) {
        synchronized(this) {
            saveInbox(context, emptyList())
        }
        NotificationManagerCompat.from(context).cancel(CHAT_NOTIFICATION_ID)
    }

    private fun publish(
        context: Context,
        inbox: List<InboxItem>,
        settings: NotificationSettings,
        alert: Boolean,
    ) {
        if (inbox.isEmpty()) {
            NotificationManagerCompat.from(context).cancel(CHAT_NOTIFICATION_ID)
            return
        }
        ensureChannel(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val latest = inbox.last()
        val channelId = channelId(settings)
        val me = Person.Builder().setName(context.getString(R.string.app_name)).build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(context.getString(R.string.app_name))
            .setGroupConversation(true)
        inbox.forEach { entry ->
            style.addMessage(
                entry.text,
                entry.time,
                Person.Builder().setName(entry.username).build(),
            )
        }
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_voice)
            .setLargeIcon(appIconBitmap(context))
            .setContentTitle(
                if (inbox.size == 1) latest.username else context.getString(R.string.app_name)
            )
            .setContentText(latest.text)
            .setStyle(style)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSound(if (alert && settings.sound) soundUri(context) else null)
            .setVibrate(if (alert && settings.vibrate) longArrayOf(0, 180, 80, 180) else longArrayOf(0))
            .setGroup(GROUP_KEY)
            .setNumber(inbox.size)
            .build()

        NotificationManagerCompat.from(context).notify(CHAT_NOTIFICATION_ID, notification)
    }

    private fun notificationText(context: Context, message: ChatMessage, preview: Boolean): String {
        if (!preview) return context.getString(R.string.chat_notification_new_message)
        val lines = mutableListOf<String>()
        val content = truncate(message.content.trim().replace(Regex("\\s+"), " "))
        if (content.isNotEmpty()) {
            lines += content
        }
        message.attachments.forEach { attachment ->
            lines += when (attachment.kind) {
                "image" -> context.getString(R.string.chat_notification_image)
                "video" -> context.getString(R.string.chat_notification_video)
                else -> context.getString(R.string.chat_notification_attachment)
            }
        }
        if (lines.isEmpty()) return context.getString(R.string.chat_notification_new_message)
        return lines.joinToString("\n")
    }

    private fun truncate(text: String): String {
        if (text.length <= TEXT_LIMIT) return text
        return text.take(TEXT_LIMIT).trimEnd() + "…"
    }

    private fun loadInbox(context: Context): List<InboxItem> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREFS_ITEMS, "[]")
            .orEmpty()
        val array = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                add(
                    InboxItem(
                        id = if (item.has("id") && !item.isNull("id")) item.optInt("id") else null,
                        username = item.optString("username"),
                        text = item.optString("text"),
                        time = item.optLong("time"),
                    )
                )
            }
        }
    }

    private fun saveInbox(context: Context, items: List<InboxItem>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("id", item.id)
                    .put("username", item.username)
                    .put("text", item.text)
                    .put("time", item.time)
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(PREFS_ITEMS, array.toString())
            .apply()
    }

    private fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun channelId(settings: NotificationSettings): String {
        return when {
            settings.sound && settings.vibrate -> CHANNEL_ID
            settings.sound -> CHANNEL_SOUND
            settings.vibrate -> CHANNEL_VIBRATE
            else -> CHANNEL_SILENT
        }
    }

    private fun buildChannel(
        context: Context,
        id: String,
        sound: Boolean,
        vibrate: Boolean,
    ): NotificationChannel {
        val name = when (id) {
            CHANNEL_SOUND -> context.getString(R.string.chat_notification_channel_sound)
            CHANNEL_VIBRATE -> context.getString(R.string.chat_notification_channel_vibrate)
            CHANNEL_SILENT -> context.getString(R.string.chat_notification_channel_silent)
            else -> context.getString(R.string.chat_notification_channel)
        }
        return NotificationChannel(
            id,
            name,
            if (sound || vibrate) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.chat_notification_channel_description)
            enableVibration(vibrate)
            vibrationPattern = if (vibrate) longArrayOf(0, 180, 80, 180) else longArrayOf(0)
            if (sound) {
                setSound(
                    soundUri(context),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            } else {
                setSound(null, null)
            }
        }
    }

    private fun soundUri(context: Context): Uri {
        return Uri.parse("android.resource://${context.packageName}/raw/message_fx")
    }

    private fun appIconBitmap(context: Context): Bitmap {
        val drawable = context.packageManager.getApplicationIcon(context.applicationInfo)
        val size = (64 * context.resources.displayMetrics.density).toInt().coerceAtLeast(128)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        return bitmap
    }

    private data class InboxItem(
        val id: Int?,
        val username: String,
        val text: String,
        val time: Long,
    )
}
