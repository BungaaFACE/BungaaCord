let peerGainNodes = {};
let peerVolumes = {};

function convertVolumeToGainNode(volume) {
    if (volume === 0) return 0;
    if (volume === 100) return 1;
    const db = (volume - 100) * 0.12;
    return Math.pow(10, db / 20);
}

async function createGainNodeForPeer(peerUuid, stream) {
    try {
        await getAudioContext();

        if (!peerGainNodes[peerUuid]) {
            const gainNode = window.audioCtx.createGain();
            stream.connect(gainNode);
            gainNode.connect(window.audioCtx.destination);
            peerGainNodes[peerUuid] = gainNode;
        }

        let targetVolume = 1;
        if (peerVolumes[peerUuid] !== undefined && peerVolumes[peerUuid] !== 100) {
            targetVolume = convertVolumeToGainNode(peerVolumes[peerUuid]);
        }
        peerGainNodes[peerUuid].gain.setTargetAtTime(
            targetVolume,
            window.audioCtx.currentTime,
            0.01
        );
    } catch (err) {
        console.error('Error creating GainNode:', err);
    }
}

function setPeerVolume(peerUuid, volume) {
    const peerGainNode = peerGainNodes[peerUuid];
    if (!peerGainNode) return;

    if (!isDeafened) {
        peerGainNode.gain.setTargetAtTime(
            convertVolumeToGainNode(volume),
            window.audioCtx.currentTime,
            0.01
        );
    }

    const volumeValueElement = document.querySelector(`.volume-value[data-peer-uuid="${peerUuid}"]`);
    if (volumeValueElement) {
        volumeValueElement.textContent = `${volume}%`;
    }

    peerVolumes[peerUuid] = volume;
    saveSettings();
}
