package com.bungaacord.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.bungaacord.android.ui.AppViewModel
import com.bungaacord.android.ui.BungaaCordRoot
import com.bungaacord.android.ui.theme.BungaaCordTheme
import com.bungaacord.android.voice.VoiceForegroundService

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermission()
        setContent {
            BungaaCordTheme {
                BungaaCordRoot(viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppVisibility.visible = true
        viewModel.onChatVisible()
        ChatConnectionService.start(this)
        ChatConnectionService.setUiVisible(this, true)
    }

    override fun onStop() {
        AppVisibility.visible = false
        viewModel.onChatHidden()
        if (FcmSupport.available && !VoiceForegroundService.active) {
            ChatConnectionService.stop(this)
        } else {
            ChatConnectionService.setUiVisible(this, false)
        }
        super.onStop()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
