package com.sifat.pingpong.ui.conversation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.sifat.pingpong.data.chat.Attachment
import com.sifat.pingpong.data.media.MediaBitmapCache
import com.sifat.pingpong.data.media.MediaRepository
import java.io.File

/** The photos / files inside a message bubble. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AttachmentsContent(
    conversationId: Int,
    attachments: List<Attachment>,
    textColor: Color,
    onLongClick: () -> Unit,
    onTapOverride: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        attachments.forEach { a ->
            val path = a.localPath
            val busy = a.state == "downloading" || a.state == "uploading"

            // photos download by themselves, other files when tapped
            LaunchedEffect(a.id, a.state, path) {
                if (a.mediaType == "image" && path == null && a.state == "pending") {
                    MediaRepository.download(context, conversationId, a)
                }
            }
            val initialBitmap = remember(path) {
                if (a.mediaType == "image") MediaBitmapCache.cached(path) else null
            }
            var loadFailed by remember(path) { mutableStateOf(false) }
            val bitmap by produceState<ImageBitmap?>(initialBitmap, path) {
                if (a.mediaType == "image" && path != null) {
                    val loaded = MediaBitmapCache.loadThumbnail(context, path)
                    loadFailed = loaded == null
                    value = loaded
                } else {
                    loadFailed = false
                    value = null
                }
            }
            val click = Modifier.combinedClickable(
                onLongClick = onLongClick,
                onClick = {
                    if (onTapOverride != null) onTapOverride()
                    else if (path != null) open(context, a, path)
                    else if (!busy) MediaRepository.download(context, conversationId, a)
                }
            )

            val image = bitmap
            if (image != null) {
                Image(
                    image,
                    contentDescription = a.fileName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(240.dp).clip(RoundedCornerShape(12.dp)).then(click)
                )
            } else if (a.mediaType == "image" && a.state != "failed" && !loadFailed) {
                Box(
                    modifier = Modifier
                        .size(240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(textColor.copy(alpha = 0.08f))
                        .then(click),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = textColor, strokeWidth = 2.dp)
                }
            } else {
                Row(click.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = textColor, strokeWidth = 2.dp)
                    } else {
                        Icon(
                            if (path == null) Icons.Default.Download else Icons.Default.InsertDriveFile,
                            contentDescription = null,
                            tint = textColor
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            a.fileName,
                            color = textColor,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis
                        )
                        Text(
                            if (a.state == "failed" && path == null) "Download failed. Tap to retry"
                            else Formatter.formatShortFileSize(context, a.sizeBytes),
                            color = textColor.copy(alpha = 0.72f),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
    }
}

private fun open(context: Context, a: Attachment, path: String) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(path))
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, a.mimeType)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No app can open this file", Toast.LENGTH_SHORT).show()
    } catch (_: IllegalArgumentException) {
        Toast.makeText(context, "Couldn't open the file", Toast.LENGTH_SHORT).show()
    }
}
