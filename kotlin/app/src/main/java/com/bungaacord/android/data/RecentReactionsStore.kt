package com.bungaacord.android.data

import android.content.Context
import org.json.JSONArray

class RecentReactionsStore(context: Context) {
    private val prefs = context.getSharedPreferences("bungaacord_recent_reactions", Context.MODE_PRIVATE)

    fun read(): List<String> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val emoji = array.optString(index)
                    if (emoji.isNotBlank() && emoji !in this) add(emoji)
                    if (size >= LIMIT) break
                }
            }
        }.getOrDefault(emptyList())
    }

    fun remember(emoji: String): List<String> {
        if (emoji.isBlank()) return read()
        val next = (listOf(emoji) + read().filterNot { it == emoji }).take(LIMIT)
        prefs.edit().putString(KEY, JSONArray(next).toString()).apply()
        return next
    }

    companion object {
        const val LIMIT = 14
        private const val KEY = "recent"
    }
}
