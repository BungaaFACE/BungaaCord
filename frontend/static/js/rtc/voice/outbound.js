let localStream = null;
let processedStream = null;
let noiseSuppressionNode = null;
let audioSourceNode = null;
let wasMicMuted = false;
let isMicMuted = false;
let isNoiseSuppressionLoaded = false;
let enableRNNoise = false;
let RNNoiseIntensity = 1.0;
let micVolumePercent = 100;
let micGainNode = null;

function setMicVolume(percent) {
    const parsed = Number(percent);
    micVolumePercent = Number.isFinite(parsed) ? Math.max(0, Math.min(100, Math.round(parsed))) : 100;
    if (micGainNode && window.audioCtx) {
        micGainNode.gain.setTargetAtTime(micVolumePercent / 100, window.audioCtx.currentTime, 0.015);
    }
}

async function applyOutboundProcessing(stream) {
    try {
        await getAudioContext();
        if (audioSourceNode) audioSourceNode.disconnect();
        if (noiseSuppressionNode) noiseSuppressionNode.disconnect();
        if (micGainNode) micGainNode.disconnect();

        audioSourceNode = window.audioCtx.createMediaStreamSource(stream);
        let node = audioSourceNode;
        if (enableRNNoise) {
            const loaded = await loadNoiseSuppressionWorklet();
            if (loaded) {
                noiseSuppressionNode = new AudioWorkletNode(window.audioCtx, 'NoiseSuppressorWorklet');
                noiseSuppressionNode.port.postMessage({
                    type: 'setIntensity',
                    value: RNNoiseIntensity
                });
                node.connect(noiseSuppressionNode);
                node = noiseSuppressionNode;
            }
        }

        micGainNode = window.audioCtx.createGain();
        micGainNode.gain.value = micVolumePercent / 100;
        node.connect(micGainNode);
        const destination = window.audioCtx.createMediaStreamDestination();
        micGainNode.connect(destination);
        processedStream = destination.stream;
        return processedStream;
    } catch (err) {
        console.warn('⚠ Failed to apply outbound processing:', err.message);
        processedStream = null;
        return stream;
    }
}

async function toggleRNNoise() {
    enableRNNoise = !enableRNNoise;
    await updateMicrophoneStream();
    console.log('🔄 RNNoise переключен:', enableRNNoise ? 'ВКЛ' : 'ВЫКЛ');
}

function setNoiseSuppressionIntensity(value) {
    RNNoiseIntensity = Math.max(0, Math.min(1, value));
    if (noiseSuppressionNode && noiseSuppressionNode.port) {
        noiseSuppressionNode.port.postMessage({
            type: 'setIntensity',
            value: RNNoiseIntensity
        });
    }
    console.log(`🎚️ Интенсивность шумоподавления: ${RNNoiseIntensity.toFixed(1)}`);
}

async function loadNoiseSuppressionWorklet() {
    if (isNoiseSuppressionLoaded) return true;
    try {
        await getAudioContext()

        await window.audioCtx.audioWorklet.addModule('../static/js/rtc/voice/rnnoise-worklet.js');
        isNoiseSuppressionLoaded = true;
        console.log('✓ Noise suppression worklet loaded');
        return true;
    } catch (err) {
        console.warn('⚠ Failed to load noise suppression worklet:', err.message);
        return false;
    }
}

async function getLocalStreamWithSelectedMicrophone() {
    try {
        console.log('🔊 Запрос доступа к микрофону...');
        
        const audioConstraints = {
            echoCancellation: true,
            noiseSuppression: false,
            autoGainControl: false
        };
        
        if (selectedMicrophoneId) {
            audioConstraints.deviceId = { exact: selectedMicrophoneId };
            console.log(`🎤 Используется выбранный микрофон: ${selectedMicrophoneId}`);
        }
        
        localStream = await navigator.mediaDevices.getUserMedia({
            audio: audioConstraints,
            video: false
        });

        streamForAnalyzer = await applyOutboundProcessing(localStream);

        await createVolumeAnalyser(currentUserUUID, streamForAnalyzer);
        console.log('✓ Микрофон доступен');
        return true;

    } catch (err) {
        if (err.name === 'NotAllowedError') {
            console.log('❌ Доступ к микрофону запрещен. Разрешите доступ в настройках браузера.');
        } else if (err.name === 'NotFoundError') {
            console.log('❌ Микрофон не найден');
        } else if (err.name === 'OverconstrainedError') {
            console.log('❌ Выбранный микрофон недоступен или не поддерживает требуемые функции');
            selectedMicrophoneId = '';
            saveSettings();
            microphoneSelect.value = '';
            console.log('🔄 Очистка выбора микрофона и повторная попытка...');
            return getLocalStreamWithSelectedMicrophone();
        } else {
            console.log(`❌ Ошибка доступа к микрофону: ${err.message}`);
        }
        console.error('Microphone access error:', err);
        return false;
    }
}

        
// Обновление аудиопотока при смене микрофона
async function updateMicrophoneStream() {
    try {
        console.log('🔄 Обновление аудиопотока при смене микрофона...');
        
        if (localStream) {
            localStream.getTracks().forEach(track => {
                track.stop();
            });
            console.log('✓ Текущий аудиопоток остановлен');
        }
        
        if (audioSourceNode) {
            audioSourceNode.disconnect();
            audioSourceNode = null;
        }
        if (noiseSuppressionNode) {
            noiseSuppressionNode.disconnect();
            noiseSuppressionNode = null;
        }
        if (micGainNode) {
            micGainNode.disconnect();
            micGainNode = null;
        }
        processedStream = null;
        
        delete volumeAnalyzers[currentUserUUID]
        
        const success = await getLocalStreamWithSelectedMicrophone();
        
        if (success) {
            console.log('✓ Новый аудиопоток успешно создан');
            
            if (currentRoom && Object.keys(voicePeerConnections).length > 0) {
                console.log('🔄 Обновление peer соединений с новым аудиопотоком...');
                
                Object.entries(voicePeerConnections).forEach(([peerUuid, pc]) => {
                    const senders = pc.getSenders();
                    senders.forEach(sender => {
                        if (sender.track && sender.track.kind === 'audio') {
                            const trackToUse = processedStream ? processedStream.getAudioTracks()[0] : localStream.getAudioTracks()[0];
                            sender.replaceTrack(trackToUse);
                            console.log(`✓ Аудио трек обновлен для ${peerUuid}`);
                        }
                    });
                });
                
                console.log('✓ Все peer соединения обновлены');
            }            
            return true;
        } else {
            console.log('❌ Не удалось создать новый аудиопоток');
            return false;
        }
    } catch (err) {
        console.error('❌ Ошибка обновления аудиопотока:', err);
        return false;
    }
}

// Управление микрофоном
function switchMute() {
    if (!localStream) return;
    
    isMicMuted = !isMicMuted;
    
    const streams = [localStream];
    if (processedStream) streams.push(processedStream);
    streams.forEach(stream => {
        stream.getAudioTracks().forEach(track => {
            track.enabled = !isMicMuted;
        });
    });
    
    if (isMicMuted) {
        console.log('🔇 Микрофон выключен');
    } else {
        console.log('🎤 Микрофон включен');
    }
    sendStatusUpdate();
};


// Обработка нового участника
async function handlePeerJoined(data) {
    console.log(`➤ ${data.username} присоединился к комнате`);
    
    // Сохраняем информацию об участнике
    connectedPeers[data.user_uuid] = data.username;
    
    if (data.user_uuid !== currentUserUUID) {
        const existingPc = voicePeerConnections[data.user_uuid];
        const alive = existingPc &&
            (existingPc.connectionState === 'connected' ||
             existingPc.connectionState === 'connecting' ||
             existingPc.connectionState === 'new');

        if (!alive) {
            if (shouldInitiateWith(data.user_uuid)) {
                console.log(`➕ Инициируем соединение с ${data.username} (наш UUID больше)`);
                await createVoicePeerConnection(data.user_uuid, true);
            } else {
                // Answerer: PC создастся при offer; ранние ICE candidates буферизуются
                console.log(`⏳ Ждем offer от ${data.username} (их UUID больше)`);
            }
        }
    }
    
    const audio = new Audio('../static/sound/join-fx.mp3');
    audio.play();
    
    updateParticipantsList();
}


// Обработка выхода участника
function handlePeerLeft(data) {
    console.log(`➤ ${data.username} покинул комнату`);
    
    closeVoicePeerConnection(data.peer_uuid);
    delete connectedPeers[data.peer_uuid];
    console.log(`Соединение с ${data.username} закрыто`);
    
    // Очищаем GainNode
    if (peerGainNodes[data.peer_uuid]) {
        const gainData = peerGainNodes[data.peer_uuid];
        if (gainData.source) gainData.source.disconnect();
        delete peerGainNodes[data.peer_uuid];
    }

    // Удаляем volume anaylzer
    delete volumeAnalyzers[data.peer_uuid]
    
    // Удаляем аудио элемент
    if (peerAudioElements[data.peer_uuid]) {
        peerAudioElements[data.peer_uuid].remove();
        delete peerAudioElements[data.peer_uuid];
    }

    // Удаляем шаринг экрана пользователя, если он был включен
    if (peerScreenShares[data.peer_uuid]) {
        removeScreenShare(data.peer_uuid);
    }

    closeScreenPeerConnection(data.peer_uuid);
    
    const audio = new Audio('../static/sound/disconnect-fx.mp3');
    audio.play();
    
    updateParticipantsList();
}
