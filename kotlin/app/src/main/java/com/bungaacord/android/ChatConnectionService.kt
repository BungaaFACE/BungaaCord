package com.bungaacord.android

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.bungaacord.android.data.ApiClient
import com.bungaacord.android.data.NotificationSettings
import com.bungaacord.android.data.NotificationSettingsStore
import com.bungaacord.android.data.SessionState
import com.bungaacord.android.data.SessionStore
import com.bungaacord.android.data.SignalingClient
import com.bungaacord.android.data.parseChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

class ChatConnectionService : Service(), SignalingClient.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val api by lazy { ApiClient(this) }
    private val signaling by lazy { SignalingClient(api, this) }
    private var reconnectJob: Job? = null
    private var sessionJob: Job? = null
    private var settingsJob: Job? = null
    private var currentSession = SessionState()
    private var notificationSettings = NotificationSettings()
    private var uiVisible = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        ChatSession.attachSender { payload -> signaling.send(payload) }
        sessionJob = scope.launch {
            SessionStore(this@ChatConnectionService).session.collect { session ->
                currentSession = session
                if (!session.loggedIn || session.userUuid.isBlank()) {
                    signaling.disconnect()
                    ChatSession.setConnected(false)
                    stopSelf()
                    return@collect
                }
                api.configure(session.backendUrl, session.userUuid, session.trustSelfSigned)
                signaling.connect()
            }
        }
        settingsJob = scope.launch {
            NotificationSettingsStore(this@ChatConnectionService).settings.collect { settings ->
                notificationSettings = settings
                updateForegroundState()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UI_VISIBLE -> uiVisible = true
            ACTION_UI_HIDDEN -> uiVisible = false
        }
        sendChatPresence()
        updateForegroundState()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        reconnectJob?.cancel()
        sessionJob?.cancel()
        settingsJob?.cancel()
        signaling.disconnect()
        ChatSession.attachSender(null)
        ChatSession.setConnected(false)
        scope.cancel()
        super.onDestroy()
    }

    override fun onOpen() {
        reconnectJob?.cancel()
        ChatSession.setConnected(true)
        sendChatPresence()
    }

    override fun onClosed(reason: String) {
        ChatSession.setConnected(false)
        scheduleReconnect()
    }

    override fun onFailure(error: String) {
        ChatSession.emitError(error)
    }

    override fun onMessage(json: JSONObject) {
        if (json.optString("type") == "ping") {
            signaling.send(JSONObject().put("type", "pong"))
            return
        }
        ChatSession.emit(json)
        when (json.optString("type")) {
            "chat_read" -> {
                val lastReadId = json.optInt("last_read_id")
                if (lastReadId > 0) {
                    ReadStateStore.setLastReadId(this, lastReadId)
                    MessageNotifier.dropRead(this, lastReadId)
                }
            }
            "chat_message" -> {
                if (AppVisibility.visible) return
                val message = parseChatMessage(json)
                if (message.userUuid == currentSession.userUuid) return
                if (!notificationSettings.enabled) return
                MessageNotifier.show(this, message, notificationSettings)
            }
        }
    }

    private fun sendChatPresence() {
        signaling.send(
            JSONObject()
                .put("type", "chat_presence")
                .put("visible", uiVisible && AppVisibility.visible)
        )
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            delay(3000)
            if (currentSession.loggedIn && currentSession.userUuid.isNotBlank()) {
                signaling.connect()
            }
        }
    }

    private fun updateForegroundState() {
        val keepAlive = !FcmSupport.available && !uiVisible && currentSession.loggedIn && notificationSettings.enabled
        if (keepAlive) {
            startAsForeground()
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, BungaaCordApp.CONNECTION_CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.chat_connection_notification_text))
            .setSmallIcon(R.drawable.ic_stat_voice)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 43
        private const val ACTION_UI_VISIBLE = "com.bungaacord.android.UI_VISIBLE"
        private const val ACTION_UI_HIDDEN = "com.bungaacord.android.UI_HIDDEN"

        @Volatile
        var running: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, ChatConnectionService::class.java)
            context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ChatConnectionService::class.java))
        }

        fun setUiVisible(context: Context, visible: Boolean) {
            if (!running) return
            val action = if (visible) ACTION_UI_VISIBLE else ACTION_UI_HIDDEN
            val intent = Intent(context, ChatConnectionService::class.java).setAction(action)
            if (visible) {
                context.startService(intent)
            } else {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        suspend fun startIfLoggedIn(context: Context) {
            if (FcmSupport.available) return
            val session = SessionStore(context).session.first()
            val settings = NotificationSettingsStore(context).settings.first()
            if (session.loggedIn && session.userUuid.isNotBlank() && settings.enabled) {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, ChatConnectionService::class.java).setAction(ACTION_UI_HIDDEN)
                )
            }
        }
    }
}
