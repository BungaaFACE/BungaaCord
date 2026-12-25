package com.bungaacord.android.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class ApiClient(
    private val context: Context,
) {
    @Volatile
    var backendUrl: String = DEFAULT_BACKEND_URL
        private set

    @Volatile
    var userUuid: String = ""
        private set

    @Volatile
    private var client: OkHttpClient = buildClient(trustSelfSigned = true)

    fun configure(backendUrl: String, userUuid: String, trustSelfSigned: Boolean) {
        this.backendUrl = backendUrl.trim().trimEnd('/')
        this.userUuid = userUuid.trim()
        this.client = buildClient(trustSelfSigned)
    }

    fun httpClient(): OkHttpClient = client

    fun mediaUrl(path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        return backendUrl + path
    }

    fun avatarUrl(uuid: String): String = "$backendUrl/static/avatars/${uuid}_avatar.jpg"

    fun emojiImageUrl(emoji: String): String {
        val encoded = URLEncoder.encode(emoji, Charsets.UTF_8.name())
        return "$backendUrl/api/emoji-image?user=$userUuid&emoji=$encoded"
    }

    fun fetchUser(): UserProfile {
        val json = getJson("/api/user?user=$userUuid")
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Пользователь не найден" })
        }
        return parseUser(json.getJSONObject("user"))
    }

    fun fetchRooms(): List<VoiceRoom> {
        val json = getJson("/api/rooms?user=$userUuid")
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось загрузить каналы" })
        }
        return parseRooms(json.optJSONArray("rooms") ?: JSONArray())
    }

    fun fetchMessages(limit: Int = 50): ChatHistory {
        val json = getJson("/api/messages?user=$userUuid&limit=$limit")
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось загрузить сообщения" })
        }
        val messages = parseMessages(json.optJSONArray("messages") ?: JSONArray())
        val fallbackLastRead = messages.maxOfOrNull { it.id ?: 0 } ?: 0
        val lastReadId = if (json.has("last_read_id")) json.optInt("last_read_id") else fallbackLastRead
        return ChatHistory(messages = messages, lastReadId = lastReadId)
    }

    fun markMessagesRead(lastReadId: Int): Int {
        val body = JSONObject().put("last_read_id", lastReadId).toString()
            .toRequestBody("application/json".toMediaType())
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/api/messages/read?user=$userUuid")
                .post(body)
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось отметить сообщения прочитанными" })
        }
        return json.optInt("last_read_id", lastReadId)
    }

    fun fetchReactionEmojis(): List<String> {
        val json = getJson("/api/messages/reactions?user=$userUuid")
        val array = json.optJSONArray("emojis") ?: JSONArray()
        return buildList {
            for (i in 0 until array.length()) {
                add(array.getString(i))
            }
        }
    }

    fun fetchReactionKeywords(): Map<String, String> {
        val json = getJson("/api/messages/reactions/keywords?user=$userUuid")
        val keywords = json.optJSONObject("keywords") ?: JSONObject()
        return buildMap {
            val keys = keywords.keys()
            while (keys.hasNext()) {
                val emoji = keys.next()
                put(emoji, keywords.optString(emoji))
            }
        }
    }

    fun fetchAdminUsers(): List<AdminUser> {
        val json = getJson("/admin/api/users?user=$userUuid")
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось загрузить пользователей" })
        }
        val array = json.optJSONArray("users") ?: JSONArray()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                add(
                    AdminUser(
                        uuid = item.optString("uuid"),
                        username = item.optString("username"),
                        isAdmin = item.optBoolean("is_admin") || item.optInt("is_admin") == 1,
                    )
                )
            }
        }
    }

    fun createAdminUser(username: String, uuid: String, isAdmin: Boolean) {
        val body = JSONObject()
            .put("username", username)
            .put("uuid", uuid)
            .put("is_admin", isAdmin)
            .toString()
            .toRequestBody("application/json".toMediaType())
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/admin/api/users?user=$userUuid")
                .post(body)
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось создать пользователя" })
        }
    }

    fun deleteAdminUser(targetUuid: String) {
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/admin/api/users?user=$userUuid&uuid=$targetUuid")
                .delete()
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось удалить пользователя" })
        }
    }

    fun toggleReaction(messageId: Int, emoji: String): List<MessageReaction> {
        val body = JSONObject().put("emoji", emoji).toString()
            .toRequestBody("application/json".toMediaType())
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/api/messages/reaction?user=$userUuid&id=$messageId")
                .post(body)
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось поставить реакцию" })
        }
        return parseReactions(json.optJSONArray("reactions"))
    }

    fun deleteMessage(messageId: Int) {
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/api/messages?user=$userUuid&id=$messageId")
                .delete()
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось удалить сообщение" })
        }
    }

    fun editMessage(messageId: Int, content: String, attachments: List<ChatAttachment>): ChatMessage {
        val attachmentsJson = JSONArray()
        attachments.forEach { attachment ->
            attachmentsJson.put(
                JSONObject()
                    .put("url", attachment.url)
                    .put("kind", attachment.kind)
            )
        }
        val body = JSONObject()
            .put("content", content)
            .put("attachments", attachmentsJson)
            .toString()
            .toRequestBody("application/json".toMediaType())
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/api/messages?user=$userUuid&id=$messageId")
                .put(body)
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось изменить сообщение" })
        }
        return parseChatMessage(json.getJSONObject("message"))
    }

    fun uploadAttachment(uri: Uri, displayName: String, mimeType: String): ChatAttachment {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw ApiException("Не удалось прочитать файл")
        val filename = displayName.ifBlank { "upload.${extensionForMime(mimeType)}" }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                filename,
                bytes.toRequestBody(mimeType.ifBlank { "application/octet-stream" }.toMediaType())
            )
            .build()
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/api/upload?user=$userUuid&attach=1")
                .post(body)
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось загрузить файл" })
        }
        val file = json.getJSONObject("file")
        return ChatAttachment(
            url = file.optString("url"),
            kind = file.optString("type").ifBlank { mediaKindFromUrl(file.optString("url")) },
        )
    }

    fun uploadAvatar(uri: Uri, displayName: String, mimeType: String): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw ApiException("Не удалось прочитать файл")
        val filename = displayName.ifBlank { "avatar.jpg" }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                filename,
                bytes.toRequestBody(mimeType.ifBlank { "image/jpeg" }.toMediaType())
            )
            .build()
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/api/upload_avatar?user=$userUuid")
                .post(body)
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось загрузить аватар" })
        }
        return json.getJSONObject("avatar").optString("url")
    }

    fun registerPushToken(token: String) {
        val body = JSONObject().put("token", token).toString()
            .toRequestBody("application/json".toMediaType())
        val json = requestJson(
            Request.Builder()
                .url("$backendUrl/api/push/register?user=$userUuid")
                .post(body)
                .build()
        )
        if (json.optString("status") != "ok") {
            throw ApiException(json.optString("error").ifBlank { "Не удалось зарегистрировать уведомления" })
        }
    }

    fun unregisterPushToken(token: String) {
        val body = JSONObject().put("token", token).toString()
            .toRequestBody("application/json".toMediaType())
        requestJson(
            Request.Builder()
                .url("$backendUrl/api/push/unregister?user=$userUuid")
                .post(body)
                .build()
        )
    }

    fun fetchTurnCredentials(): Pair<String, String>? {
        return try {
            val json = getJson("/api/get_turn_creds?user=$userUuid")
            val username = json.optString("turn_username")
            val password = json.optString("turn_password")
            if (username.isBlank() || password.isBlank()) null else username to password
        } catch (_: Exception) {
            null
        }
    }

    private fun getJson(path: String): JSONObject {
        return requestJson(Request.Builder().url("$backendUrl$path").get().build())
    }

    private fun requestJson(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (raw.isBlank()) {
                throw ApiException("Пустой ответ сервера (${response.code})")
            }
            val json = JSONObject(raw)
            if (!response.isSuccessful && json.optString("status") != "ok") {
                throw ApiException(json.optString("error").ifBlank { "Ошибка сервера (${response.code})" })
            }
            return json
        }
    }

    private fun extensionForMime(mimeType: String): String {
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
    }

    companion object {
        fun buildClient(trustSelfSigned: Boolean): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .pingInterval(20, TimeUnit.SECONDS)

            if (trustSelfSigned) {
                val trustAll = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
                builder.sslSocketFactory(sslContext.socketFactory, trustAll)
                builder.hostnameVerifier { _, _ -> true }
            }
            return builder.build()
        }
    }
}

class ApiException(message: String) : Exception(message)
