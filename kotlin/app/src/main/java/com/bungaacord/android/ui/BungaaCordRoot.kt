package com.bungaacord.android.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.bungaacord.android.ui.theme.Accent
import com.bungaacord.android.ui.theme.AppBackgroundBrush
import com.bungaacord.android.ui.theme.BgDark
import com.bungaacord.android.ui.theme.BgHover
import com.bungaacord.android.ui.theme.BgInput
import com.bungaacord.android.ui.theme.BgSidebar
import com.bungaacord.android.ui.theme.BgVoice
import com.bungaacord.android.ui.theme.Border
import com.bungaacord.android.ui.theme.BorderStrong
import com.bungaacord.android.ui.theme.Danger
import com.bungaacord.android.ui.theme.Online
import com.bungaacord.android.ui.theme.TextMuted
import com.bungaacord.android.ui.theme.TextPrimary
import kotlinx.coroutines.launch

@Composable
fun BungaaCordRoot(viewModel: AppViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(state.error) {
        val error = state.error ?: return@LaunchedEffect
        snackbar.showSnackbar(error)
        viewModel.consumeError()
    }

    Box(Modifier.fillMaxSize().background(AppBackgroundBrush).imePadding()) {
        when {
            state.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Accent)
            !state.loggedIn -> LoginScreen(
                initialUrl = state.backendUrl,
                initialUuid = state.userUuid,
                initialTrust = state.trustSelfSigned,
                onLogin = { url, uuid, trust -> viewModel.login(url, uuid, trust) },
            )
            else -> MainScreen(state, viewModel)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(12.dp))
        UpdateDialog(state, viewModel)
    }
}

@Composable
private fun UpdateDialog(state: UiState, viewModel: AppViewModel) {
    val version = state.availableUpdate ?: return
    AlertDialog(
        onDismissRequest = { if (!state.updateDownloading) viewModel.dismissUpdate() },
        title = { Text("Доступно обновление") },
        text = {
            Text(
                if (state.updateDownloading) {
                    "Скачивание ${state.updateProgress}%"
                } else {
                    "Версия $version доступна для установки."
                }
            )
        },
        confirmButton = {
            TextButton(
                onClick = viewModel::installUpdate,
                enabled = !state.updateDownloading,
            ) {
                Text(if (state.updateDownloading) "Скачивание" else "Обновить")
            }
        },
        dismissButton = {
            if (!state.updateDownloading) {
                TextButton(onClick = viewModel::dismissUpdate) { Text("Позже") }
            }
        },
    )
}

@Composable
private fun LoginScreen(
    initialUrl: String,
    initialUuid: String,
    initialTrust: Boolean,
    onLogin: (String, String, Boolean) -> Unit,
) {
    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    var uuid by remember(initialUuid) { mutableStateOf(initialUuid) }
    var trust by remember(initialTrust) { mutableStateOf(initialTrust) }

    Column(
        modifier = Modifier.fillMaxSize().background(AppBackgroundBrush).systemBarsPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("BungaaCord", color = Accent, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text("Голос и чат", color = TextMuted, modifier = Modifier.padding(top = 4.dp, bottom = 24.dp))
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Адрес сервера") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = uuid,
            onValueChange = { uuid = it },
            label = { Text("UUID пользователя") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Checkbox(checked = trust, onCheckedChange = { trust = it })
            Text("Доверять самоподписанному HTTPS", color = TextMuted)
        }
        Button(
            onClick = { onLogin(url, uuid, trust) },
            enabled = url.isNotBlank() && uuid.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        ) {
            Text("Войти")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(state: UiState, viewModel: AppViewModel) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showSettings by remember { mutableStateOf(false) }
    var showAdmin by remember { mutableStateOf(false) }
    var pendingJoinRoom by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val room = pendingJoinRoom
        pendingJoinRoom = null
        if (micGranted && room != null) {
            viewModel.joinRoom(room)
        }
    }

    fun requestJoin(room: String) {
        pendingJoinRoom = room
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) {
            permissions += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= 33) {
            permissions += Manifest.permission.POST_NOTIFICATIONS
        }
        permissionLauncher.launch(permissions.toTypedArray())
        scope.launch { drawerState.close() }
    }

    val drawerVisible = drawerState.isOpen ||
        drawerState.targetValue == DrawerValue.Open ||
        drawerState.isAnimationRunning && drawerState.targetValue == DrawerValue.Open

    Box(Modifier.fillMaxSize()) {
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        scrimColor = Color.Black.copy(alpha = 0.55f),
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.width(312.dp),
                drawerContainerColor = BgSidebar,
            ) {
                ChannelsDrawer(
                    state = state,
                    avatarUrl = state.user?.uuid?.let(viewModel::avatarUrl),
                    memberAvatarUrl = viewModel::avatarUrl,
                    onJoin = ::requestJoin,
                    onAvatarPicked = viewModel::uploadAvatar,
                    onSettings = {
                        showSettings = true
                        scope.launch { drawerState.close() }
                    },
                    onAdmin = {
                        showAdmin = true
                        scope.launch { drawerState.close() }
                    },
                )
            }
        }
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.navigationBars),
            topBar = {
                Column {
                    TopAppBar(
                        title = {
                            Column {
                                Text(
                                    if (state.currentRoom != null) "Голосовой канал" else "Текстовый чат",
                                    fontSize = 12.sp,
                                    color = TextMuted,
                                )
                                Text(state.currentRoom ?: "BungaaCord", fontWeight = FontWeight.SemiBold)
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "Каналы")
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = BgDark,
                            titleContentColor = TextPrimary,
                        ),
                    )
                    HorizontalDivider(color = Border)
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (state.currentRoom != null) {
                    VoiceBar(state, viewModel)
                }
                ChatPane(state, viewModel, Modifier.weight(1f))
            }
        }
    }

    if (showAdmin && state.user?.isAdmin == true) {
        AdminScreen(
            state = state,
            viewModel = viewModel,
            onBack = { showAdmin = false },
        )
    }
    }

    BackHandler(enabled = showAdmin || drawerVisible) {
        when {
            showAdmin -> showAdmin = false
            drawerVisible -> scope.launch { drawerState.close() }
        }
    }

    if (showSettings) {
        SettingsDialog(
            state = state,
            onDismiss = { showSettings = false },
            onSave = { url, trust ->
                viewModel.saveServerSettings(url, trust)
            },
            onNotificationSettings = viewModel::saveNotificationSettings,
            onMicVolume = viewModel::saveMicVolume,
            onLogout = {
                showSettings = false
                showAdmin = false
                viewModel.logout()
            },
        )
    }
}

@Composable
private fun ChannelsDrawer(
    state: UiState,
    avatarUrl: String?,
    memberAvatarUrl: (String) -> String,
    onJoin: (String) -> Unit,
    onAvatarPicked: (Uri, String, String) -> Unit,
    onSettings: () -> Unit,
    onAdmin: () -> Unit,
) {
    val context = LocalContext.current
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
            onAvatarPicked(uri, "avatar.jpg", mime)
        }
    }

    Column(Modifier.fillMaxSize().background(BgSidebar).statusBarsPadding().padding(top = 16.dp)) {
        Text(
            "ГОЛОСОВЫЕ КАНАЛЫ",
            color = TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            items(state.rooms, key = { it.id }) { room ->
                val selected = state.currentRoom == room.name
                val members = state.roomMembers[room.name].orEmpty()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) BgHover else Color.Transparent)
                        .clickable { onJoin(room.name) }
                        .padding(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("🔊  ${room.name}", color = TextPrimary, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        if (members.isNotEmpty()) {
                            Text("${members.size}", color = TextMuted, fontSize = 12.sp)
                        }
                    }
                    members.forEach { member ->
                        val speaking = member.userUuid in state.speakingUuids
                        Row(
                            Modifier
                                .padding(start = 8.dp, top = 6.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (speaking) Online.copy(alpha = 0.15f) else Color.Transparent)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            UserAvatar(
                                url = memberAvatarUrl(member.userUuid),
                                username = member.username,
                                size = 22.dp,
                                modifier = if (speaking) Modifier.border(2.dp, Online, CircleShape) else Modifier,
                            )
                            Text(
                                member.username,
                                color = if (speaking) Online else TextMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(start = 8.dp).weight(1f),
                            )
                            if (member.micMuted) {
                                Icon(Icons.Default.MicOff, contentDescription = null, tint = Danger, modifier = Modifier.size(16.dp))
                            }
                            if (member.deafened) {
                                Icon(Icons.Default.HeadsetOff, contentDescription = null, tint = Danger, modifier = Modifier.padding(start = 4.dp).size(16.dp))
                            }
                        }
                    }
                }
            }
        }
        if (state.user?.isAdmin == true) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Accent.copy(alpha = 0.18f))
                    .border(1.dp, Accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .clickable(onClick = onAdmin)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = Accent)
                Text("Панель администратора", color = TextPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp))
            }
        }
        val user = state.user
        if (user != null) {
            HorizontalDivider(color = BorderStrong)
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(BgVoice)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                UserAvatar(
                    url = avatarUrl,
                    username = user.username,
                    size = 42.dp,
                    modifier = Modifier
                        .border(2.dp, Online, CircleShape)
                        .clickable { avatarPicker.launch("image/*") },
                )
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(user.username, color = Online, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        if (state.connected) "В сети" else "Нет связи",
                        color = if (state.connected) Online else TextMuted,
                        fontSize = 12.sp,
                    )
                }
                IconButton(
                    onClick = onSettings,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(BgInput),
                ) {
                    Icon(Icons.Default.Settings, contentDescription = "Настройки", tint = TextPrimary)
                }
            }
        }
    }
}
