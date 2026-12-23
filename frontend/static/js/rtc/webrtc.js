let voicePeerConnections = {};
let voicePcCreating = {}; // peerUuid -> Promise<RTCPeerConnection>
let pendingIceCandidates = {}; // peerUuid -> RTCIceCandidateInit[]
let voiceSignalChains = {}; // peerUuid -> Promise (сериализация сигналов)
let voiceReconnectTimers = {};
let voiceConnectionTimeouts = {};

let iceServersCache = null;
let iceServersCacheExpiresAt = 0;
let iceServersFetchPromise = null;
const ICE_SERVERS_CACHE_TTL_MS = 5 * 60 * 1000;
const ICE_SERVERS_FALLBACK_TTL_MS = 30 * 1000;
const VOICE_CONNECTION_TIMEOUT_MS = 30000;
const VOICE_RECONNECT_DELAY_MS = 1500;

function shouldInitiateWith(peerUuid) {
    return currentUserUUID > peerUuid;
}

// Фильтрация ICE кандидатов - оставляем только srflx (STUN) и relay (TURN)
// Исключаем host кандидаты (локальные IP адреса)
function filterIceCandidate(candidate) {
    if (!candidate || !candidate.candidate) {
        return false;
    }
    
    // Оставляем только srflx (STUN - публичный IP) и relay (TURN - ретрансляция)
    if (candidate.type === 'srflx' || candidate.type === 'relay') {
        return true;
    }
    
    // Фильтруем host кандидаты (локальные IP)
    console.log(`🚫 Фильтруем ${candidate.type} ICE кандидат: ${candidate.candidate}`);
    return false;
}

function buildStunOnlyIceServers() {
    return {
        iceServers: [
            { urls: 'stun:stun.bungaa-server.ru:3478' }
        ],
    };
}

// Конфигурация ICE серверов (с кэшем и coalesce параллельных запросов)
async function getIceServers(userUuid) {
    const now = Date.now();
    if (iceServersCache && now < iceServersCacheExpiresAt) {
        return iceServersCache;
    }

    if (iceServersFetchPromise) {
        return iceServersFetchPromise;
    }

    iceServersFetchPromise = (async () => {
        try {
            console.log('🔄 Запрос TURN credentials для пользователя:', userUuid);
            const response = await fetch(`${window.BACKEND_URL}/api/get_turn_creds?user=${userUuid}`);
            
            if (response.status === 200) {
                const data = await response.json();
                console.log('✓ TURN credentials получены:', data);
                
                const username = data.turn_username;
                const password = data.turn_password;
                
                const iceServers = {
                    iceServers: [
                        { urls: 'stun:stun.bungaa-server.ru:3478' },
                        { urls: 'turn:turn.bungaa-server.ru:3478?transport=udp',
                            username: username,
                            credential: password },
                        { urls: 'turn:turn.bungaa-server.ru:3478?transport=tcp',
                            username: username,
                            credential: password },
                    ],
                };
                
                iceServersCache = iceServers;
                iceServersCacheExpiresAt = Date.now() + ICE_SERVERS_CACHE_TTL_MS;
                console.log('✓ Конфигурация ICE серверов:', iceServers);
                return iceServers;
            }

            console.warn('❌ Failed to get turn creds, status:', response.status, response.statusText);
            throw new Error(`Failed to get turn credentials: ${response.status}`);
        } catch (error) {
            console.warn('❌ Error getting turn creds:', error.message);
            const iceServers = buildStunOnlyIceServers();
            iceServersCache = iceServers;
            iceServersCacheExpiresAt = Date.now() + ICE_SERVERS_FALLBACK_TTL_MS;
            console.log('📋 Fallback Stun Server:', iceServers);
            return iceServers;
        } finally {
            iceServersFetchPromise = null;
        }
    })();

    return iceServersFetchPromise;
}


// Отправка сигнального сообщения
function sendSignal(targetPeerUuid, data) {
    console.log(`send signal to ${targetPeerUuid}`)
    sendWsMessage({
        type: 'signal',
        target: targetPeerUuid,
        data: data
    });
}

function clearVoiceReconnectTimer(peerUuid) {
    if (voiceReconnectTimers[peerUuid]) {
        clearTimeout(voiceReconnectTimers[peerUuid]);
        delete voiceReconnectTimers[peerUuid];
    }
}

function clearVoiceConnectionTimeout(peerUuid) {
    if (voiceConnectionTimeouts[peerUuid]) {
        clearTimeout(voiceConnectionTimeouts[peerUuid]);
        delete voiceConnectionTimeouts[peerUuid];
    }
}

function cleanupVoicePeerState(peerUuid, pc = null, { clearPending = true } = {}) {
    clearVoiceConnectionTimeout(peerUuid);
    if (pc) {
        if (voicePeerConnections[peerUuid] === pc) {
            delete voicePeerConnections[peerUuid];
        }
    } else {
        delete voicePeerConnections[peerUuid];
    }
    if (clearPending) {
        delete pendingIceCandidates[peerUuid];
    }
}

function closeVoicePeerConnection(peerUuid, options = {}) {
    clearVoiceReconnectTimer(peerUuid);
    clearVoiceConnectionTimeout(peerUuid);

    const pc = voicePeerConnections[peerUuid];
    if (pc) {
        try {
            pc.close();
        } catch (e) {
            // ignore
        }
    }

    cleanupVoicePeerState(peerUuid, pc, options);
    delete voicePcCreating[peerUuid];
}

function closeAllVoicePeerConnections() {
    Object.keys(voiceReconnectTimers).forEach(clearVoiceReconnectTimer);
    Object.keys(voiceConnectionTimeouts).forEach(clearVoiceConnectionTimeout);

    Object.keys(voicePeerConnections).forEach(id => {
        try {
            voicePeerConnections[id].close();
        } catch (e) {
            // ignore
        }
    });

    voicePeerConnections = {};
    voicePcCreating = {};
    pendingIceCandidates = {};
    voiceSignalChains = {};
    voiceReconnectTimers = {};
    voiceConnectionTimeouts = {};
}

function scheduleVoiceReconnect(targetPeerUuid) {
    if (!shouldInitiateWith(targetPeerUuid)) {
        console.log(`⏳ Не инициатор — ждём новый offer от ${targetPeerUuid}`);
        return;
    }
    if (!currentRoom || !connectedPeers[targetPeerUuid]) {
        return;
    }
    if (voiceReconnectTimers[targetPeerUuid]) {
        return;
    }

    console.log(`🔄 Планируем переподключение к ${targetPeerUuid} через ${VOICE_RECONNECT_DELAY_MS}ms`);
    voiceReconnectTimers[targetPeerUuid] = setTimeout(() => {
        delete voiceReconnectTimers[targetPeerUuid];

        if (!currentRoom || !connectedPeers[targetPeerUuid]) {
            return;
        }

        const existing = voicePeerConnections[targetPeerUuid];
        if (existing && (existing.connectionState === 'connected' || existing.connectionState === 'connecting')) {
            return;
        }

        console.log(`🔄 Переподключение к ${targetPeerUuid} (единственный инициатор)...`);
        createVoicePeerConnection(targetPeerUuid, true).catch(err => {
            console.error(`Ошибка переподключения к ${targetPeerUuid}:`, err);
        });
    }, VOICE_RECONNECT_DELAY_MS);
}

async function queueOrAddIceCandidate(peerUuid, candidateInit) {
    const pc = voicePeerConnections[peerUuid];

    if (!pc || !pc.remoteDescription) {
        if (!pendingIceCandidates[peerUuid]) {
            pendingIceCandidates[peerUuid] = [];
        }
        pendingIceCandidates[peerUuid].push(candidateInit);
        console.log(`📥 ICE candidate от ${peerUuid} отложен (очередь: ${pendingIceCandidates[peerUuid].length})`);
        return;
    }

    try {
        await pc.addIceCandidate(new RTCIceCandidate(candidateInit));
    } catch (e) {
        console.warn(`Ошибка добавления ICE candidate: ${e.message}`);
    }
}

async function flushPendingIceCandidates(peerUuid) {
    const pc = voicePeerConnections[peerUuid];
    const pending = pendingIceCandidates[peerUuid];
    if (!pc || !pc.remoteDescription || !pending || pending.length === 0) {
        return;
    }

    delete pendingIceCandidates[peerUuid];
    console.log(`📤 Применяем ${pending.length} отложенных ICE candidates для ${peerUuid}`);

    for (const candidateInit of pending) {
        try {
            await pc.addIceCandidate(new RTCIceCandidate(candidateInit));
        } catch (e) {
            console.warn(`Ошибка добавления отложенного ICE candidate: ${e.message}`);
        }
    }
}

async function handleSignal(data) {
    const senderUuid = data.sender;
    const prev = voiceSignalChains[senderUuid] || Promise.resolve();
    const next = prev.catch(() => {}).then(() => handleSignalLocked(data));
    voiceSignalChains[senderUuid] = next;

    try {
        await next;
    } finally {
        if (voiceSignalChains[senderUuid] === next) {
            delete voiceSignalChains[senderUuid];
        }
    }
}

// Обработка сигнальных сообщений WebRTC (строго по одному на peer)
async function handleSignalLocked(data) {
    const senderUuid = data.sender;
    const message = data.data;
    
    try {
        if (message.type === 'offer') {
            console.log(`Получен offer от ${senderUuid}`);

            // Единственный инициатор — peer с большим UUID
            if (senderUuid <= currentUserUUID) {
                console.warn(`⚠ Игнорируем offer от ${senderUuid}: мы сами должны быть инициатором`);
                return;
            }

            let pc = voicePeerConnections[senderUuid];

            if (pc && pc.connectionState === 'connected' && pc.signalingState === 'stable') {
                console.warn(`⚠ Уже connected со ${senderUuid}, игнорируем дублирующий offer`);
                return;
            }

            if (pc && (pc.connectionState === 'failed' || pc.connectionState === 'closed')) {
                console.log(`🔄 Закрываем старое соединение с ${senderUuid} перед answer`);
                closeVoicePeerConnection(senderUuid);
                pc = null;
            }

            // Новый offer от инициатора (reconnect/timeout) — старый PC с remoteDescription мешает
            if (pc && (pc.remoteDescription || pc.signalingState !== 'stable')) {
                console.log(`🔄 Пересоздаём PC с ${senderUuid} под новый offer (было ${pc.signalingState}/${pc.connectionState})`);
                // Не чистим ICE queue — туда могли попасть кандидаты нового handshake
                closeVoicePeerConnection(senderUuid, { clearPending: false });
                pc = null;
            }

            if (!pc) {
                pc = await createVoicePeerConnection(senderUuid, false);
            } else if (voicePcCreating[senderUuid]) {
                pc = await voicePcCreating[senderUuid];
            }

            clearVoiceReconnectTimer(senderUuid);

            await pc.setRemoteDescription(new RTCSessionDescription(message.sdp));
            await flushPendingIceCandidates(senderUuid);

            const answer = await pc.createAnswer();
            await pc.setLocalDescription(answer);

            sendSignal(senderUuid, { type: 'answer', sdp: pc.localDescription });
            console.log(`Отправлен answer для ${senderUuid}`);

        } else if (message.type === 'answer') {
            console.log(`Получен answer от ${senderUuid}`);

            // Answer ожидаем только если мы инициатор этой пары
            if (!shouldInitiateWith(senderUuid)) {
                console.warn(`⚠ Игнорируем answer от ${senderUuid}: инициатором должны быть они`);
                return;
            }

            let pc = voicePeerConnections[senderUuid];
            if (!pc && voicePcCreating[senderUuid]) {
                pc = await voicePcCreating[senderUuid];
            }

            if (!pc) {
                console.warn(`⚠ Получен answer от ${senderUuid}, но соединения нет`);
                return;
            }

            if (pc.signalingState !== 'have-local-offer') {
                console.warn(`⚠ Неожиданный answer от ${senderUuid} в состоянии ${pc.signalingState}`);
                return;
            }

            await pc.setRemoteDescription(new RTCSessionDescription(message.sdp));
            await flushPendingIceCandidates(senderUuid);

        } else if (message.type === 'candidate') {
            console.log(`Получен ICE candidate от ${senderUuid}`);
            await queueOrAddIceCandidate(senderUuid, message.candidate);
        }
    } catch (err) {
        console.error(`Ошибка обработки сигнала от ${senderUuid}:`, err);
    }
}

function attachVoicePeerHandlers(pc, targetPeerUuid) {
    pc.onicecandidate = (event) => {
        if (event.candidate) {
            if (!filterIceCandidate(event.candidate)) {
                console.log(`🚫 Пропускаем локальный ICE кандидат для ${targetPeerUuid}`);
                return;
            }

            console.log(`🧊 ICE candidate создан для ${targetPeerUuid}:`, event.candidate);
            console.log(`🧊 Тип candidate: ${event.candidate.type}`);
            console.log(`🧊 Protocol: ${event.candidate.protocol}`);
            sendSignal(targetPeerUuid, {
                type: 'candidate',
                candidate: event.candidate
            });
        } else {
            console.log(`✅ ICE gathering завершен для ${targetPeerUuid}`);
        }
    };

    pc.ontrack = async (event) => {
        console.log(`✓ Получен аудиопоток от ${targetPeerUuid}`);
        try {
            const stream = await createVolumeAnalyser(targetPeerUuid, event.streams[0]);
            await createGainNodeForPeer(targetPeerUuid, stream);

            if (!peerAudioElements[targetPeerUuid]) {
                const audio = document.createElement('audio');
                audio.autoplay = false;
                audio.controls = false;
                audio.srcObject = event.streams[0];
                audio.muted = true;
                audio.style.display = 'none';
                document.body.appendChild(audio);
                peerAudioElements[targetPeerUuid] = audio;
            } else {
                peerAudioElements[targetPeerUuid].srcObject = event.streams[0];
            }
        } catch (err) {
            console.error(`Ошибка обработки ontrack для ${targetPeerUuid}:`, err);
        }
    };

    pc.onconnectionstatechange = () => {
        const state = pc.connectionState;
        console.log(`${targetPeerUuid}: состояние соединения - ${state}`);

        if (state === 'connected') {
            clearVoiceConnectionTimeout(targetPeerUuid);
            clearVoiceReconnectTimer(targetPeerUuid);
            return;
        }

        if (state === 'failed') {
            console.error(`❌ Соединение с ${targetPeerUuid} не удалось`);
            cleanupVoicePeerState(targetPeerUuid, pc);
            try {
                pc.close();
            } catch (e) {
                // ignore
            }
            scheduleVoiceReconnect(targetPeerUuid);
            return;
        }

        if (state === 'closed') {
            console.log(`✓ Соединение с ${targetPeerUuid} закрыто`);
            if (voicePeerConnections[targetPeerUuid] === pc) {
                cleanupVoicePeerState(targetPeerUuid, pc);
            }
        }
    };

    clearVoiceConnectionTimeout(targetPeerUuid);
    voiceConnectionTimeouts[targetPeerUuid] = setTimeout(() => {
        const state = pc.connectionState;
        if (state === 'connecting' || state === 'new') {
            console.error(`❌ Таймаут соединения с ${targetPeerUuid} (state: ${state})`);
            cleanupVoicePeerState(targetPeerUuid, pc);
            try {
                pc.close();
            } catch (e) {
                // ignore
            }
            scheduleVoiceReconnect(targetPeerUuid);
        }
    }, VOICE_CONNECTION_TIMEOUT_MS);

    pc.oniceconnectionstatechange = () => {
        console.log(`${targetPeerUuid}: состояние ICE - ${pc.iceConnectionState}`);
    };
}

// Создание RTCPeerConnection (с lock на время getIceServers)
async function createVoicePeerConnection(targetPeerUuid, isInitiator) {
    if (voicePcCreating[targetPeerUuid]) {
        console.log(`⏳ Ожидаем создание PC с ${targetPeerUuid}...`);
        const pc = await voicePcCreating[targetPeerUuid];
        if (isInitiator && pc && !pc.localDescription && pc.signalingState === 'stable') {
            await createOffer(pc, targetPeerUuid);
        }
        return pc;
    }

    const existingPc = voicePeerConnections[targetPeerUuid];
    if (existingPc) {
        const state = existingPc.connectionState;
        if (state === 'connected' || state === 'connecting' || state === 'new') {
            console.log(`⚠ Соединение с ${targetPeerUuid} уже существует (state: ${state})`);
            if (isInitiator && !existingPc.localDescription && existingPc.signalingState === 'stable') {
                await createOffer(existingPc, targetPeerUuid);
            }
            return existingPc;
        }
        console.log(`🔄 Закрываем старое соединение с ${targetPeerUuid} (state: ${state})`);
        closeVoicePeerConnection(targetPeerUuid);
    }

    const createPromise = (async () => {
        console.log(`${isInitiator ? 'Инициируем' : 'Принимаем'} соединение с ${targetPeerUuid}`);

        const newIceServers = await getIceServers(currentUserUUID);

        // Пока ждали TURN, мог появиться PC из другого вызова — перепроверим
        const racedPc = voicePeerConnections[targetPeerUuid];
        if (racedPc && (racedPc.connectionState === 'connected' ||
            racedPc.connectionState === 'connecting' ||
            racedPc.connectionState === 'new')) {
            if (isInitiator && !racedPc.localDescription && racedPc.signalingState === 'stable') {
                await createOffer(racedPc, targetPeerUuid);
            }
            return racedPc;
        }

        const pc = new RTCPeerConnection(newIceServers);
        voicePeerConnections[targetPeerUuid] = pc;
        attachVoicePeerHandlers(pc, targetPeerUuid);

        const streamToSend = processedStream || localStream;
        if (streamToSend) {
            console.log(`📡 Добавляем треки в соединение с ${targetPeerUuid}`);
            streamToSend.getTracks().forEach(track => {
                pc.addTrack(track, streamToSend);
            });
        } else {
            console.warn(`⚠ Нет локального потока для отправки ${targetPeerUuid}`);
        }

        if (isInitiator) {
            await createOffer(pc, targetPeerUuid);
        }

        return pc;
    })();

    voicePcCreating[targetPeerUuid] = createPromise;

    try {
        return await createPromise;
    } finally {
        if (voicePcCreating[targetPeerUuid] === createPromise) {
            delete voicePcCreating[targetPeerUuid];
        }
    }
}

// Создание отдельного соединения для демонстрации экрана
async function createScreenShareConnection(targetPeerUuid) {
    console.log(`Создание соединения для демонстрации экрана с ${targetPeerUuid}`);

    if (screenPeerConnections[targetPeerUuid]) {
        closeScreenPeerConnection(targetPeerUuid);
    }
    
    const newIceServers = await getIceServers(currentUserUUID);
    const pc = new RTCPeerConnection(newIceServers);
    screenPeerConnections[targetPeerUuid] = pc;
    
    // Добавляем все треки экрана (и видео, и аудио), только если они есть
    if (screenStream) {
        screenStream.getTracks().forEach(async track => {
            const sender = pc.addTrack(track, screenStream);
            const transceiver = peerConnection.getTransceivers().find(t => t.sender === sender);

            if (transceiver) {
                const capabilities = RTCRtpSender.getCapabilities(track.kind);
                
                if (capabilities && capabilities.codecs) {
                    let preferredCodecs = [];

                    if (track.kind === 'video') {
                        // Ищем H.264 для видео
                        const h264Codecs = capabilities.codecs.filter(
                            codec => codec.mimeType.toLowerCase() === 'video/h264'
                        );

                        // 2. Сортируем кодеки: High > Main > Baseline
                        preferredCodecs = h264Codecs.sort((a, b) => {
                            const getScore = (fmtp) => {
                                if (!fmtp) return 0;
                                let score = 0;
                                
                                // Оцениваем профиль
                                if (fmtp.includes('profile-level-id=64')) score += 300;      // High Profile
                                else if (fmtp.includes('profile-level-id=4d')) score += 200; // Main Profile
                                else if (fmtp.includes('profile-level-id=42')) score += 100; // Baseline Profile
                                
                                // Предпочитаем packetization-mode=1
                                if (fmtp.includes('packetization-mode=1')) score += 10;
                                
                                return score;
                            };

                            return getScore(b.sdpFmtpLine) - getScore(a.sdpFmtpLine); // По убыванию (лучшие сверху)
                        });
                        
                        // Опционально: можно отсортировать профили H.264 здесь,
                        // чтобы High профиль был первым (см. код ниже в блоке)
                    } else if (track.kind === 'audio') {
                        // Ищем Opus для аудио (лучший выбор по умолчанию)
                        preferredCodecs = capabilities.codecs.filter(
                            codec => codec.mimeType === 'audio/opus'
                        );
                    }

                    // Если нашли нужные кодеки, принудительно задаем их
                    if (preferredCodecs.length > 0) {
                        transceiver.setCodecPreferences(preferredCodecs);
                    }
                }
            }

            // --- НАСТРОЙКА БИТРЕЙТА И МАСШТАБИРОВАНИЯ ---
            const parameters = sender.getParameters();
            if (!parameters.encodings) {
                parameters.encodings = [{}];
            }

            if (track.kind === 'video') {
                // Для видео: 8 Мбит/с и запрет на снижение разрешения
                parameters.encodings[0].maxBitrate = 8000000;
                parameters.encodings[0].scaleResolutionDownBy = 1.0;
            } else if (track.kind === 'audio') {
                // Для аудио: 256 кбит/с (высокое качество для звуков игры)
                parameters.encodings[0].maxBitrate = 256000;
            }

            // Применяем настройки параметров сендера
            await sender.setParameters(parameters);

            console.log(`✓ ${track.kind}-трек экрана добавлен в соединение`);
        });
    } else {
        console.log(`ℹ️ Текущий клиент не отправляет трансляцию, создаем соединение только для получения`);
    }
    
    // Обработка ICE кандидатов
    pc.onicecandidate = (event) => {
        if (event.candidate) {
            // Фильтруем локальные ICE кандидаты
            if (!filterIceCandidate(event.candidate)) {
                console.log(`🚫 Пропускаем локальный ICE кандидат для screen share с ${targetPeerUuid}`);
                return;
            }
            
            sendWsMessage({
                type: 'screen_signal',
                target: targetPeerUuid,
                data: {
                    type: 'candidate',
                    candidate: event.candidate
                }
            });
        }
    };
    
    // Таймаут для screen share соединения
    const screenConnectionTimeout = setTimeout(() => {
        const state = pc.connectionState;
        if (state === 'connecting' || state === 'new') {
            console.error(`❌ Таймаут screen share соединения с ${targetPeerUuid} (state: ${state})`);
            pc.close();
            if (screenPeerConnections[targetPeerUuid] === pc) {
                delete screenPeerConnections[targetPeerUuid];
            }
        }
    }, 30000); // 30 seconds timeout
    
    // Очистка таймаута при изменении состояния
    pc.addEventListener('connectionstatechange', () => {
        const state = pc.connectionState;
        if (state === 'connected' || state === 'failed' || state === 'closed') {
            clearTimeout(screenConnectionTimeout);
        }
    });
    
    // Получение удаленного потока
    pc.ontrack = (event) => {
        console.log(`✓ Получен ${event.track.kind} трек от ${targetPeerUuid}`);
        try {
            const username = connectedPeers[targetPeerUuid];
            
            if (username) {
                // Если это первый трек для этого пира, создаем демонстрацию
                const stream = event.streams[0]
                if (!peerScreenShares[targetPeerUuid]) {
                    addScreenShare(targetPeerUuid, username, stream);
                } else {
                    const videoElement = peerScreenShares[targetPeerUuid].video;
                    if (videoElement.srcObject !== stream) {
                        videoElement.srcObject = stream;
                    }
                }
            }
        } catch (err) {
            console.error(`Ошибка обработки pc.ontrack: ${err.message}. Сообщение: ${event.data}. Stack: ${err.stack}`);
        }
    };
    
    // Создаем предложение
    try {
        const offer = await pc.createOffer({
            offerToReceiveVideo: true,
            offerToReceiveAudio: true
        });
        
        await pc.setLocalDescription(offer);
        
        sendWsMessage({
            type: 'screen_signal',
            target: targetPeerUuid,
            data: {
                type: 'offer',
                sdp: pc.localDescription
            }
        });
        
        console.log(`Отправлен screen offer для ${targetPeerUuid}`);
    } catch (err) {
        console.log(`Ошибка создания screen offer: ${err.message}`);
    }
}


// Создание предложения WebRTC
async function createOffer(pc, targetPeerUuid) {
    try {
        const offer = await pc.createOffer({
            offerToReceiveAudio: true,
            offerToReceiveVideo: false
        });
        
        await pc.setLocalDescription(offer);
        
        sendSignal(targetPeerUuid, {
            type: 'offer',
            sdp: pc.localDescription
        });
        
        console.log(`Отправлен offer для ${targetPeerUuid}`);
    } catch (err) {
        console.log(`Ошибка создания offer для ${targetPeerUuid}: ${err.message}`);
    }
}
