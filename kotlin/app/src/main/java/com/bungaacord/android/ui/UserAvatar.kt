package com.bungaacord.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

val AvatarPlaceholder = Color(0xFF6A5BC7)

@Composable
fun UserAvatar(
    url: String?,
    username: String,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    var showLetter by remember(url) { mutableStateOf(true) }
    val letter = username.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(AvatarPlaceholder),
        contentAlignment = Alignment.Center,
    ) {
        if (showLetter) {
            Text(
                letter,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.42f).sp,
            )
        }
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { showLetter = false },
                onError = { showLetter = true },
            )
        }
    }
}
