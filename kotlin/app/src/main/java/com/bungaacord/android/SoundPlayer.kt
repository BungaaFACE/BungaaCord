package com.bungaacord.android

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool

class SoundPlayer(context: Context) {
    private val lock = Any()
    private val media = PoolState(buildPool(AudioAttributes.USAGE_MEDIA))
    private val voice = PoolState(buildPool(AudioAttributes.USAGE_VOICE_COMMUNICATION))

    private val joinId: Int
    private val disconnectId: Int
    private val muteId: Int
    private val unmuteId: Int
    private val deafenId: Int
    private val undeafenId: Int
    private val messageId: Int

    init {
        media.pool.setOnLoadCompleteListener { _, sampleId, status ->
            onLoaded(media, sampleId, status)
        }
        voice.pool.setOnLoadCompleteListener { _, sampleId, status ->
            onLoaded(voice, sampleId, status)
        }
        joinId = voice.pool.load(context, R.raw.join_fx, 1)
        disconnectId = voice.pool.load(context, R.raw.disconnect_fx, 1)
        muteId = voice.pool.load(context, R.raw.mute_fx, 1)
        unmuteId = voice.pool.load(context, R.raw.unmute_fx, 1)
        deafenId = voice.pool.load(context, R.raw.deafen_fx, 1)
        undeafenId = voice.pool.load(context, R.raw.undeafen_fx, 1)
        messageId = media.pool.load(context, R.raw.message_fx, 1)
    }

    fun playJoin() = play(voice, joinId)
    fun playDisconnect() = play(voice, disconnectId)
    fun playMute() = play(voice, muteId)
    fun playUnmute() = play(voice, unmuteId)
    fun playDeafen() = play(voice, deafenId)
    fun playUndeafen() = play(voice, undeafenId)
    fun playMessage() = play(media, messageId, 0.37f)

    fun release() {
        synchronized(lock) {
            media.clear()
            voice.clear()
        }
        media.pool.release()
        voice.pool.release()
    }

    private fun onLoaded(state: PoolState, sampleId: Int, status: Int) {
        if (status != 0) return
        val queued: List<Pair<Int, Float>>
        synchronized(lock) {
            state.loaded.add(sampleId)
            queued = state.pending.filter { it.first == sampleId }
            state.pending.removeAll { it.first == sampleId }
        }
        queued.forEach { playNow(state, it.first, it.second) }
    }

    private fun play(state: PoolState, soundId: Int, volume: Float = 1f) {
        val ready = synchronized(lock) {
            if (soundId in state.loaded) {
                true
            } else {
                state.pending.add(soundId to volume)
                false
            }
        }
        if (ready) playNow(state, soundId, volume)
    }

    private fun playNow(state: PoolState, soundId: Int, volume: Float) {
        state.pool.play(soundId, volume, volume, 1, 0, 1f)
    }

    private class PoolState(val pool: SoundPool) {
        val loaded = mutableSetOf<Int>()
        val pending = mutableListOf<Pair<Int, Float>>()

        fun clear() {
            pending.clear()
            loaded.clear()
        }
    }

    companion object {
        private fun buildPool(usage: Int): SoundPool {
            return SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
        }
    }
}
