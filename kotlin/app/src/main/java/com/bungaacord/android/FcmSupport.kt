package com.bungaacord.android

import android.content.Context
import android.util.Log
import com.bungaacord.android.data.ApiClient
import com.bungaacord.android.data.SessionStore
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

object FcmSupport {
    private const val TAG = "FcmSupport"

    @Volatile
    var available: Boolean = false
        private set

    fun initialize(context: Context) {
        available = false
        if (!BuildConfig.FCM_ENABLED) {
            Log.i(TAG, "google-services.json is missing, Firebase Cloud Messaging is disabled")
            return
        }
        available = runCatching {
            val app = FirebaseApp.initializeApp(context) ?: FirebaseApp.getApps(context).firstOrNull()
            app != null
        }.getOrElse { error ->
            Log.w(TAG, "Firebase initialization failed", error)
            false
        }
    }

    fun registerCurrentToken(context: Context) {
        if (!available) return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val token = FirebaseMessaging.getInstance().token.await()
                registerToken(context, token)
            }.onFailure { error ->
                Log.w(TAG, "Failed to register FCM token", error)
            }
        }
    }

    fun registerToken(context: Context, token: String) {
        if (!available || token.isBlank()) return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val session = SessionStore(context).session.first()
                if (!session.loggedIn || session.userUuid.isBlank()) return@runCatching
                val api = ApiClient(context)
                api.configure(session.backendUrl, session.userUuid, session.trustSelfSigned)
                api.registerPushToken(token)
            }.onFailure { error ->
                Log.w(TAG, "Failed to send FCM token to backend", error)
            }
        }
    }

    fun unregisterCurrentToken(context: Context) {
        if (!available) return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val session = SessionStore(context).session.first()
                if (session.userUuid.isBlank()) return@runCatching
                val token = FirebaseMessaging.getInstance().token.await()
                val api = ApiClient(context)
                api.configure(session.backendUrl, session.userUuid, session.trustSelfSigned)
                api.unregisterPushToken(token)
            }.onFailure { error ->
                Log.w(TAG, "Failed to unregister FCM token", error)
            }
        }
    }
}
