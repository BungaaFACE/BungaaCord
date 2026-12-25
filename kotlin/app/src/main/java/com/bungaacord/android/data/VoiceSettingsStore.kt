package com.bungaacord.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val Context.voiceSettingsDataStore by preferencesDataStore(name = "bungaacord_voice")

class VoiceSettingsStore(private val context: Context) {
    val micVolume: Flow<Int> = context.voiceSettingsDataStore.data.map { prefs ->
        (prefs[MIC_VOLUME] ?: DEFAULT_MIC_VOLUME).coerceIn(0, 100)
    }

    val peerVolumes: Flow<Map<String, Int>> = context.voiceSettingsDataStore.data.map { prefs ->
        parsePeerVolumes(prefs[PEER_VOLUMES])
    }

    suspend fun saveMicVolume(volume: Int) {
        context.voiceSettingsDataStore.edit { prefs ->
            prefs[MIC_VOLUME] = volume.coerceIn(0, 100)
        }
    }

    suspend fun savePeerVolume(userUuid: String, volume: Int) {
        if (userUuid.isBlank()) return
        context.voiceSettingsDataStore.edit { prefs ->
            val next = parsePeerVolumes(prefs[PEER_VOLUMES]).toMutableMap()
            val clamped = volume.coerceIn(0, MAX_PEER_VOLUME)
            if (clamped == DEFAULT_PEER_VOLUME) {
                next.remove(userUuid)
            } else {
                next[userUuid] = clamped
            }
            val json = JSONObject()
            next.forEach { (uuid, value) -> json.put(uuid, value) }
            prefs[PEER_VOLUMES] = json.toString()
        }
    }

    companion object {
        const val DEFAULT_MIC_VOLUME = 70
        const val DEFAULT_PEER_VOLUME = 100
        const val MAX_PEER_VOLUME = 250
        private val MIC_VOLUME = intPreferencesKey("mic_volume")
        private val PEER_VOLUMES = stringPreferencesKey("peer_volumes")

        private fun parsePeerVolumes(raw: String?): Map<String, Int> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val json = JSONObject(raw)
                buildMap {
                    json.keys().forEach { key ->
                        put(key, json.optInt(key, DEFAULT_PEER_VOLUME).coerceIn(0, MAX_PEER_VOLUME))
                    }
                }
            }.getOrDefault(emptyMap())
        }
    }
}
