package com.bungaacord.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.bungaacord.android.data.ApiClient

class BungaaCordApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                VOICE_CHANNEL_ID,
                "Голосовой канал",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val connectionChannel = NotificationChannel(
                CONNECTION_CHANNEL_ID,
                "Подключение к чату",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(connectionChannel)
        }
        MessageNotifier.ensureChannel(this)
        FcmSupport.initialize(this)
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient(ApiClient.buildClient(trustSelfSigned = true))
            .crossfade(true)
            .build()
    }

    companion object {
        const val VOICE_CHANNEL_ID = "voice_channel"
        const val CONNECTION_CHANNEL_ID = "chat_connection"
    }
}
