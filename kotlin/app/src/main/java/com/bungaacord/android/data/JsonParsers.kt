package com.bungaacord.android.data

import org.json.JSONArray
import org.json.JSONObject

fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = optString(key)
    return value.takeIf { it.isNotBlank() && it != "null" }
}

fun parseUser(json: JSONObject): UserProfile {
    return UserProfile(
        uuid = json.optString("uuid"),
        username = json.optString("username"),
        isAdmin = json.optBoolean("is_admin") || json.optInt("is_admin") == 1,
        avatar = json.optStringOrNull("avatar"),
    )
}

fun parseRooms(array: JSONArray): List<VoiceRoom> {
    return buildList {
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            add(VoiceRoom(id = item.optInt("id"), name = item.optString("name")))
        }
    }
}

fun parseAttachments(array: JSONArray?): List<ChatAttachment> {
    if (array == null) return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = item.optString("url")
            if (url.isBlank()) continue
            val kind = item.optString("kind").ifBlank { item.optString("type") }.ifBlank { mediaKindFromUrl(url) }
            add(ChatAttachment(url = url, kind = kind))
        }
    }
}

fun parseReply(json: JSONObject?): ReplyInfo? {
    if (json == null) return null
    return ReplyInfo(
        id = json.optInt("id"),
        username = json.optString("username").ifBlank { "Unknown" },
        content = json.optString("content"),
        deleted = json.optBoolean("deleted"),
    )
}

fun parseReactions(array: JSONArray?): List<MessageReaction> {
    if (array == null) return emptyList()
    return buildList {
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val usersJson = item.optJSONArray("users")
            val users = buildList {
                if (usersJson != null) {
                    for (j in 0 until usersJson.length()) {
                        val user = usersJson.optJSONObject(j) ?: continue
                        add(
                            ReactionUser(
                                uuid = user.optString("uuid"),
                                username = user.optString("username").ifBlank { "Unknown" },
                            )
                        )
                    }
                }
            }
            add(
                MessageReaction(
                    emoji = item.optString("emoji"),
                    count = item.optInt("count", users.size),
                    users = users,
                )
            )
        }
    }
}

fun mediaKindFromUrl(url: String): String {
    val ext = url.substringAfterLast('.', "").lowercase()
    return if (ext in setOf("mp4", "webm", "ogg", "avi", "mov", "wmv", "flv", "mkv")) "video" else "image"
}

fun parseChatMessage(json: JSONObject): ChatMessage {
    val type = json.optString("type").ifBlank { json.optString("message_type") }.ifBlank { "text" }
    var content = json.optString("content")
    var attachments = parseAttachments(json.optJSONArray("attachments"))

    if (type == "mixed") {
        val parsed = runCatching { JSONObject(content) }.getOrNull()
        if (parsed != null) {
            content = parsed.optString("text")
            if (attachments.isEmpty()) {
                attachments = parseAttachments(parsed.optJSONArray("attachments"))
            }
        }
    } else if (type == "media" && content.isNotBlank()) {
        attachments = listOf(ChatAttachment(url = content, kind = mediaKindFromUrl(content)))
        content = ""
    }

    val replyJson = json.optJSONObject("reply")
    return ChatMessage(
        id = if (json.has("id") && !json.isNull("id")) json.optInt("id") else null,
        type = type,
        content = content,
        attachments = attachments,
        datetime = json.optString("datetime"),
        userUuid = json.optString("user_uuid"),
        username = json.optString("username").ifBlank { "Unknown" },
        edited = json.optBoolean("edited") || json.optInt("edited") == 1,
        reply = parseReply(replyJson),
        reactions = parseReactions(json.optJSONArray("reactions")),
    )
}

fun parseMessages(array: JSONArray): List<ChatMessage> {
    val items = buildList {
        for (i in 0 until array.length()) {
            add(parseChatMessage(array.getJSONObject(i)))
        }
    }
    return items.reversed()
}

fun parseRoomMembers(data: JSONObject): Map<String, List<RoomMember>> {
    val result = mutableMapOf<String, List<RoomMember>>()
    val rooms = data.keys()
    while (rooms.hasNext()) {
        val roomName = rooms.next()
        val users = data.optJSONObject(roomName) ?: continue
        val members = mutableListOf<RoomMember>()
        val names = users.keys()
        while (names.hasNext()) {
            val username = names.next()
            val info = users.optJSONObject(username) ?: continue
            members.add(
                RoomMember(
                    username = username,
                    userUuid = info.optString("user_uuid"),
                    micMuted = info.optBoolean("is_mic_muted"),
                    deafened = info.optBoolean("is_deafened"),
                )
            )
        }
        result[roomName] = members
    }
    return result
}
