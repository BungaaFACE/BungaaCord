package com.bungaacord.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bungaacord.android.data.AdminUser
import com.bungaacord.android.ui.theme.Accent
import com.bungaacord.android.ui.theme.BgDark
import com.bungaacord.android.ui.theme.BgInput
import com.bungaacord.android.ui.theme.Danger
import com.bungaacord.android.ui.theme.TextMuted
import com.bungaacord.android.ui.theme.TextPrimary
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminScreen(
    state: UiState,
    viewModel: AppViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var username by remember { mutableStateOf("") }
    var uuid by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var isAdmin by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AdminUser?>(null) }

    LaunchedEffect(Unit) {
        viewModel.loadAdminUsers()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = BgDark,
        topBar = {
            TopAppBar(
                title = { Text("Панель администратора") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::loadAdminUsers) {
                        Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BgDark,
                    titleContentColor = TextPrimary,
                    navigationIconContentColor = TextPrimary,
                    actionIconContentColor = TextPrimary,
                ),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(16.dp)
        ) {
            Text("Новый пользователь", color = TextPrimary, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("Имя") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = uuid,
                    onValueChange = { uuid = it },
                    label = { Text("UUID") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                IconButton(onClick = { uuid = UUID.randomUUID().toString() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Новый UUID", tint = Accent)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = isAdmin, onCheckedChange = { isAdmin = it })
                Text("Администратор", color = TextMuted)
            }
            Button(
                onClick = {
                    viewModel.createAdminUser(username.trim(), uuid.trim(), isAdmin)
                    username = ""
                    uuid = UUID.randomUUID().toString()
                    isAdmin = false
                },
                enabled = username.isNotBlank() && uuid.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Создать")
            }

            Spacer(Modifier.height(20.dp))
            Text("Пользователи", color = TextPrimary, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))

            if (state.adminLoading && state.adminUsers.isEmpty()) {
                CircularProgressIndicator(color = Accent, modifier = Modifier.padding(top = 24.dp))
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.adminUsers, key = { it.uuid }) { user ->
                        AdminUserCard(
                            user = user,
                            canDelete = user.uuid != state.user?.uuid,
                            onCopy = { copyText(context, user.uuid) },
                            onDelete = { pendingDelete = user },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { user ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Удалить пользователя?") },
            text = { Text("${user.username} будет удалён.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteAdminUser(user.uuid)
                    pendingDelete = null
                }) { Text("Удалить", color = Danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Отмена") }
            },
        )
    }
}

@Composable
private fun AdminUserCard(
    user: AdminUser,
    canDelete: Boolean,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(BgInput)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(user.username, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                Text(
                    if (user.isAdmin) "Администратор" else "Пользователь",
                    color = if (user.isAdmin) Accent else TextMuted,
                    fontSize = 12.sp,
                )
            }
            IconButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Скопировать UUID", tint = TextMuted)
            }
            if (canDelete) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = Danger)
                }
            } else {
                Spacer(Modifier.width(48.dp))
            }
        }
        Text(user.uuid, color = TextMuted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
    }
}

private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("uuid", text))
}
