package com.bungaacord.android.ui

import android.graphics.Paint
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

fun canRenderEmoji(emoji: String): Boolean {
    if (emoji.isBlank()) return false
    val paint = Paint().apply { textSize = 64f }
    if (!paint.hasGlyph(emoji)) return false
    return paint.measureText(emoji) >= paint.textSize * 0.45f
}

@Composable
fun EmojiGlyph(
    emoji: String,
    imageUrl: String?,
    size: Dp,
    fontSize: TextUnit = 20.sp,
    modifier: Modifier = Modifier,
) {
    val supported = remember(emoji) { canRenderEmoji(emoji) }
    if (supported || imageUrl.isNullOrBlank()) {
        Text(
            text = emoji,
            fontSize = fontSize,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center,
            style = TextStyle(
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            modifier = modifier,
        )
    } else {
        AsyncImage(
            model = imageUrl,
            contentDescription = emoji,
            modifier = modifier.size(size),
            contentScale = ContentScale.Fit,
        )
    }
}
