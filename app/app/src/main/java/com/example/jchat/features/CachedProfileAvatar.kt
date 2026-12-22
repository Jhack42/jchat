package com.example.jchat.features

import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.data.media.LocalProfilePhotoStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CachedProfileAvatar(
    serverOrigin: String,
    remoteUserId: String?,
    displayName: String,
    photoStore: LocalProfilePhotoStore?,
    refreshKey: Int,
    size: Int
) {
    val avatar = produceState<ImageBitmap?>(
        initialValue = null,
        serverOrigin,
        remoteUserId,
        photoStore,
        refreshKey
    ) {
        if (remoteUserId.isNullOrBlank() || photoStore == null) {
            value = null
            return@produceState
        }
        try {
            value = withContext(Dispatchers.IO) {
                photoStore.loadThumbnail(serverOrigin, remoteUserId)?.asImageBitmap()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            Log.w(TAG, "No se pudo cargar la copia local del avatar.", exception)
            value = null
        }
    }.value

    if (avatar == null) {
        ContactAvatar(
            displayName.take(2).uppercase().ifBlank { "J" },
            0xFFD1F2E8,
            size = size
        )
    } else {
        Image(
            bitmap = avatar,
            contentDescription = "Foto de perfil",
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size.dp).clip(CircleShape)
        )
    }
}

private const val TAG = "CachedProfileAvatar"
