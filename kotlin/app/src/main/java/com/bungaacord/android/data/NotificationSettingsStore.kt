package com.bungaacord.android.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.notificationSettingsDataStore by preferencesDataStore(name = "bungaacord_notifications")

class NotificationSettingsStore(private val context: Context) {
    val settings: Flow<NotificationSettings> = context.notificationSettingsDataStore.data.map { prefs ->
        NotificationSettings(
            enabled = prefs[ENABLED] ?: true,
            sound = prefs[SOUND] ?: true,
            vibrate = prefs[VIBRATE] ?: true,
            preview = prefs[PREVIEW] ?: true,
            inAppSound = prefs[IN_APP_SOUND] ?: true,
        )
    }

    suspend fun save(settings: NotificationSettings) {
        context.notificationSettingsDataStore.edit { prefs ->
            prefs[ENABLED] = settings.enabled
            prefs[SOUND] = settings.sound
            prefs[VIBRATE] = settings.vibrate
            prefs[PREVIEW] = settings.preview
            prefs[IN_APP_SOUND] = settings.inAppSound
        }
    }

    companion object {
        private val ENABLED = booleanPreferencesKey("enabled")
        private val SOUND = booleanPreferencesKey("sound")
        private val VIBRATE = booleanPreferencesKey("vibrate")
        private val PREVIEW = booleanPreferencesKey("preview")
        private val IN_APP_SOUND = booleanPreferencesKey("in_app_sound")
    }
}
