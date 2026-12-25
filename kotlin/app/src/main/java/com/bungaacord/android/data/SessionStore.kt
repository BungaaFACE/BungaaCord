package com.bungaacord.android.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.sessionDataStore by preferencesDataStore(name = "bungaacord_session")

class SessionStore(private val context: Context) {
    val session: Flow<SessionState> = context.sessionDataStore.data.map { prefs ->
        val userUuid = prefs[USER_UUID] ?: ""
        SessionState(
            backendUrl = prefs[BACKEND_URL] ?: DEFAULT_BACKEND_URL,
            userUuid = userUuid,
            trustSelfSigned = prefs[TRUST_SELF_SIGNED] ?: true,
            loggedIn = prefs[LOGGED_IN] ?: userUuid.isNotBlank(),
        )
    }

    suspend fun saveDraft(backendUrl: String, userUuid: String, trustSelfSigned: Boolean) {
        context.sessionDataStore.edit { prefs ->
            prefs[BACKEND_URL] = backendUrl.trim().trimEnd('/')
            prefs[USER_UUID] = userUuid.trim()
            prefs[TRUST_SELF_SIGNED] = trustSelfSigned
        }
    }

    suspend fun saveLogin(backendUrl: String, userUuid: String, trustSelfSigned: Boolean) {
        context.sessionDataStore.edit { prefs ->
            prefs[BACKEND_URL] = backendUrl.trim().trimEnd('/')
            prefs[USER_UUID] = userUuid.trim()
            prefs[TRUST_SELF_SIGNED] = trustSelfSigned
            prefs[LOGGED_IN] = true
        }
    }

    suspend fun saveBackendUrl(backendUrl: String, trustSelfSigned: Boolean) {
        context.sessionDataStore.edit { prefs ->
            prefs[BACKEND_URL] = backendUrl.trim().trimEnd('/')
            prefs[TRUST_SELF_SIGNED] = trustSelfSigned
        }
    }

    suspend fun clearUser() {
        context.sessionDataStore.edit { prefs ->
            prefs[LOGGED_IN] = false
        }
    }

    companion object {
        private val BACKEND_URL = stringPreferencesKey("backend_url")
        private val USER_UUID = stringPreferencesKey("user_uuid")
        private val TRUST_SELF_SIGNED = booleanPreferencesKey("trust_self_signed")
        private val LOGGED_IN = booleanPreferencesKey("logged_in")
    }
}
