package com.bungaacord.android.voice

import android.content.Context
import android.util.Log
import com.bungaacord.android.data.ApiClient
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class VoiceEngine(
    context: Context,
    private val api: ApiClient,
    private val sendSignal: (target: String, data: JSONObject) -> Unit,
    private val onSpeaking: (userUuid: String, speaking: Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val peers = ConcurrentHashMap<String, PeerSession>()
    private val pendingIce = ConcurrentHashMap<String, MutableList<IceCandidate>>()
    private val signalMutexes = ConcurrentHashMap<String, Mutex>()
    private val audioRouter = CallAudioRouter(appContext)

    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var iceServers: List<PeerConnection.IceServer> = emptyList()
    private var loopSender: PeerConnection? = null
    private var loopReceiver: PeerConnection? = null
    private var speakingJob: Job? = null
    private val speakingStates = ConcurrentHashMap<String, Boolean>()
    private val startMutex = Mutex()
    @Volatile
    private var lastLocalSpeakingCheckMs = 0L

    @Volatile
    var localUuid: String = ""

    @Volatile
    var micMuted: Boolean = false

    @Volatile
    var micVolume: Float = 0.7f

    @Volatile
    var deafened: Boolean = false

    private val peerVolumes = ConcurrentHashMap<String, Int>()

    fun shouldInitiateWith(peerUuid: String): Boolean = localUuid > peerUuid

    suspend fun start(userUuid: String) = withContext(Dispatchers.IO) {
        startMutex.withLock {
            startLocked(userUuid)
        }
    }

    private suspend fun startLocked(userUuid: String) {
        localUuid = userUuid
        if (factory == null) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            audioDeviceModule = JavaAudioDeviceModule.builder(appContext)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true)
                .setSamplesReadyCallback { samples -> handleLocalSamples(samples) }
                .createAudioDeviceModule()
            factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(audioDeviceModule)
                .createPeerConnectionFactory()
        }
        iceServers = loadIceServers()
        audioRouter.start()
        ensureLocalTrack()
        startMicLoopback()
        startSpeakingMonitor()
    }

    suspend fun connectToPeer(peerUuid: String, initiator: Boolean) {
        mutexFor(peerUuid).withLock {
            val existing = peers[peerUuid]
            if (existing != null && existing.connection.connectionState() != PeerConnection.PeerConnectionState.FAILED &&
                existing.connection.connectionState() != PeerConnection.PeerConnectionState.CLOSED
            ) {
                if (initiator && existing.connection.signalingState() == PeerConnection.SignalingState.STABLE &&
                    existing.connection.localDescription == null
                ) {
                    createAndSendOffer(peerUuid, existing.connection)
                }
                return
            }
            closePeerLocked(peerUuid)
            val pc = createPeerConnection(peerUuid) ?: return
            peers[peerUuid] = PeerSession(pc)
            localTrack?.let { pc.addTrack(it, listOf("audio-stream")) }
            if (initiator) {
                createAndSendOffer(peerUuid, pc)
            }
        }
    }

    fun handleSignal(senderUuid: String, data: JSONObject) {
        scope.launch {
            mutexFor(senderUuid).withLock {
                try {
                    when (data.optString("type")) {
                        "offer" -> handleOffer(senderUuid, data)
                        "answer" -> handleAnswer(senderUuid, data)
                        "candidate" -> handleCandidate(senderUuid, data)
                    }
                } catch (error: Exception) {
                    Log.e(TAG, "signal failed from=$senderUuid type=${data.optString("type")}", error)
                }
            }
        }
    }

    fun updateMicMuted(muted: Boolean) {
        micMuted = muted
        localTrack?.setEnabled(!muted)
        if (muted) {
            setSpeaking(localUuid, false)
        }
    }

    fun updateMicVolume(percent: Int) {
        micVolume = percent.coerceIn(0, 100) / 100f
        localTrack?.setVolume(micVolume.toDouble())
    }

    fun updateDeafened(value: Boolean) {
        deafened = value
        peers.values.forEach { session ->
            session.remoteTracks.forEach { it.setEnabled(!value) }
        }
    }

    fun updatePeerVolumes(volumes: Map<String, Int>) {
        peerVolumes.clear()
        volumes.forEach { (uuid, volume) ->
            peerVolumes[uuid] = volume.coerceIn(0, 250)
        }
        peers.forEach { (uuid, session) -> applyPeerVolume(uuid, session) }
    }

    fun updatePeerVolume(userUuid: String, volume: Int) {
        peerVolumes[userUuid] = volume.coerceIn(0, 250)
        peers[userUuid]?.let { applyPeerVolume(userUuid, it) }
    }

    private fun applyPeerVolume(userUuid: String, session: PeerSession) {
        val gain = (peerVolumes[userUuid] ?: 100) / 100.0
        session.remoteTracks.forEach { track ->
            runCatching { track.setVolume(gain) }
        }
    }

    fun closePeer(peerUuid: String) {
        scope.launch {
            mutexFor(peerUuid).withLock { closePeerLocked(peerUuid) }
        }
    }

    fun stop(resetAudioMode: Boolean = true) {
        speakingJob?.cancel()
        speakingJob = null
        speakingStates.keys.toList().forEach { setSpeaking(it, false) }
        speakingStates.clear()
        loopSender?.close()
        loopReceiver?.close()
        loopSender = null
        loopReceiver = null
        peers.keys.toList().forEach { closePeerLocked(it) }
        peers.clear()
        pendingIce.clear()
        localTrack?.dispose()
        localTrack = null
        audioSource?.dispose()
        audioSource = null
        factory?.dispose()
        factory = null
        audioDeviceModule?.release()
        audioDeviceModule = null
        if (resetAudioMode) {
            releaseCallAudio()
        }
    }

    fun releaseCallAudio() {
        audioRouter.stop()
    }

    private suspend fun handleOffer(senderUuid: String, data: JSONObject) {
        if (senderUuid <= localUuid) return
        var session = peers[senderUuid]
        if (session != null && session.connection.connectionState() == PeerConnection.PeerConnectionState.CONNECTED &&
            session.connection.signalingState() == PeerConnection.SignalingState.STABLE
        ) {
            return
        }
        if (session != null) {
            closePeerLocked(senderUuid)
        }
        val pc = createPeerConnection(senderUuid) ?: return
        session = PeerSession(pc)
        peers[senderUuid] = session
        localTrack?.let { pc.addTrack(it, listOf("audio-stream")) }

        val sdpJson = data.optJSONObject("sdp") ?: return
        pc.setRemoteSuspend(
            SessionDescription(
                SessionDescription.Type.fromCanonicalForm(sdpJson.optString("type")),
                sdpJson.optString("sdp")
            )
        )
        flushPendingIce(senderUuid, pc)
        val answer = pc.createAnswerSuspend()
        pc.setLocalSuspend(answer)
        sendSignal(
            senderUuid,
            JSONObject()
                .put("type", "answer")
                .put(
                    "sdp",
                    JSONObject()
                        .put("type", answer.type.canonicalForm())
                        .put("sdp", answer.description)
                )
        )
    }

    private suspend fun handleAnswer(senderUuid: String, data: JSONObject) {
        if (!shouldInitiateWith(senderUuid)) return
        val pc = peers[senderUuid]?.connection ?: return
        if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
        val sdpJson = data.optJSONObject("sdp") ?: return
        pc.setRemoteSuspend(
            SessionDescription(
                SessionDescription.Type.fromCanonicalForm(sdpJson.optString("type")),
                sdpJson.optString("sdp")
            )
        )
        flushPendingIce(senderUuid, pc)
    }

    private suspend fun handleCandidate(senderUuid: String, data: JSONObject) {
        val candidateJson = data.optJSONObject("candidate") ?: return
        val candidate = IceCandidate(
            candidateJson.optString("sdpMid"),
            candidateJson.optInt("sdpMLineIndex"),
            candidateJson.optString("candidate")
        )
        val pc = peers[senderUuid]?.connection
        if (pc == null || pc.remoteDescription == null) {
            pendingIce.getOrPut(senderUuid) { mutableListOf() }.add(candidate)
            return
        }
        pc.addIceCandidate(candidate)
    }

    private suspend fun createAndSendOffer(peerUuid: String, pc: PeerConnection) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }
        val offer = pc.createOfferSuspend(constraints)
        pc.setLocalSuspend(offer)
        sendSignal(
            peerUuid,
            JSONObject()
                .put("type", "offer")
                .put(
                    "sdp",
                    JSONObject()
                        .put("type", offer.type.canonicalForm())
                        .put("sdp", offer.description)
                )
        )
    }

    private fun createPeerConnection(peerUuid: String): PeerConnection? {
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        return factory?.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(channel: DataChannel?) = Unit
            override fun onRenegotiationNeeded() = Unit

            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                val sdp = candidate.sdp
                if (!sdp.contains(" typ srflx") && !sdp.contains(" typ relay")) return
                sendSignal(
                    peerUuid,
                    JSONObject()
                        .put("type", "candidate")
                        .put(
                            "candidate",
                            JSONObject()
                                .put("candidate", candidate.sdp)
                                .put("sdpMid", candidate.sdpMid)
                                .put("sdpMLineIndex", candidate.sdpMLineIndex)
                        )
                )
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track() as? AudioTrack ?: return
                track.setEnabled(!deafened)
                val session = peers[peerUuid]
                session?.remoteTracks?.add(track)
                if (session != null) {
                    applyPeerVolume(peerUuid, session)
                }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                if (newState == PeerConnection.PeerConnectionState.FAILED) {
                    scope.launch {
                        mutexFor(peerUuid).withLock { closePeerLocked(peerUuid) }
                        if (shouldInitiateWith(peerUuid)) {
                            connectToPeer(peerUuid, initiator = true)
                        }
                    }
                }
            }
        })
    }

    private fun ensureLocalTrack() {
        val currentFactory = factory ?: return
        if (localTrack != null) {
            localTrack?.setEnabled(!micMuted)
            localTrack?.setVolume(micVolume.toDouble())
            return
        }
        val constraints = MediaConstraints().apply {
            optional.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            optional.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            optional.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        }
        audioSource = currentFactory.createAudioSource(constraints)
        localTrack = currentFactory.createAudioTrack("local-audio", audioSource)
        localTrack?.setEnabled(!micMuted)
        localTrack?.setVolume(micVolume.toDouble())
    }

    private fun loadIceServers(): List<PeerConnection.IceServer> {
        val servers = mutableListOf(
            PeerConnection.IceServer.builder("stun:stun.bungaa-server.ru:3478").createIceServer()
        )
        val creds = api.fetchTurnCredentials()
        if (creds != null) {
            servers += PeerConnection.IceServer.builder("turn:turn.bungaa-server.ru:3478?transport=udp")
                .setUsername(creds.first)
                .setPassword(creds.second)
                .createIceServer()
            servers += PeerConnection.IceServer.builder("turn:turn.bungaa-server.ru:3478?transport=tcp")
                .setUsername(creds.first)
                .setPassword(creds.second)
                .createIceServer()
        }
        return servers
    }

    private fun flushPendingIce(peerUuid: String, pc: PeerConnection) {
        val queued = pendingIce.remove(peerUuid).orEmpty()
        queued.forEach { pc.addIceCandidate(it) }
    }

    private fun closePeerLocked(peerUuid: String) {
        peers.remove(peerUuid)?.connection?.close()
        pendingIce.remove(peerUuid)
        setSpeaking(peerUuid, false)
    }

    private suspend fun startMicLoopback() {
        if (loopSender != null) return
        val sender = createLoopPeer { candidate -> loopReceiver?.addIceCandidate(candidate) } ?: return
        val receiver = createLoopPeer { candidate -> loopSender?.addIceCandidate(candidate) } ?: return
        loopSender = sender
        loopReceiver = receiver
        localTrack?.let { sender.addTrack(it, listOf("local-loop")) }
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }
        val offer = sender.createOfferSuspend(constraints)
        sender.setLocalSuspend(offer)
        receiver.setRemoteSuspend(offer)
        val answer = receiver.createAnswerSuspend()
        receiver.setLocalSuspend(answer)
        sender.setRemoteSuspend(answer)
    }

    private fun createLoopPeer(onIce: (IceCandidate) -> Unit): PeerConnection? {
        return factory?.createPeerConnection(
            PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            },
            object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
                override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
                override fun onIceCandidate(candidate: IceCandidate?) {
                    if (candidate != null) onIce(candidate)
                }
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
                override fun onAddStream(stream: MediaStream?) = Unit
                override fun onRemoveStream(stream: MediaStream?) = Unit
                override fun onDataChannel(channel: DataChannel?) = Unit
                override fun onRenegotiationNeeded() = Unit
                override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                    (receiver?.track() as? AudioTrack)?.setEnabled(false)
                }
            }
        )
    }

    private fun startSpeakingMonitor() {
        if (speakingJob?.isActive == true) return
        speakingJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                peers.forEach { (uuid, session) ->
                    session.connection.getStats { report ->
                        setSpeaking(uuid, isRemoteSpeaking(report) && !deafened)
                    }
                }
                delay(150)
            }
        }
    }

    private fun handleLocalSamples(samples: JavaAudioDeviceModule.AudioSamples) {
        val now = System.currentTimeMillis()
        if (now - lastLocalSpeakingCheckMs < 150) return
        lastLocalSpeakingCheckMs = now
        val speaking = !micMuted && localRms(samples) > 120.0
        setSpeaking(localUuid, speaking)
    }

    private fun isRemoteSpeaking(report: org.webrtc.RTCStatsReport): Boolean {
        report.statsMap.values.forEach { stats ->
            if (stats.type != "inbound-rtp" && stats.type != "track") return@forEach
            val members = stats.members
            val kind = members["kind"] as? String ?: members["mediaType"] as? String
            if (kind != null && kind != "audio") return@forEach
            val level = (members["audioLevel"] as? Number)?.toDouble() ?: return@forEach
            if (level > 0.02) return true
        }
        return false
    }

    private fun localRms(samples: JavaAudioDeviceModule.AudioSamples): Double {
        val data = samples.data
        if (data.size < 2) return 0.0
        var sum = 0.0
        var count = 0
        var index = 0
        while (index + 1 < data.size) {
            val value = ((data[index + 1].toInt() shl 8) or (data[index].toInt() and 0xff)).toShort().toInt()
            sum += value * value
            count++
            index += 2
        }
        return if (count == 0) 0.0 else sqrt(sum / count)
    }

    private fun setSpeaking(userUuid: String, speaking: Boolean) {
        if (userUuid.isBlank()) return
        val previous = speakingStates.put(userUuid, speaking)
        if (previous == speaking) return
        onSpeaking(userUuid, speaking)
    }

    private fun mutexFor(peerUuid: String): Mutex = signalMutexes.getOrPut(peerUuid) { Mutex() }

    companion object {
        private const val TAG = "BungaaVoice"
    }

    private data class PeerSession(
        val connection: PeerConnection,
        val remoteTracks: MutableList<AudioTrack> = mutableListOf(),
    )
}

private suspend fun PeerConnection.createOfferSuspend(constraints: MediaConstraints): SessionDescription {
    return suspendCancellableCoroutine { cont ->
        createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) cont.resume(sdp) else cont.resumeWithException(IllegalStateException("empty offer"))
            }

            override fun onCreateFailure(error: String?) {
                cont.resumeWithException(IllegalStateException(error ?: "offer failed"))
            }
        }, constraints)
    }
}

private suspend fun PeerConnection.createAnswerSuspend(): SessionDescription {
    return suspendCancellableCoroutine { cont ->
        createAnswer(object : SdpAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) cont.resume(sdp) else cont.resumeWithException(IllegalStateException("empty answer"))
            }

            override fun onCreateFailure(error: String?) {
                cont.resumeWithException(IllegalStateException(error ?: "answer failed"))
            }
        }, MediaConstraints())
    }
}

private suspend fun PeerConnection.setLocalSuspend(sdp: SessionDescription) {
    suspendCancellableCoroutine { cont ->
        setLocalDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                cont.resume(Unit)
            }

            override fun onSetFailure(error: String?) {
                cont.resumeWithException(IllegalStateException(error ?: "setLocal failed"))
            }
        }, sdp)
    }
}

private suspend fun PeerConnection.setRemoteSuspend(sdp: SessionDescription) {
    suspendCancellableCoroutine { cont ->
        setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                cont.resume(Unit)
            }

            override fun onSetFailure(error: String?) {
                cont.resumeWithException(IllegalStateException(error ?: "setRemote failed"))
            }
        }, sdp)
    }
}

private open class SdpAdapter : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription?) = Unit
    override fun onSetSuccess() = Unit
    override fun onCreateFailure(error: String?) = Unit
    override fun onSetFailure(error: String?) = Unit
}
