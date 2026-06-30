let voicePeerConnections = {};
let screenPeerConnections = {};
const pendingIceCandidates = {};

let iceServersCache = null;
let iceServersCacheExpiry = 0;
const ICE_SERVERS_TTL_MS = 60 * 60 * 1000;
const CONNECTION_TIMEOUT_MS = 30000;

function filterIceCandidate(candidate) {
    if (!candidate?.candidate) return false;

    let type = candidate.type;
    if (!type) {
        const match = candidate.candidate.match(/\btyp\s+(\w+)/);
        if (match) type = match[1];
    }

    return type === 'srflx' || type === 'relay';
}

async function getIceServers(userUuid) {
    const now = Date.now();
    if (iceServersCache && now < iceServersCacheExpiry) {
        return iceServersCache;
    }

    try {
        const response = await fetch(`${window.BACKEND_URL}/api/get_turn_creds?user=${userUuid}`);
        if (response.status !== 200) {
            throw new Error(`Failed to get turn credentials: ${response.status}`);
        }

        const data = await response.json();
        iceServersCache = {
            iceServers: [
                { urls: 'stun:stun.bungaa-server.ru:3478' },
                {
                    urls: 'turn:turn.bungaa-server.ru:3478?transport=udp',
                    username: data.turn_username,
                    credential: data.turn_password,
                },
                {
                    urls: 'turn:turn.bungaa-server.ru:3478?transport=tcp',
                    username: data.turn_username,
                    credential: data.turn_password,
                },
            ],
        };
    } catch (error) {
        console.warn('TURN credentials unavailable, using STUN only:', error.message);
        iceServersCache = {
            iceServers: [{ urls: 'stun:stun.bungaa-server.ru:3478' }],
        };
    }

    iceServersCacheExpiry = now + ICE_SERVERS_TTL_MS;
    return iceServersCache;
}

function sendSignal(targetPeerUuid, data) {
    sendWsMessage({ type: 'signal', target: targetPeerUuid, data });
}

function sendScreenSignal(targetPeerUuid, data) {
    sendWsMessage({ type: 'screen_signal', target: targetPeerUuid, data });
}

function queueIceCandidate(pc, peerUuid, candidate) {
    if (!pendingIceCandidates[peerUuid]) {
        pendingIceCandidates[peerUuid] = [];
    }
    pendingIceCandidates[peerUuid].push(candidate);
}

async function flushIceCandidates(pc, peerUuid) {
    const queued = pendingIceCandidates[peerUuid];
    if (!queued?.length) return;

    delete pendingIceCandidates[peerUuid];
    for (const candidate of queued) {
        try {
            await pc.addIceCandidate(new RTCIceCandidate(candidate));
        } catch (e) {
            console.warn(`ICE candidate flush error for ${peerUuid}:`, e.message);
        }
    }
}

function setupIceCandidateHandler(pc, peerUuid, sendCandidate) {
    pc.onicecandidate = (event) => {
        if (event.candidate && filterIceCandidate(event.candidate)) {
            sendCandidate(event.candidate);
        }
    };
}

function setupConnectionTimeout(pc, peerUuid, connectionsMap) {
    const timeout = setTimeout(() => {
        const state = pc.connectionState;
        if (state === 'connecting' || state === 'new') {
            console.error(`Connection timeout with ${peerUuid} (state: ${state})`);
            pc.close();
            if (connectionsMap[peerUuid] === pc) {
                delete connectionsMap[peerUuid];
            }
        }
    }, CONNECTION_TIMEOUT_MS);

    pc.addEventListener('connectionstatechange', () => {
        const state = pc.connectionState;
        if (state === 'connected' || state === 'failed' || state === 'closed') {
            clearTimeout(timeout);
        }
    });
}

async function addIceCandidateToPc(pc, peerUuid, candidate) {
    if (!pc.remoteDescription) {
        queueIceCandidate(pc, peerUuid, candidate);
        return;
    }
    try {
        await pc.addIceCandidate(new RTCIceCandidate(candidate));
    } catch (e) {
        console.warn(`ICE candidate error for ${peerUuid}:`, e.message);
    }
}

async function handleSignal(data) {
    const senderUuid = data.sender;
    const message = data.data;
    let pc = voicePeerConnections[senderUuid];

    try {
        if (message.type === 'offer') {
            if (pc) {
                const state = pc.connectionState;
                if (state === 'connected' || state === 'connecting') return;
                if (state === 'failed' || state === 'closed' || state === 'disconnected') {
                    pc.close();
                    delete voicePeerConnections[senderUuid];
                    pc = null;
                }
            }

            if (!pc) {
                pc = await createVoicePeerConnection(senderUuid, false);
            }

            await pc.setRemoteDescription(new RTCSessionDescription(message.sdp));
            await flushIceCandidates(pc, senderUuid);

            const answer = await pc.createAnswer();
            await pc.setLocalDescription(answer);
            sendSignal(senderUuid, { type: 'answer', sdp: pc.localDescription });

        } else if (message.type === 'answer') {
            if (!pc) return;
            await pc.setRemoteDescription(new RTCSessionDescription(message.sdp));
            await flushIceCandidates(pc, senderUuid);

        } else if (message.type === 'candidate') {
            if (!pc) return;
            await addIceCandidateToPc(pc, senderUuid, message.candidate);
        }
    } catch (err) {
        console.error(`Signal handling error from ${senderUuid}:`, err);
    }
}

async function createVoicePeerConnection(targetPeerUuid, isInitiator) {
    const existingPc = voicePeerConnections[targetPeerUuid];
    if (existingPc) {
        const state = existingPc.connectionState;
        if (state === 'connected' || state === 'connecting' || state === 'new') {
            return existingPc;
        }
        existingPc.close();
        delete voicePeerConnections[targetPeerUuid];
    }

    const iceServers = await getIceServers(currentUserUUID);
    const pc = new RTCPeerConnection(iceServers);
    voicePeerConnections[targetPeerUuid] = pc;

    setupIceCandidateHandler(pc, targetPeerUuid, (candidate) => {
        sendSignal(targetPeerUuid, { type: 'candidate', candidate });
    });

    pc.ontrack = async (event) => {
        try {
            const stream = event.streams[0];
            await createVolumeAnalyser(targetPeerUuid, stream);
            await createGainNodeForPeer(targetPeerUuid, stream);
        } catch (err) {
            console.error(`ontrack error for ${targetPeerUuid}:`, err);
        }
    };

    pc.onconnectionstatechange = () => {
        const state = pc.connectionState;
        if (state === 'failed') {
            pc.close();
            if (voicePeerConnections[targetPeerUuid] === pc) {
                delete voicePeerConnections[targetPeerUuid];
            }
            if (currentRoom && connectedPeers[targetPeerUuid] && currentUserUUID > targetPeerUuid) {
                createVoicePeerConnection(targetPeerUuid, true).catch(console.error);
            }
        } else if (state === 'closed' && voicePeerConnections[targetPeerUuid] === pc) {
            delete voicePeerConnections[targetPeerUuid];
        }
    };

    setupConnectionTimeout(pc, targetPeerUuid, voicePeerConnections);

    const streamToSend = processedStream || localStream;
    if (streamToSend) {
        streamToSend.getTracks().forEach((track) => pc.addTrack(track, streamToSend));
    }

    if (isInitiator) {
        await createOffer(pc, targetPeerUuid);
    }

    return pc;
}

async function createScreenShareConnection(targetPeerUuid) {
    const iceServers = await getIceServers(currentUserUUID);
    const pc = new RTCPeerConnection(iceServers);
    screenPeerConnections[targetPeerUuid] = pc;

    if (screenStream) {
        screenStream.getTracks().forEach((track) => pc.addTrack(track, screenStream));
    }

    setupIceCandidateHandler(pc, targetPeerUuid, (candidate) => {
        sendScreenSignal(targetPeerUuid, { type: 'candidate', candidate });
    });

    setupConnectionTimeout(pc, targetPeerUuid, screenPeerConnections);

    pc.ontrack = (event) => handleScreenRemoteTrack(targetPeerUuid, event);

    const offer = await pc.createOffer({ offerToReceiveVideo: true, offerToReceiveAudio: true });
    await pc.setLocalDescription(offer);
    sendScreenSignal(targetPeerUuid, { type: 'offer', sdp: pc.localDescription });
}

async function createScreenShareAnswerConnection(senderUuid) {
    const iceServers = await getIceServers(currentUserUUID);
    const pc = new RTCPeerConnection(iceServers);
    screenPeerConnections[senderUuid] = pc;

    setupIceCandidateHandler(pc, senderUuid, (candidate) => {
        sendScreenSignal(senderUuid, { type: 'candidate', candidate });
    });

    pc.ontrack = (event) => handleScreenRemoteTrack(senderUuid, event);

    return pc;
}

async function handleScreenSignal(data) {
    const senderUuid = data.sender;
    const message = data.data;
    let pc = screenPeerConnections[senderUuid];

    if (!pc && message.type === 'offer') {
        pc = await createScreenShareAnswerConnection(senderUuid);
    }
    if (!pc) return;

    try {
        if (message.type === 'offer') {
            await pc.setRemoteDescription(new RTCSessionDescription(message.sdp));
            await flushIceCandidates(pc, senderUuid);

            const answer = await pc.createAnswer();
            await pc.setLocalDescription(answer);
            sendScreenSignal(senderUuid, { type: 'answer', sdp: pc.localDescription });

        } else if (message.type === 'answer') {
            await pc.setRemoteDescription(new RTCSessionDescription(message.sdp));
            await flushIceCandidates(pc, senderUuid);

        } else if (message.type === 'candidate') {
            await addIceCandidateToPc(pc, senderUuid, message.candidate);
        }
    } catch (err) {
        console.error(`Screen signal error from ${senderUuid}:`, err);
    }
}

async function createOffer(pc, targetPeerUuid) {
    const offer = await pc.createOffer({ offerToReceiveAudio: true, offerToReceiveVideo: false });
    await pc.setLocalDescription(offer);
    sendSignal(targetPeerUuid, { type: 'offer', sdp: pc.localDescription });
}
