package com.bungaacord.android.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bungaacord.android.AppUpdater
import com.bungaacord.android.AppVisibility
import com.bungaacord.android.BuildConfig
import com.bungaacord.android.ChatConnectionService
import com.bungaacord.android.ChatSession
import com.bungaacord.android.FcmSupport
import com.bungaacord.android.MessageNotifier
import com.bungaacord.android.ReadStateStore
import com.bungaacord.android.SoundPlayer
import com.bungaacord.android.data.AdminUser
import com.bungaacord.android.data.ApiClient
import com.bungaacord.android.data.ApiException
import com.bungaacord.android.data.ChatAttachment
import com.bungaacord.android.data.ChatMessage
import com.bungaacord.android.data.NotificationSettings
import com.bungaacord.android.data.NotificationSettingsStore
import com.bungaacord.android.data.VoiceSettingsStore
import com.bungaacord.android.data.PendingAttachment
import com.bungaacord.android.data.RoomMember
import com.bungaacord.android.data.SessionStore
import com.bungaacord.android.data.UserProfile
import com.bungaacord.android.data.VoiceRoom
import com.bungaacord.android.data.parseChatMessage
import com.bungaacord.android.data.parseReactions
import com.bungaacord.android.data.parseRoomMembers
import com.bungaacord.android.voice.VoiceEngine
import com.bungaacord.android.voice.VoiceForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class UiState(
    val loading: Boolean = true,
    val loggedIn: Boolean = false,
    val backendUrl: String = "",
    val userUuid: String = "",
    val trustSelfSigned: Boolean = true,
    val user: UserProfile? = null,
    val rooms: List<VoiceRoom> = emptyList(),
    val roomMembers: Map<String, List<RoomMember>> = emptyMap(),
    val currentRoom: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val lastReadId: Int = 0,
    val unreadAnchorId: Int? = null,
    val chatReady: Boolean = false,
    val chatOpenEpoch: Int = 0,
    val pendingAttachments: List<PendingAttachment> = emptyList(),
    val replyTo: ChatMessage? = null,
    val editing: ChatMessage? = null,
    val reactionEmojis: List<String> = emptyList(),
    val reactionKeywords: Map<String, String> = emptyMap(),
    val connected: Boolean = false,
    val micMuted: Boolean = false,
    val deafened: Boolean = false,
    val error: String? = null,
    val sending: Boolean = false,
    val adminUsers: List<AdminUser> = emptyList(),
    val adminLoading: Boolean = false,
    val speakingUuids: Set<String> = emptySet(),
    val notificationSettings: NotificationSettings = NotificationSettings(),
    val micVolume: Int = VoiceSettingsStore.DEFAULT_MIC_VOLUME,
    val peerVolumes: Map<String, Int> = emptyMap(),
    val availableUpdate: String? = null,
    val updateDownloading: Boolean = false,
    val updateProgress: Int = 0,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val sessionStore = SessionStore(application)
    private val notificationSettingsStore = NotificationSettingsStore(application)
    private val voiceSettingsStore = VoiceSettingsStore(application)
    private val appUpdater = AppUpdater(application)
    private var pendingUpdate: com.bungaacord.android.AppUpdate? = null
    private val api = ApiClient(application)
    private val sounds = SoundPlayer(application)
    private val voice = VoiceEngine(
        application,
        api,
        sendSignal = { target, data ->
            ChatSession.send(
                JSONObject()
                    .put("type", "signal")
                    .put("target", target)
                    .put("data", data)
            )
        },
        onSpeaking = { uuid, speaking ->
            _state.update { current ->
                val next = current.speakingUuids.toMutableSet()
                if (speaking) next.add(uuid) else next.remove(uuid)
                if (next == current.speakingUuids) current else current.copy(speakingUuids = next)
            }
        },
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private var pendingVoiceStop: Job? = null
    private var started = false
    private var micMutedBeforeDeafen = false
    private val voiceStartMutex = Mutex()
    private var markReadJob: Job? = null
    private var pendingReadId = 0

    init {
        viewModelScope.launch {
            sessionStore.session.collect { session ->
                _state.update {
                    it.copy(
                        backendUrl = session.backendUrl,
                        userUuid = session.userUuid,
                        trustSelfSigned = session.trustSelfSigned,
                    )
                }
                if (!started) {
                    started = true
                    if (session.loggedIn && session.userUuid.isNotBlank()) {
                        login(session.backendUrl, session.userUuid, session.trustSelfSigned, persist = false)
                    } else {
                        _state.update { it.copy(loading = false, loggedIn = false) }
                    }
                }
            }
        }
        viewModelScope.launch {
            notificationSettingsStore.settings.collect { settings ->
                _state.update { it.copy(notificationSettings = settings) }
                MessageNotifier.ensureChannel(getApplication())
            }
        }
        viewModelScope.launch {
            voiceSettingsStore.micVolume.collect { volume ->
                _state.update { it.copy(micVolume = volume) }
                voice.updateMicVolume(volume)
            }
        }
        viewModelScope.launch {
            voiceSettingsStore.peerVolumes.collect { volumes ->
                _state.update { it.copy(peerVolumes = volumes) }
                voice.updatePeerVolumes(volumes)
            }
        }
        viewModelScope.launch {
            ChatSession.connected.collect { connected ->
                _state.update { it.copy(connected = connected) }
                if (connected) sendChatPresence(AppVisibility.visible)
            }
        }
        viewModelScope.launch {
            ChatSession.events.collect { json -> onSessionMessage(json) }
        }
        viewModelScope.launch { checkForUpdates() }
        viewModelScope.launch {
            ChatSession.errors.collect { error ->
                _state.update { it.copy(error = error) }
            }
        }
    }

    fun login(backendUrl: String, userUuid: String, trustSelfSigned: Boolean, persist: Boolean = true) {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    loading = true,
                    error = null,
                    backendUrl = backendUrl.trim().trimEnd('/'),
                    userUuid = userUuid.trim(),
                    trustSelfSigned = trustSelfSigned,
                )
            }
            try {
                if (persist) {
                    sessionStore.saveDraft(backendUrl, userUuid, trustSelfSigned)
                }
                api.configure(backendUrl, userUuid, trustSelfSigned)
                val user = withContext(Dispatchers.IO) { api.fetchUser() }
                if (persist) {
                    sessionStore.saveLogin(backendUrl, userUuid, trustSelfSigned)
                }
                voice.localUuid = user.uuid
                _state.update {
                    it.copy(
                        loading = false,
                        loggedIn = true,
                        user = user,
                        backendUrl = api.backendUrl,
                        userUuid = user.uuid,
                        trustSelfSigned = trustSelfSigned,
                    )
                }
                refreshRooms()
                refreshMessages()
                loadReactions()
                loadReactionKeywords()
                ChatConnectionService.start(getApplication())
                FcmSupport.registerCurrentToken(getApplication())
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        loading = false,
                        loggedIn = false,
                        error = error.message ?: "Не удалось войти",
                    )
                }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            leaveRoom()
            FcmSupport.unregisterCurrentToken(getApplication())
            sessionStore.clearUser()
            ChatConnectionService.stop(getApplication())
            _state.update {
                UiState(
                    loading = false,
                    loggedIn = false,
                    backendUrl = it.backendUrl,
                    userUuid = it.userUuid.ifBlank { it.user?.uuid.orEmpty() },
                    trustSelfSigned = it.trustSelfSigned,
                    notificationSettings = it.notificationSettings,
                    micVolume = it.micVolume,
                    peerVolumes = it.peerVolumes,
                )
            }
        }
    }

    fun saveNotificationSettings(settings: NotificationSettings) {
        viewModelScope.launch {
            notificationSettingsStore.save(settings)
        }
    }

    fun saveMicVolume(volume: Int) {
        val next = volume.coerceIn(0, 100)
        _state.update { it.copy(micVolume = next) }
        voice.updateMicVolume(next)
        viewModelScope.launch {
            voiceSettingsStore.saveMicVolume(next)
        }
    }

    fun dismissUpdate() {
        pendingUpdate = null
        _state.update { it.copy(availableUpdate = null, updateDownloading = false, updateProgress = 0) }
    }

    fun installUpdate() {
        val update = pendingUpdate ?: return
        val app = getApplication<Application>()
        if (!appUpdater.canInstallPackages()) {
            app.startActivity(appUpdater.installPermissionIntent())
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(updateDownloading = true, updateProgress = 0) }
            val file = runCatching {
                withContext(Dispatchers.IO) {
                    appUpdater.downloadApk(update) { progress ->
                        _state.update { current -> current.copy(updateProgress = progress) }
                    }
                }
            }.getOrElse { error ->
                _state.update {
                    it.copy(
                        updateDownloading = false,
                        error = error.message ?: "Не удалось скачать обновление",
                    )
                }
                return@launch
            }
            _state.update { it.copy(updateDownloading = false, updateProgress = 100) }
            runCatching { appUpdater.installApk(file) }
                .onFailure { error ->
                    _state.update { it.copy(error = error.message ?: "Не удалось открыть установщик") }
                }
        }
    }

    private suspend fun checkForUpdates() {
        val update = runCatching {
            withContext(Dispatchers.IO) {
                appUpdater.findAvailableUpdate(BuildConfig.VERSION_NAME)
            }
        }.getOrNull() ?: return
        pendingUpdate = update
        _state.update { it.copy(availableUpdate = update.version) }
    }

    fun savePeerVolume(userUuid: String, volume: Int) {
        val next = volume.coerceIn(0, VoiceSettingsStore.MAX_PEER_VOLUME)
        _state.update { current ->
            val volumes = current.peerVolumes.toMutableMap()
            if (next == VoiceSettingsStore.DEFAULT_PEER_VOLUME) {
                volumes.remove(userUuid)
            } else {
                volumes[userUuid] = next
            }
            current.copy(peerVolumes = volumes)
        }
        voice.updatePeerVolume(userUuid, next)
        viewModelScope.launch {
            voiceSettingsStore.savePeerVolume(userUuid, next)
        }
    }

    fun saveServerSettings(backendUrl: String, trustSelfSigned: Boolean) {
        viewModelScope.launch {
            sessionStore.saveBackendUrl(backendUrl, trustSelfSigned)
            val uuid = _state.value.user?.uuid ?: return@launch
            login(backendUrl, uuid, trustSelfSigned, persist = true)
        }
    }

    fun refreshRooms() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.fetchRooms() } }
                .onSuccess { rooms -> _state.update { it.copy(rooms = rooms) } }
                .onFailure { showError(it) }
        }
    }

    fun refreshMessages() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.fetchMessages() } }
                .onSuccess { history ->
                    val lastReadId = maxOf(history.lastReadId, ReadStateStore.lastReadId(getApplication()))
                    ReadStateStore.setLastReadId(getApplication(), lastReadId)
                    MessageNotifier.dropRead(getApplication(), lastReadId)
                    _state.update { current ->
                        current.copy(
                            messages = history.messages,
                            lastReadId = lastReadId,
                            unreadAnchorId = firstUnreadMessageId(
                                history.messages,
                                lastReadId,
                                current.user?.uuid,
                            ),
                            chatReady = true,
                        )
                    }
                }
                .onFailure { showError(it) }
        }
    }

    fun onChatVisible() {
        _state.update { current ->
            current.copy(
                chatReady = false,
                chatOpenEpoch = current.chatOpenEpoch + 1,
            )
        }
        sendChatPresence(true)
        if (_state.value.loggedIn) {
            refreshMessages()
        }
    }

    fun onChatHidden() {
        sendChatPresence(false)
    }

    fun markVisibleMessagesRead(maxVisibleId: Int) {
        if (!AppVisibility.visible) return
        if (maxVisibleId <= _state.value.lastReadId) return
        applyLastRead(maxVisibleId)
        pendingReadId = maxOf(pendingReadId, maxVisibleId)
        markReadJob?.cancel()
        markReadJob = viewModelScope.launch {
            delay(250)
            val readId = pendingReadId
            runCatching { withContext(Dispatchers.IO) { api.markMessagesRead(readId) } }
                .onSuccess { applyLastRead(it) }
        }
    }

    fun joinRoom(roomName: String) {
        if (_state.value.currentRoom == roomName) return
        viewModelScope.launch {
            try {
                cancelPendingVoiceStop()
                if (_state.value.currentRoom != null) {
                    leaveRoomInternal(stopVoiceNow = true)
                }
                ensureVoiceStarted()
                ChatSession.send(JSONObject().put("type", "join").put("room", roomName))
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    fun leaveRoom() {
        viewModelScope.launch { leaveRoomInternal() }
    }

    fun toggleMic() {
        if (_state.value.deafened) return
        val muted = !_state.value.micMuted
        voice.updateMicMuted(muted)
        _state.update { it.copy(micMuted = muted) }
        if (muted) sounds.playMute() else sounds.playUnmute()
        sendStatus()
    }

    fun toggleDeafen() {
        val deafened = !_state.value.deafened
        if (deafened) {
            micMutedBeforeDeafen = _state.value.micMuted
            voice.updateDeafened(true)
            voice.updateMicMuted(true)
            _state.update { it.copy(deafened = true, micMuted = true) }
        } else {
            voice.updateDeafened(false)
            voice.updateMicMuted(micMutedBeforeDeafen)
            _state.update { it.copy(deafened = false, micMuted = micMutedBeforeDeafen) }
        }
        if (deafened) sounds.playDeafen() else sounds.playUndeafen()
        sendStatus()
    }

    fun addAttachments(items: List<PendingAttachment>) {
        _state.update { current ->
            current.copy(pendingAttachments = (current.pendingAttachments + items).take(10))
        }
    }

    fun removeAttachment(uri: String) {
        _state.update { current ->
            current.copy(pendingAttachments = current.pendingAttachments.filterNot { it.uri == uri })
        }
    }

    fun startReply(message: ChatMessage) {
        _state.update { it.copy(replyTo = message, editing = null) }
    }

    fun startEdit(message: ChatMessage) {
        _state.update { it.copy(editing = message, replyTo = null, pendingAttachments = emptyList()) }
    }

    fun cancelComposerMode() {
        _state.update { it.copy(replyTo = null, editing = null) }
    }

    fun sendChat(text: String) {
        val trimmed = text.trim()
        val snapshot = _state.value
        if (snapshot.sending) return
        if (snapshot.editing != null) {
            saveEdit(trimmed)
            return
        }
        if (trimmed.isEmpty() && snapshot.pendingAttachments.isEmpty()) return

        viewModelScope.launch {
            _state.update { it.copy(sending = true, error = null) }
            try {
                val payload = JSONObject().put("type", "chat_message")
                snapshot.replyTo?.id?.let { payload.put("reply_to", it) }
                if (snapshot.pendingAttachments.isEmpty()) {
                    payload.put("content", trimmed).put("message_type", "text")
                } else {
                    val attachments = JSONArray()
                    snapshot.pendingAttachments.forEach { pending ->
                        val uploaded = withContext(Dispatchers.IO) {
                            api.uploadAttachment(Uri.parse(pending.uri), pending.displayName, pending.mimeType)
                        }
                        attachments.put(
                            JSONObject()
                                .put("url", uploaded.url)
                                .put("kind", uploaded.kind)
                        )
                    }
                    payload
                        .put("content", trimmed)
                        .put("message_type", "mixed")
                        .put("attachments", attachments)
                }
                ChatSession.send(payload)
                _state.update {
                    it.copy(
                        sending = false,
                        pendingAttachments = emptyList(),
                        replyTo = null,
                    )
                }
            } catch (error: Exception) {
                _state.update { it.copy(sending = false) }
                showError(error)
            }
        }
    }

    fun deleteMessage(message: ChatMessage) {
        val id = message.id ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.deleteMessage(id) } }
                .onFailure { showError(it) }
        }
    }

    fun toggleReaction(message: ChatMessage, emoji: String) {
        val id = message.id ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.toggleReaction(id, emoji) } }
                .onSuccess { reactions ->
                    _state.update { current ->
                        current.copy(
                            messages = current.messages.map {
                                if (it.id == id) it.copy(reactions = reactions) else it
                            }
                        )
                    }
                }
                .onFailure { showError(it) }
        }
    }

    fun uploadAvatar(uri: Uri, displayName: String, mimeType: String) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.uploadAvatar(uri, displayName, mimeType) } }
                .onSuccess {
                    _state.update { current ->
                        current.copy(user = current.user?.copy(avatar = it))
                    }
                }
                .onFailure { showError(it) }
        }
    }

    fun consumeError() {
        _state.update { it.copy(error = null) }
    }

    fun loadAdminUsers() {
        if (_state.value.user?.isAdmin != true) return
        viewModelScope.launch {
            _state.update { it.copy(adminLoading = true) }
            runCatching { withContext(Dispatchers.IO) { api.fetchAdminUsers() } }
                .onSuccess { users -> _state.update { it.copy(adminUsers = users, adminLoading = false) } }
                .onFailure {
                    _state.update { current -> current.copy(adminLoading = false) }
                    showError(it)
                }
        }
    }

    fun createAdminUser(username: String, uuid: String, isAdmin: Boolean) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.createAdminUser(username, uuid, isAdmin) } }
                .onSuccess { loadAdminUsers() }
                .onFailure { showError(it) }
        }
    }

    fun deleteAdminUser(uuid: String) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.deleteAdminUser(uuid) } }
                .onSuccess { loadAdminUsers() }
                .onFailure { showError(it) }
        }
    }

    fun avatarUrl(uuid: String): String = api.avatarUrl(uuid)
    fun mediaUrl(path: String): String = api.mediaUrl(path)
    fun emojiImageUrl(emoji: String): String = api.emojiImageUrl(emoji)

    private fun onSessionMessage(json: JSONObject) {
        when (json.optString("type")) {
            "joined" -> {
                val room = json.optString("room")
                _state.update { current ->
                    val user = current.user
                    val members = current.roomMembers.toMutableMap()
                    if (user != null && room.isNotBlank()) {
                        val list = members[room].orEmpty().toMutableList()
                        if (list.none { it.userUuid == user.uuid }) {
                            list.add(
                                RoomMember(
                                    username = user.username,
                                    userUuid = user.uuid,
                                    micMuted = current.micMuted,
                                    deafened = current.deafened,
                                )
                            )
                        }
                        members[room] = list
                    }
                    current.copy(currentRoom = room, roomMembers = members)
                }
                viewModelScope.launch {
                    try {
                        ensureVoiceStarted()
                        sounds.playJoin()
                        sendStatus()
                    } catch (error: Exception) {
                        showError(error)
                    }
                }
            }
            "peers" -> handlePeers(json.optJSONArray("peers") ?: JSONArray())
            "peer_joined" -> {
                val uuid = json.optString("user_uuid")
                if (uuid.isNotBlank() && uuid != _state.value.user?.uuid) {
                    viewModelScope.launch {
                        if (_state.value.currentRoom == null) return@launch
                        ensureVoiceStarted()
                        voice.connectToPeer(uuid, initiator = voice.shouldInitiateWith(uuid))
                    }
                }
            }
            "peer_left" -> voice.closePeer(json.optString("peer_uuid"))
            "voice_replaced" -> {
                viewModelScope.launch { leaveRoomInternal(notifyServer = false) }
            }
            "signal" -> {
                val sender = json.optString("sender")
                val data = json.optJSONObject("data") ?: JSONObject()
                viewModelScope.launch {
                    if (_state.value.currentRoom == null) return@launch
                    ensureVoiceStarted()
                    voice.handleSignal(sender, data)
                }
            }
            "user_status_total" -> {
                val data = json.optJSONObject("data") ?: JSONObject()
                _state.update { it.copy(roomMembers = parseRoomMembers(data)) }
            }
            "user_status_update" -> applyStatusUpdate(json)
            "chat_message" -> {
                val message = parseChatMessage(json)
                var added = false
                _state.update { current ->
                    if (current.messages.any { it.id != null && it.id == message.id }) current
                    else {
                        added = true
                        current.copy(messages = current.messages + message)
                    }
                }
                if (added && message.userUuid == _state.value.user?.uuid) {
                    message.id?.let { markVisibleMessagesRead(it) }
                }
                if (added && message.userUuid != _state.value.user?.uuid) {
                    val settings = _state.value.notificationSettings
                    if (AppVisibility.visible && settings.inAppSound) {
                        sounds.playMessage()
                    }
                }
            }
            "chat_read" -> {
                val lastReadId = json.optInt("last_read_id")
                if (lastReadId > 0) applyLastRead(lastReadId)
            }
            "chat_message_deleted" -> {
                val id = json.optInt("message_id")
                _state.update { current ->
                    current.copy(messages = current.messages.filterNot { it.id == id })
                }
            }
            "chat_message_edited" -> {
                val edited = parseChatMessage(json)
                _state.update { current ->
                    current.copy(messages = current.messages.map { if (it.id == edited.id) edited else it })
                }
            }
            "chat_message_reaction" -> {
                val id = json.optInt("message_id")
                val reactions = parseReactions(json.optJSONArray("reactions"))
                _state.update { current ->
                    current.copy(
                        messages = current.messages.map {
                            if (it.id == id) it.copy(reactions = reactions) else it
                        }
                    )
                }
            }
            "error" -> _state.update { it.copy(error = json.optString("message")) }
        }
    }

    override fun onCleared() {
        cancelPendingVoiceStop()
        if (_state.value.currentRoom != null) {
            ChatSession.send(JSONObject().put("type", "leave"))
        }
        voice.stop()
        stopVoiceService()
        sounds.release()
        super.onCleared()
    }

    private fun applyLastRead(lastReadId: Int) {
        val next = maxOf(_state.value.lastReadId, lastReadId)
        ReadStateStore.setLastReadId(getApplication(), next)
        MessageNotifier.dropRead(getApplication(), next)
        if (next != _state.value.lastReadId) {
            _state.update { it.copy(lastReadId = next) }
        }
    }

    private fun sendChatPresence(visible: Boolean) {
        ChatSession.send(
            JSONObject()
                .put("type", "chat_presence")
                .put("visible", visible)
        )
    }

    private fun handlePeers(peers: JSONArray) {
        viewModelScope.launch {
            if (_state.value.currentRoom == null) return@launch
            ensureVoiceStarted()
            for (i in 0 until peers.length()) {
                val peer = peers.optJSONObject(i) ?: continue
                val uuid = peer.optString("user_uuid")
                if (uuid.isBlank() || uuid == _state.value.user?.uuid) continue
                voice.connectToPeer(uuid, initiator = voice.shouldInitiateWith(uuid))
            }
        }
    }

    private fun applyStatusUpdate(json: JSONObject) {
        val roomRaw = json.optString("room")
        val username = json.optString("username")
        val uuid = json.optString("user_uuid")
        _state.update { current ->
            val members = current.roomMembers.toMutableMap()
            if (roomRaw.startsWith("!")) {
                val room = roomRaw.removePrefix("!")
                members[room] = members[room].orEmpty().filterNot { it.username == username || it.userUuid == uuid }
            } else {
                val list = members[roomRaw].orEmpty().toMutableList()
                val updated = RoomMember(
                    username = username,
                    userUuid = uuid,
                    micMuted = json.optBoolean("is_mic_muted"),
                    deafened = json.optBoolean("is_deafened"),
                )
                val index = list.indexOfFirst { it.userUuid == uuid || it.username == username }
                if (index >= 0) list[index] = updated else list.add(updated)
                members[roomRaw] = list
            }
            current.copy(roomMembers = members)
        }
    }

    private fun saveEdit(text: String) {
        val editing = _state.value.editing ?: return
        val id = editing.id ?: return
        viewModelScope.launch {
            _state.update { it.copy(sending = true) }
            try {
                val updated = withContext(Dispatchers.IO) {
                    api.editMessage(id, text, editing.attachments)
                }
                _state.update { current ->
                    current.copy(
                        sending = false,
                        editing = null,
                        messages = current.messages.map { if (it.id == id) updated else it },
                    )
                }
            } catch (error: Exception) {
                _state.update { it.copy(sending = false) }
                showError(error)
            }
        }
    }

    private suspend fun leaveRoomInternal(stopVoiceNow: Boolean = false, notifyServer: Boolean = true) {
        val wasInRoom = _state.value.currentRoom != null
        if (wasInRoom) {
            if (notifyServer) {
                ChatSession.send(JSONObject().put("type", "leave"))
            }
            sounds.playDisconnect()
        }
        stopVoiceService()
        _state.update { current ->
            val room = current.currentRoom
            val uuid = current.user?.uuid
            val members = current.roomMembers.toMutableMap()
            if (room != null && uuid != null) {
                members[room] = members[room].orEmpty().filterNot { it.userUuid == uuid }
            }
            current.copy(
                currentRoom = null,
                micMuted = false,
                deafened = false,
                roomMembers = members,
                speakingUuids = emptySet(),
            )
        }
        if (wasInRoom && !stopVoiceNow) {
            voiceStartMutex.withLock {
                voice.stop(resetAudioMode = false)
            }
            pendingVoiceStop?.cancel()
            pendingVoiceStop = viewModelScope.launch {
                delay(2200)
                voiceStartMutex.withLock {
                    voice.releaseCallAudio()
                }
            }
        } else {
            cancelPendingVoiceStop()
            voiceStartMutex.withLock {
                voice.stop()
            }
        }
    }

    private fun cancelPendingVoiceStop() {
        pendingVoiceStop?.cancel()
        pendingVoiceStop = null
    }

    private fun sendStatus() {
        val room = _state.value.currentRoom ?: return
        ChatSession.send(
            JSONObject()
                .put("type", "user_status_update")
                .put("room", room)
                .put("is_mic_muted", _state.value.micMuted)
                .put("is_deafened", _state.value.deafened)
                .put("is_streaming", false)
        )
    }

    private fun loadReactions() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.fetchReactionEmojis() } }
                .onSuccess { emojis -> _state.update { it.copy(reactionEmojis = emojis) } }
        }
    }

    private fun loadReactionKeywords() {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { api.fetchReactionKeywords() } }
                .onSuccess { keywords -> _state.update { it.copy(reactionKeywords = keywords) } }
        }
    }

    private suspend fun ensureVoiceStarted() {
        voiceStartMutex.withLock {
            voice.start(_state.value.user?.uuid.orEmpty())
            startVoiceService()
        }
    }

    private fun startVoiceService() {
        val context = getApplication<Application>()
        ContextCompat.startForegroundService(context, Intent(context, VoiceForegroundService::class.java))
    }

    private fun stopVoiceService() {
        val context = getApplication<Application>()
        context.stopService(Intent(context, VoiceForegroundService::class.java))
    }

    private fun showError(error: Throwable) {
        val message = (error as? ApiException)?.message ?: error.message ?: "Ошибка"
        _state.update { it.copy(error = message) }
    }
}

internal fun firstUnreadMessageId(
    messages: List<ChatMessage>,
    lastReadId: Int,
    userUuid: String?,
): Int? {
    return messages.firstOrNull { message ->
        val id = message.id ?: return@firstOrNull false
        id > lastReadId && message.userUuid != userUuid
    }?.id
}
