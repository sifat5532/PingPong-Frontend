package com.sifat.pingpong.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sifat.pingpong.data.image.AvatarKind
import com.sifat.pingpong.data.image.AvatarLoader
import com.sifat.pingpong.ui.theme.OnlineGreen

private val gradients = listOf(
    Color(0xFF2563EB) to Color(0xFF38BDF8),
    Color(0xFF7C3AED) to Color(0xFF60A5FA),
    Color(0xFF0EA5E9) to Color(0xFF22D3EE),
    Color(0xFF4F46E5) to Color(0xFF818CF8),
    Color(0xFF0284C7) to Color(0xFF34D399),
)

/**
 * [imageFile] = the dp file name the server sends (profile_pic_url). It is loaded from
 * API_BASE_URL/dps/<file name>. While it is null/blank, still loading, or not found, the
 * text avatar (initials on a gradient) is shown.
 */
@Composable
fun Avatar(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    isOnline: Boolean = false,
    imageFile: String? = null,
    kind: AvatarKind = AvatarKind.PROFILE,
) {
    val initials = name.split(" ")
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.first().uppercase() }
    val (start, end) = gradients[Math.floorMod(name.hashCode(), gradients.size)]

    // starts with the cached picture (no flicker in lists), otherwise downloads it
    val photo: Bitmap? by produceState<Bitmap?>(
        initialValue = AvatarLoader.cached(imageFile, kind),
        key1 = imageFile,
        key2 = kind
    ) {
        value = if (imageFile.isNullOrBlank()) null else AvatarLoader.load(imageFile, kind)
    }

    Box(modifier.size(size)) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(start, end))),
            contentAlignment = Alignment.Center
        ) {
            val loaded = photo
            if (loaded != null) {
                Image(
                    bitmap = loaded.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = initials,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = (size.value * 0.36f).sp
                )
            }
        }
        if (isOnline) {
            Box(
                Modifier
                    .size(size * 0.28f)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(OnlineGreen)
            )
        }
    }
}
