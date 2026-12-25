package com.bungaacord.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.HeadsetOff
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Reply
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import coil.compose.AsyncImage
import com.bungaacord.android.data.ChatMessage
import com.bungaacord.android.data.VoiceSettingsStore
import com.bungaacord.android.data.NotificationSettings
import com.bungaacord.android.data.PendingAttachment
import com.bungaacord.android.data.RecentReactionsStore
import com.bungaacord.android.data.RoomMember
import com.bungaacord.android.ui.theme.Accent
import com.bungaacord.android.ui.theme.BgChat
import com.bungaacord.android.ui.theme.BgComposer
import com.bungaacord.android.ui.theme.BgInput
import com.bungaacord.android.ui.theme.BgVoice
import com.bungaacord.android.ui.theme.Border
import com.bungaacord.android.ui.theme.BorderStrong
import com.bungaacord.android.ui.theme.Danger
import com.bungaacord.android.ui.theme.Online
import com.bungaacord.android.ui.theme.TextMuted
import com.bungaacord.android.ui.theme.TextPrimary
import com.bungaacord.android.ui.theme.TextSecondary
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val FallbackEmojis = listOf("👍", "❤️", "😂", "😮", "😢", "🔥", "🎉", "👏", "✅", "👀")

@Composable
private fun UnreadMessagesDivider() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f), color = Accent.copy(alpha = 0.7f))
        Text(
            text = "Непрочитанные сообщения",
            color = Accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        HorizontalDivider(modifier = Modifier.weight(1f), color = Accent.copy(alpha = 0.7f))
    }
}

private fun chatLazyIndexOfMessage(
    messages: List<ChatMessage>,
    unreadAnchorId: Int?,
    messageId: Int,
): Int {
    var index = 0
    for (message in messages) {
        if (message.id != null && message.id == unreadAnchorId) index += 1
        if (message.id == messageId) return index
        index += 1
    }
    return -1
}

private fun chatLazyLastIndex(messages: List<ChatMessage>, unreadAnchorId: Int?): Int {
    if (messages.isEmpty()) return -1
    val divider = if (unreadAnchorId != null && messages.any { it.id == unreadAnchorId }) 1 else 0
    return messages.lastIndex + divider
}

@Composable
fun VoiceBar(state: UiState, viewModel: AppViewModel) {
    val members = voiceMembers(state)
    Column(Modifier.fillMaxWidth().background(BgVoice)) {
        HorizontalDivider(color = Border)
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("Голосовой канал: ${state.currentRoom}", color = TextPrimary, fontWeight = FontWeight.SemiBold)
            Text(
                if (members.isEmpty()) "Подключение..." else "Участники: ${members.size}",
                color = TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                members.forEach { member ->
                    val isSelf = member.userUuid == state.user?.uuid
                    VoiceMemberRow(
                        member = member,
                        avatarUrl = viewModel.avatarUrl(member.userUuid),
                        speaking = member.userUuid in state.speakingUuids,
                        volume = if (isSelf) null else state.peerVolumes[member.userUuid]
                            ?: VoiceSettingsStore.DEFAULT_PEER_VOLUME,
                        onVolumeChange = if (isSelf) {
                            null
                        } else {
                            { volume -> viewModel.savePeerVolume(member.userUuid, volume) }
                        },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                VoiceControlButton(
                    icon = if (state.micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                    contentDescription = "Микрофон",
                    active = state.micMuted,
                    onClick = viewModel::toggleMic,
                )
                VoiceControlButton(
                    icon = if (state.deafened) Icons.Default.HeadsetOff else Icons.Default.Headset,
                    contentDescription = "Звук",
                    active = state.deafened,
                    onClick = viewModel::toggleDeafen,
                )
                VoiceControlButton(
                    icon = Icons.Default.CallEnd,
                    contentDescription = "Выйти",
                    active = true,
                    onClick = viewModel::leaveRoom,
                )
            }
        }
        HorizontalDivider(color = Border)
    }
}

@Composable
private fun VoiceMemberRow(
    member: RoomMember,
    avatarUrl: String,
    speaking: Boolean,
    volume: Int? = null,
    onVolumeChange: ((Int) -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (speaking) Online.copy(alpha = 0.15f) else Color.Transparent)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UserAvatar(
            url = avatarUrl,
            username = member.username,
            size = 28.dp,
            modifier = if (speaking) Modifier.border(2.dp, Online, CircleShape) else Modifier,
        )
        Text(
            member.username,
            color = if (speaking) Online else TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(start = 10.dp)
                .then(if (volume != null) Modifier.widthIn(max = 108.dp) else Modifier.weight(1f)),
        )
        if (volume != null && onVolumeChange != null) {
            Slider(
                value = volume.toFloat(),
                onValueChange = { onVolumeChange(it.roundToInt().coerceIn(0, VoiceSettingsStore.MAX_PEER_VOLUME)) },
                valueRange = 0f..VoiceSettingsStore.MAX_PEER_VOLUME.toFloat(),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Text(
                "$volume%",
                color = TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.width(44.dp),
            )
        }
        if (member.micMuted) {
            Icon(Icons.Default.MicOff, contentDescription = "Микрофон выключен", tint = Danger, modifier = Modifier.size(18.dp))
        }
        if (member.deafened) {
            Icon(
                Icons.Default.HeadsetOff,
                contentDescription = "Звук выключен",
                tint = Danger,
                modifier = Modifier.padding(start = 6.dp).size(18.dp),
            )
        }
    }
}

@Composable
private fun VoiceControlButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (active) Danger.copy(alpha = 0.22f) else BgInput),
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (active) Danger else TextPrimary,
            modifier = Modifier.size(24.dp),
        )
    }
}

private fun voiceMembers(state: UiState): List<RoomMember> {
    val room = state.currentRoom ?: return emptyList()
    val members = state.roomMembers[room].orEmpty()
    val user = state.user ?: return members
    if (members.any { it.userUuid == user.uuid }) return members
    return members + RoomMember(
        username = user.username,
        userUuid = user.uuid,
        micMuted = state.micMuted,
        deafened = state.deafened,
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ChatPane(state: UiState, viewModel: AppViewModel, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    var draft by remember { mutableStateOf("") }
    var actionMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var menuVisible by remember { mutableStateOf(false) }
    var reactionsExpanded by remember { mutableStateOf(false) }
    var previewUrl by remember { mutableStateOf<String?>(null) }
    val messageBounds = remember { mutableStateMapOf<Any, Rect>() }
    var overlayOrigin by remember { mutableStateOf(Offset.Zero) }
    val context = LocalContext.current
    val recentStore = remember { RecentReactionsStore(context) }
    var recentEmojis by remember { mutableStateOf(recentStore.read()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        val pending = uris.map { uri ->
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            PendingAttachment(
                uri = uri.toString(),
                displayName = queryDisplayName(context, uri) ?: "file",
                mimeType = mime,
                kind = if (mime.startsWith("video")) "video" else "image",
            )
        }
        viewModel.addAttachments(pending)
    }

    LaunchedEffect(state.editing?.id) {
        draft = state.editing?.content.orEmpty()
    }
    var didInitialScroll by remember(state.chatOpenEpoch) { mutableStateOf(false) }
    LaunchedEffect(state.chatReady, state.chatOpenEpoch, state.messages.size, state.unreadAnchorId) {
        if (!state.chatReady || state.messages.isEmpty() || didInitialScroll) return@LaunchedEffect
        val lastIndex = chatLazyLastIndex(state.messages, state.unreadAnchorId)
        val anchorId = state.unreadAnchorId
        if (anchorId != null) {
            val index = chatLazyIndexOfMessage(state.messages, state.unreadAnchorId, anchorId)
            if (index >= 0) {
                listState.scrollToItem(index)
                snapshotFlow { listState.layoutInfo.visibleItemsInfo }
                    .first { items -> items.any { it.index == index } }
                val item = listState.layoutInfo.visibleItemsInfo.first { it.index == index }
                val viewport = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
                val targetTop = ((viewport - item.size) / 2).coerceAtLeast(0)
                listState.scroll {
                    scrollBy((item.offset - targetTop).toFloat())
                }
            } else if (lastIndex >= 0) {
                listState.scrollToItem(lastIndex)
            }
        } else if (lastIndex >= 0) {
            listState.scrollToItem(lastIndex)
        }
        didInitialScroll = true
    }
    LaunchedEffect(state.messages.size) {
        if (!didInitialScroll || state.messages.isEmpty()) return@LaunchedEffect
        val lastIndex = chatLazyLastIndex(state.messages, state.unreadAnchorId)
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (lastIndex - lastVisible <= 2) {
            listState.animateScrollToItem(lastIndex)
        }
    }
    LaunchedEffect(listState, state.messages, state.unreadAnchorId, state.chatReady) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                info.key as? Int
            }.maxOrNull()
        }
            .distinctUntilChanged()
            .collect { maxVisibleId ->
                if (state.chatReady && maxVisibleId != null) {
                    viewModel.markVisibleMessagesRead(maxVisibleId)
                }
            }
    }

    fun closeMessageMenu() {
        menuVisible = false
        reactionsExpanded = false
    }

    LaunchedEffect(menuVisible) {
        if (!menuVisible && actionMessage != null) {
            delay(280)
            if (!menuVisible) actionMessage = null
        }
    }

    BackHandler(enabled = menuVisible || actionMessage != null) {
        if (reactionsExpanded) reactionsExpanded = false
        else closeMessageMenu()
    }

    Box(
        modifier
            .fillMaxSize()
            .background(BgChat.copy(alpha = 0.35f))
            .onGloballyPositioned { overlayOrigin = it.positionInWindow() }
    ) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            ) {
                state.messages.forEach { message ->
                    if (message.id != null && message.id == state.unreadAnchorId) {
                        item(key = "unread-divider") {
                            UnreadMessagesDivider()
                        }
                    }
                    item(key = message.id ?: message.hashCode()) {
                        val messageKey = message.id ?: message.hashCode()
                        MessageBubble(
                            message = message,
                            own = message.userUuid == state.user?.uuid,
                            avatarUrl = viewModel.avatarUrl(message.userUuid),
                            mediaUrl = viewModel::mediaUrl,
                            selected = menuVisible && actionMessage?.id != null && actionMessage?.id == message.id,
                            emojiImageUrl = viewModel::emojiImageUrl,
                            onOpenMenu = {
                                actionMessage = message
                                menuVisible = true
                                reactionsExpanded = false
                            },
                            onReply = { viewModel.startReply(message) },
                            onReaction = { emoji ->
                                recentEmojis = recentStore.remember(emoji)
                                viewModel.toggleReaction(message, emoji)
                            },
                            onOpenMedia = { previewUrl = it },
                            modifier = Modifier.onGloballyPositioned { coords ->
                                messageBounds[messageKey] = coords.boundsInWindow()
                            },
                        )
                    }
                }
            }

            Composer(
                draft = draft,
                onDraftChange = { draft = it },
                state = state,
                onAttach = { picker.launch("*/*") },
                onRemoveAttachment = viewModel::removeAttachment,
                onCancelMode = {
                    viewModel.cancelComposerMode()
                    draft = ""
                },
                onSend = {
                    viewModel.sendChat(draft)
                    if (state.editing == null) draft = ""
                },
            )
        }

        actionMessage?.let { message ->
            val messageKey = message.id ?: message.hashCode()
            MessageContextOverlay(
                visible = menuVisible,
                own = message.userUuid == state.user?.uuid,
                bounds = messageBounds[messageKey],
                overlayOrigin = overlayOrigin,
                expanded = reactionsExpanded,
                canManage = message.userUuid == state.user?.uuid || state.user?.isAdmin == true,
                canCopy = message.content.isNotBlank(),
                quickEmojis = (recentEmojis + state.reactionEmojis + FallbackEmojis).distinct().take(7),
                recentEmojis = recentEmojis,
                allEmojis = state.reactionEmojis.ifEmpty { FallbackEmojis },
                keywords = state.reactionKeywords,
                emojiImageUrl = viewModel::emojiImageUrl,
                onDismiss = { closeMessageMenu() },
                onExpand = { reactionsExpanded = true },
                onReply = {
                    viewModel.startReply(message)
                    closeMessageMenu()
                },
                onCopy = {
                    copyText(context, message.content)
                    closeMessageMenu()
                },
                onEdit = {
                    viewModel.startEdit(message)
                    closeMessageMenu()
                },
                onDelete = {
                    viewModel.deleteMessage(message)
                    closeMessageMenu()
                },
                onReact = { emoji ->
                    recentEmojis = recentStore.remember(emoji)
                    viewModel.toggleReaction(message, emoji)
                    closeMessageMenu()
                },
            )
        }
    }

    previewUrl?.let { url ->
        AlertDialog(
            onDismissRequest = { previewUrl = null },
            confirmButton = { TextButton(onClick = { previewUrl = null }) { Text("Закрыть") } },
            text = {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    contentScale = ContentScale.Fit,
                )
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageBubble(
    message: ChatMessage,
    own: Boolean,
    avatarUrl: String,
    mediaUrl: (String) -> String,
    selected: Boolean = false,
    interactive: Boolean = true,
    emojiImageUrl: (String) -> String = { "" },
    onOpenMenu: () -> Unit = {},
    onReply: () -> Unit = {},
    onReaction: (String) -> Unit = {},
    onOpenMedia: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val thresholdPx = with(density) { 72.dp.toPx() }
    val maxSwipePx = with(density) { 108.dp.toPx() }
    var swipeX by remember(message.id) { mutableFloatStateOf(0f) }
    var swipeSettling by remember(message.id) { mutableStateOf(false) }
    var swipedFar by remember(message.id) { mutableStateOf(false) }
    val swipeOffset by animateFloatAsState(
        targetValue = if (swipeSettling) 0f else swipeX,
        animationSpec = if (swipeSettling) tween(180) else snap(),
        label = "swipe-reply",
    )
    val replyProgress = (-swipeOffset / thresholdPx).coerceIn(0f, 1f)

    LaunchedEffect(swipeSettling) {
        if (swipeSettling) {
            delay(180)
            swipeX = 0f
            swipeSettling = false
            swipedFar = false
        }
    }

    Box(modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Icon(
            Icons.Default.Reply,
            contentDescription = null,
            tint = Accent,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 10.dp)
                .size(22.dp)
                .graphicsLayer {
                    alpha = replyProgress
                    val scale = 0.7f + 0.3f * replyProgress
                    scaleX = scale
                    scaleY = scale
                },
        )
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = swipeOffset }
                .then(
                    if (interactive) {
                        Modifier.pointerInput(message.id) {
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    swipeSettling = false
                                    swipedFar = false
                                },
                                onDragCancel = { swipeSettling = true },
                                onDragEnd = {
                                    if (swipeX <= -thresholdPx) onReply()
                                    swipeSettling = true
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    swipeSettling = false
                                    swipeX = (swipeX + dragAmount).coerceIn(-maxSwipePx, 0f)
                                    if (!swipedFar && swipeX <= -thresholdPx) {
                                        swipedFar = true
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                },
                            )
                        }
                    } else {
                        Modifier
                    }
                ),
            horizontalArrangement = if (own) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Bottom,
        ) {
        if (!own) {
            UserAvatar(url = avatarUrl, username = message.username, size = 34.dp)
            Spacer(Modifier.width(8.dp))
        }
        Column(
            Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (own) Accent.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.05f))
                .then(
                    if (selected) Modifier.border(1.dp, Accent.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                    else Modifier
                )
                .then(
                    if (interactive) {
                        Modifier.clickable {
                            if (swipeOffset > -8f) onOpenMenu()
                        }
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Text(message.username, color = if (own) Online else Accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            message.reply?.let { reply ->
                Text(
                    "↪ ${reply.username}: ${reply.content}",
                    color = TextMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (message.content.isNotBlank()) {
                Text(message.content, color = TextPrimary, modifier = Modifier.padding(top = 2.dp))
            }
            message.attachments.forEach { attachment ->
                val url = mediaUrl(attachment.url)
                if (attachment.kind == "image") {
                    AsyncImage(
                        model = url,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .then(if (interactive) Modifier.clickable { onOpenMedia(url) } else Modifier),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text("Видео: $url", color = Accent, modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (message.reactions.isNotEmpty()) {
                FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    message.reactions.forEach { reaction ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(BgInput)
                                .then(if (interactive) Modifier.clickable { onReaction(reaction.emoji) } else Modifier)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            EmojiGlyph(
                                emoji = reaction.emoji,
                                imageUrl = emojiImageUrl(reaction.emoji),
                                size = 16.dp,
                                fontSize = 14.sp,
                            )
                            Text("${reaction.count}", color = TextPrimary, fontSize = 13.sp)
                        }
                    }
                }
            }
            val formattedTime = formatChatDateTime(message.datetime)
            if (formattedTime.isNotBlank()) {
                Text(
                    if (message.edited) "(изменено) $formattedTime" else formattedTime,
                    color = TextMuted,
                    fontSize = 10.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                )
            }
        }
        if (own) {
            Spacer(Modifier.width(8.dp))
            UserAvatar(url = avatarUrl, username = message.username, size = 34.dp)
        }
        }
    }
}

private val ChatDateFormatter = DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale("ru", "RU"))

private fun formatChatDateTime(raw: String): String {
    if (raw.isBlank()) return ""
    val parsed = runCatching { OffsetDateTime.parse(raw) }.getOrNull()
        ?: runCatching { Instant.parse(raw).atOffset(ZoneOffset.UTC) }.getOrNull()
        ?: return raw
    return parsed.atZoneSameInstant(ZoneId.systemDefault()).format(ChatDateFormatter)
}

private fun messagePreview(message: ChatMessage): String {
    val text = message.content.replace(Regex("\\s+"), " ").trim()
    if (text.isNotBlank()) {
        return if (text.length > 80) text.take(80) + "…" else text
    }
    return if (message.attachments.isNotEmpty()) "сообщение с вложением" else "сообщение"
}

@Composable
private fun Composer(
    draft: String,
    onDraftChange: (String) -> Unit,
    state: UiState,
    onAttach: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onCancelMode: () -> Unit,
    onSend: () -> Unit,
) {
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(
        Modifier
            .fillMaxWidth()
            .background(BgComposer)
            .then(if (imeVisible) Modifier else Modifier.navigationBarsPadding())
            .padding(10.dp)
    ) {
        val modeMessage = state.editing ?: state.replyTo
        if (modeMessage != null) {
            val editing = state.editing != null
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Accent.copy(alpha = 0.18f))
                    .border(1.dp, Accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(34.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Accent),
                )
                Column(Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) {
                    Text(
                        if (editing) "Редактирование сообщения" else "Ответ: ${modeMessage.username}",
                        color = Accent,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        messagePreview(modeMessage),
                        color = TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onCancelMode) {
                    Icon(Icons.Default.Close, contentDescription = "Отмена", tint = TextMuted)
                }
            }
        }
        if (state.pendingAttachments.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.pendingAttachments.forEach { attachment ->
                    Text(
                        attachment.displayName,
                        color = TextPrimary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(BgInput)
                            .clickable { onRemoveAttachment(attachment.uri) }
                            .padding(8.dp),
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onAttach, enabled = state.editing == null) {
                Icon(Icons.Default.AttachFile, contentDescription = "Файл", tint = TextMuted)
            }
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("Введите сообщение...") },
                maxLines = 4,
            )
            IconButton(onClick = onSend, enabled = !state.sending) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить", tint = Accent)
            }
        }
    }
}

@Composable
private fun MessageContextOverlay(
    visible: Boolean,
    own: Boolean,
    bounds: Rect?,
    overlayOrigin: Offset,
    expanded: Boolean,
    canManage: Boolean,
    canCopy: Boolean,
    quickEmojis: List<String>,
    recentEmojis: List<String>,
    allEmojis: List<String>,
    keywords: Map<String, String>,
    emojiImageUrl: (String) -> String,
    onDismiss: () -> Unit,
    onExpand: () -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onReact: (String) -> Unit,
) {
    val density = LocalDensity.current
    var stackSize by remember { mutableStateOf(IntSize.Zero) }
    var pickerSize by remember { mutableStateOf(IntSize.Zero) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()
        val gap = with(density) { 8.dp.toPx() }
        val pad = with(density) { 10.dp.toPx() }
        val local = bounds?.let {
            Rect(
                left = it.left - overlayOrigin.x,
                top = it.top - overlayOrigin.y,
                right = it.right - overlayOrigin.x,
                bottom = it.bottom - overlayOrigin.y,
            )
        }

        val stackReady = bounds != null && stackSize.width > 0 && stackSize.height > 0
        val appear = remember { Animatable(0f) }
        LaunchedEffect(visible, stackReady) {
            if (visible && stackReady) {
                appear.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
            } else if (!visible) {
                appear.animateTo(0f, tween(240, easing = FastOutSlowInEasing))
            }
        }
        val appearValue = appear.value

        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = appearValue }
                .clickable(
                    enabled = visible && appearValue > 0.2f,
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onDismiss,
                )
        )

        val stackW = if (stackSize.width > 0) stackSize.width.toFloat() else with(density) { 196.dp.toPx() }
        val stackH = if (stackSize.height > 0) stackSize.height.toFloat() else with(density) { 188.dp.toPx() }
        val stackX = menuAnchorX(own, local, stackW, maxW, pad)
        val stackAnchor = menuAnchorY(local, stackH, maxH, gap, pad)
        val stackY = stackAnchor.y
        val pickerW = if (pickerSize.width > 0) pickerSize.width.toFloat() else with(density) { 306.dp.toPx() }
        val pickerH = if (pickerSize.height > 0) pickerSize.height.toFloat() else with(density) { 324.dp.toPx() }
        val pickerX = menuAnchorX(own, local, pickerW, maxW, pad)
        val pickerY = pickerAnchorY(stackAnchor, stackH, pickerH, maxH, pad)

        val stackAlpha by animateFloatAsState(
            targetValue = if (expanded) 0f else 1f,
            animationSpec = tween(240),
            label = "stack-alpha",
        )
        val pickerAlpha by animateFloatAsState(
            targetValue = if (expanded) 1f else 0f,
            animationSpec = tween(300),
            label = "picker-alpha",
        )

        if (stackAlpha > 0.01f || !expanded) {
            Column(
                Modifier
                    .offset { IntOffset(stackX.toInt(), stackY.toInt()) }
                    .graphicsLayer {
                        val shown = stackAlpha * appearValue
                        alpha = shown
                        val scale = 0.88f + 0.12f * shown
                        scaleX = scale
                        scaleY = scale
                    }
                    .onSizeChanged { stackSize = it }
                    .clickable(
                        enabled = !expanded,
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {},
                    ),
                horizontalAlignment = if (own) Alignment.End else Alignment.Start,
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(BgVoice)
                        .border(1.dp, BorderStrong, RoundedCornerShape(22.dp))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    quickEmojis.forEach { emoji ->
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .clickable { onReact(emoji) }
                                .padding(4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            EmojiGlyph(
                                emoji = emoji,
                                imageUrl = emojiImageUrl(emoji),
                                size = 20.dp,
                                fontSize = 20.sp,
                            )
                        }
                    }
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(BgInput)
                            .clickable(onClick = onExpand),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.ExpandMore,
                            contentDescription = "Ещё реакции",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Column(
                    Modifier
                        .widthIn(min = 176.dp, max = 220.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(BgVoice)
                        .border(1.dp, BorderStrong, RoundedCornerShape(12.dp))
                        .padding(vertical = 4.dp),
                ) {
                    OverlayAction("Ответить", Icons.Default.Reply, onReply)
                    if (canCopy) {
                        OverlayAction("Копировать", Icons.Default.ContentCopy, onCopy)
                    }
                    if (canManage) {
                        OverlayAction("Изменить", Icons.Default.Edit, onEdit)
                        OverlayAction("Удалить", Icons.Default.Delete, onDelete, danger = true)
                    }
                }
            }
        }

        if (expanded || pickerAlpha > 0.01f) {
            EmojiPickerPopup(
                recentEmojis = recentEmojis,
                allEmojis = allEmojis,
                keywords = keywords,
                emojiImageUrl = emojiImageUrl,
                onPick = onReact,
                interactive = expanded,
                modifier = Modifier
                    .offset { IntOffset(pickerX.toInt(), pickerY.toInt()) }
                    .graphicsLayer {
                        val shown = pickerAlpha * appearValue
                        alpha = shown
                        val scale = 0.88f + 0.12f * shown
                        scaleX = scale
                        scaleY = scale
                    }
                    .onSizeChanged { pickerSize = it },
            )
        }
    }
}

private data class MenuAnchor(
    val y: Float,
    val below: Boolean,
)

private fun menuAnchorY(
    bounds: Rect?,
    menuHeight: Float,
    maxHeight: Float,
    gap: Float,
    pad: Float,
): MenuAnchor {
    val maxY = (maxHeight - menuHeight - pad).coerceAtLeast(pad)
    val below = (bounds?.bottom ?: (maxHeight * 0.42f)) + gap
    if (below + menuHeight <= maxHeight - pad) {
        return MenuAnchor(below.coerceAtMost(maxY), below = true)
    }
    val above = (bounds?.top ?: (maxHeight * 0.28f)) - menuHeight - gap
    if (above >= pad) {
        return MenuAnchor(above.coerceAtMost(maxY), below = false)
    }
    return MenuAnchor(maxY, below = true)
}

private fun pickerAnchorY(
    stack: MenuAnchor,
    stackHeight: Float,
    pickerHeight: Float,
    maxHeight: Float,
    pad: Float,
): Float {
    val maxY = (maxHeight - pickerHeight - pad).coerceAtLeast(pad)
    val preferred = if (stack.below) stack.y else stack.y + stackHeight - pickerHeight
    return preferred.coerceIn(pad, maxY)
}

private fun menuAnchorX(
    own: Boolean,
    bounds: Rect?,
    menuWidth: Float,
    maxWidth: Float,
    pad: Float,
): Float {
    if (menuWidth <= 0f) return pad
    val raw = when {
        bounds == null -> pad
        own -> bounds.right - menuWidth
        else -> bounds.left
    }
    return raw.coerceIn(pad, (maxWidth - menuWidth - pad).coerceAtLeast(pad))
}

@Composable
private fun EmojiPickerPopup(
    recentEmojis: List<String>,
    allEmojis: List<String>,
    keywords: Map<String, String>,
    emojiImageUrl: (String) -> String,
    onPick: (String) -> Unit,
    interactive: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    val tokens = remember(query) {
        query.trim().lowercase().replace('ё', 'е').split(Regex("\\s+")).filter { it.isNotBlank() }
    }
    val searching = tokens.isNotEmpty()
    val searchIndex = remember(allEmojis, keywords) {
        allEmojis.distinct().map { emoji -> emoji to keywords[emoji].orEmpty().lowercase() }
    }
    val filtered = remember(tokens, searchIndex) {
        if (tokens.isEmpty()) searchIndex.map { it.first }
        else searchIndex.mapNotNull { (emoji, haystack) ->
            if (emojiMatches(emoji, tokens, haystack)) emoji else null
        }
    }
    val allowed = remember(allEmojis) { allEmojis.toHashSet() }
    val recent = remember(recentEmojis, allowed) {
        recentEmojis.filter { allowed.isEmpty() || it in allowed }.take(RecentReactionsStore.LIMIT)
    }
    val gridState = rememberLazyGridState()

    Column(
        modifier
            .width(306.dp)
            .height(324.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(BgVoice)
            .border(1.dp, BorderStrong, RoundedCornerShape(12.dp))
            .then(
                if (interactive) {
                    Modifier.clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {},
                    )
                } else {
                    Modifier
                }
            )
            .padding(8.dp)
    ) {
        EmojiSearchField(query = query, onQueryChange = { query = it }, enabled = interactive)
        Spacer(Modifier.height(8.dp))
        if (filtered.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Ничего не найдено", color = TextMuted)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(8),
                state = gridState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                userScrollEnabled = interactive,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (!searching && recent.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "recent-label") {
                        Text(
                            "Последние использованные",
                            color = TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    itemsIndexed(recent, key = { index, emoji -> "recent-$index-$emoji" }) { _, emoji ->
                        EmojiCell(emoji = emoji, imageUrl = emojiImageUrl(emoji), enabled = interactive, onPick = onPick)
                    }
                    item(span = { GridItemSpan(maxLineSpan) }, key = "all-label") {
                        Text(
                            "Эмодзи",
                            color = TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                        )
                    }
                } else if (!searching) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "all-label-only") {
                        Text(
                            "Эмодзи",
                            color = TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
                itemsIndexed(filtered, key = { index, emoji -> "all-$index-$emoji" }) { _, emoji ->
                    EmojiCell(emoji = emoji, imageUrl = emojiImageUrl(emoji), enabled = interactive, onPick = onPick)
                }
            }
        }
    }
}

@Composable
private fun EmojiSearchField(query: String, onQueryChange: (String) -> Unit, enabled: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(BgChat)
            .border(1.dp, BorderStrong, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.Search,
            contentDescription = null,
            tint = TextMuted,
            modifier = Modifier.size(16.dp),
        )
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = TextStyle(color = TextPrimary, fontSize = 13.sp),
            cursorBrush = SolidColor(Accent),
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text("Поиск по словам", color = TextMuted, fontSize = 13.sp)
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
private fun EmojiCell(
    emoji: String,
    imageUrl: String,
    enabled: Boolean = true,
    onPick: (String) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .clipToBounds()
            .graphicsLayer { clip = true }
            .clickable(enabled = enabled) { onPick(emoji) },
        contentAlignment = Alignment.Center,
    ) {
        EmojiGlyph(
            emoji = emoji,
            imageUrl = imageUrl,
            size = 22.dp,
            fontSize = 20.sp,
        )
    }
}

@Composable
private fun OverlayAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (danger) Danger else TextMuted, modifier = Modifier.size(18.dp))
        Text(
            label,
            color = if (danger) Danger else TextPrimary,
            modifier = Modifier.padding(start = 10.dp),
            fontSize = 14.sp,
        )
    }
}

private fun emojiMatches(emoji: String, tokens: List<String>, haystack: String): Boolean {
    if (tokens.any { emoji.contains(it) }) return true
    val normalizedHaystack = haystack.replace('ё', 'е')
    return tokens.all { token -> normalizedHaystack.contains(token) }
}

@Composable
fun SettingsDialog(
    state: UiState,
    onDismiss: () -> Unit,
    onSave: (String, Boolean) -> Unit,
    onNotificationSettings: (NotificationSettings) -> Unit,
    onMicVolume: (Int) -> Unit,
    onLogout: () -> Unit,
) {
    var url by remember { mutableStateOf(state.backendUrl) }
    var trust by remember { mutableStateOf(state.trustSelfSigned) }
    val notifications = state.notificationSettings
    fun persistServerSettings() {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isNotEmpty() && (trimmed != state.backendUrl || trust != state.trustSelfSigned)) {
            onSave(trimmed, trust)
        }
    }
    LaunchedEffect(url, trust) {
        delay(500)
        persistServerSettings()
    }
    AlertDialog(
        onDismissRequest = {
            persistServerSettings()
            onDismiss()
        },
        title = { Text("Настройки") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    modifier = Modifier
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Адрес сервера") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = trust, onCheckedChange = { trust = it })
                        Text("Самоподписанный HTTPS")
                    }
                    HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 4.dp))
                    Text("Микрофон", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Громкость микрофона: ${state.micVolume}%",
                        color = TextMuted,
                        fontSize = 13.sp,
                    )
                    Slider(
                        value = state.micVolume.toFloat(),
                        onValueChange = { onMicVolume(it.roundToInt().coerceIn(0, 100)) },
                        valueRange = 0f..100f,
                    )
                    HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 4.dp))
                    Text("Уведомления", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Сообщения приходят сразу. Когда приложение закрыто, уведомления приходят через Google.",
                        color = TextMuted,
                        fontSize = 13.sp,
                    )
                    SettingsSwitch(
                        title = "Уведомления о сообщениях",
                        checked = notifications.enabled,
                        onCheckedChange = { onNotificationSettings(notifications.copy(enabled = it)) },
                    )
                    SettingsSwitch(
                        title = "Звук уведомления",
                        checked = notifications.sound,
                        enabled = notifications.enabled,
                        onCheckedChange = { onNotificationSettings(notifications.copy(sound = it)) },
                    )
                    SettingsSwitch(
                        title = "Вибрация",
                        checked = notifications.vibrate,
                        enabled = notifications.enabled,
                        onCheckedChange = { onNotificationSettings(notifications.copy(vibrate = it)) },
                    )
                    SettingsSwitch(
                        title = "Показывать текст сообщения",
                        checked = notifications.preview,
                        enabled = notifications.enabled,
                        onCheckedChange = { onNotificationSettings(notifications.copy(preview = it)) },
                    )
                    SettingsSwitch(
                        title = "Звук в открытом приложении",
                        checked = notifications.inAppSound,
                        onCheckedChange = { onNotificationSettings(notifications.copy(inAppSound = it)) },
                    )
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onLogout,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Danger,
                        contentColor = TextPrimary,
                    ),
                ) {
                    Text("Выйти из аккаунта")
                }
                TextButton(
                    onClick = {
                        persistServerSettings()
                        onDismiss()
                    }
                ) { Text("Закрыть") }
            }
        }
    )
}

@Composable
private fun SettingsSwitch(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            title,
            color = if (enabled) TextPrimary else TextMuted,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("message", text))
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            return cursor.getString(0)
        }
    }
    return uri.lastPathSegment
}
