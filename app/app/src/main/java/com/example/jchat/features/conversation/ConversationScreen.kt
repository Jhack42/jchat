package com.example.jchat.features.conversation

import android.graphics.BitmapFactory
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.LocalMessage
import com.example.jchat.data.local.MessageEncryptionMode
import com.example.jchat.data.local.ChatMessagePayload
import com.example.jchat.data.media.ImageAttachmentProcessor
import com.example.jchat.data.media.ImageAttachmentProcessingException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun ConversationScreen(
    id: String,
    viewModel: AppViewModel,
    serverOrigin: String,
    onBack: () -> Unit,
    onOpenInfo: () -> Unit
) {
    val context = LocalContext.current
    val messages by viewModel.messages.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    val messageSendError by viewModel.messageSendError.collectAsState()
    val title = conversations.firstOrNull { it.id == id }?.title ?: "Conversación"
    var draft by remember(id) { mutableStateOf("") }
    var imagePreparationError by remember(id) { mutableStateOf<String?>(null) }
    var imagePreparationDiagnostic by remember(id) { mutableStateOf<String?>(null) }
    var diagnosticCopied by remember(id) { mutableStateOf(false) }
    var preparingImage by remember(id) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    LaunchedEffect(diagnosticCopied) {
        if (diagnosticCopied) {
            delay(1_500)
            diagnosticCopied = false
        }
    }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                preparingImage = true
                imagePreparationError = null
                imagePreparationDiagnostic = null
                diagnosticCopied = false
                try {
                    val jpeg = withContext(Dispatchers.IO) {
                        ImageAttachmentProcessor.compressJpeg(context.contentResolver, uri)
                    }
                    viewModel.sendImage(id, jpeg)
                } catch (exception: Exception) {
                    imagePreparationError = "No se pudo preparar la imagen."
                    imagePreparationDiagnostic = buildImageAttachmentDiagnostic(
                        context,
                        uri,
                        exception
                    )
                } finally {
                    preparingImage = false
                }
            }
        }
    }
    LaunchedEffect(id) { viewModel.loadMessages(id) }
    LaunchedEffect(messages.size, id) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
        viewModel.markVisibleMessagesRead(context, serverOrigin, id)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MaterialSymbol(
                "arrow_back",
                Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp),
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                title,
                Modifier.clickable(onClick = onOpenInfo).padding(vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 14.dp,
                vertical = 12.dp
            )
        ) {
            items(messages, key = { it.id }) { message -> MessageRow(message, viewModel) }
        }
        imagePreparationError?.let { error ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    error,
                    Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(
                    onClick = {
                        imagePreparationDiagnostic?.let {
                            clipboardManager.setText(AnnotatedString(it))
                            diagnosticCopied = true
                        }
                    },
                    enabled = imagePreparationDiagnostic != null
                ) {
                    MaterialSymbol(
                        if (diagnosticCopied) "check" else "content_copy",
                        size = 18.sp
                    )
                    Text(
                        if (diagnosticCopied) "Copiado" else "Copiar diagnóstico",
                        Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
        if (imagePreparationError == null) {
            messageSendError?.let { error ->
                Text(
                    error,
                    Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { imagePicker.launch("image/*") },
                enabled = !preparingImage
            ) {
                if (preparingImage) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    MaterialSymbol("image")
                }
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Escribe un mensaje…") },
                shape = RoundedCornerShape(24.dp),
                maxLines = 5
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = {
                    viewModel.sendMessage(id, draft)
                    draft = ""
                },
                enabled = draft.isNotBlank()
            ) {
                MaterialSymbol("send")
            }
        }
    }
}

private fun buildImageAttachmentDiagnostic(
    context: Context,
    uri: Uri,
    exception: Exception
): String {
    val processingException = exception as? ImageAttachmentProcessingException
    var rootCause: Throwable = exception
    while (rootCause.cause != null && rootCause.cause !== rootCause) {
        rootCause = requireNotNull(rootCause.cause)
    }
    val mimeType = try {
        context.contentResolver.getType(uri) ?: "unknown"
    } catch (metadataException: Exception) {
        "unavailable:${metadataException.javaClass.simpleName}"
    }
    val safeMessage = (rootCause.message ?: "(sin mensaje)")
        .replace(uri.toString(), "<uri>")
        .replace(Regex("""(?:content|file)://[^\s]+"""), "<uri>")
        .replace(Regex("""(?i)\b[A-Z]:\\[^\s]+"""), "<path>")
        .replace(Regex("""(?<![\w])/(?:[^\s]+)"""), "<path>")
        .replace('\n', ' ')
        .replace('\r', ' ')

    return listOf(
        "JChat diagnóstico de adjunto de imagen",
        "stage=${processingException?.stage ?: "APP_FLOW"}",
        "uri_scheme=${uri.scheme ?: "unknown"}",
        "mime_type=$mimeType",
        "exception_type=${rootCause.javaClass.name}",
        "exception_message=$safeMessage"
    ).joinToString("\n")
}

@Composable
private fun MessageRow(message: LocalMessage, viewModel: AppViewModel) {
    val clipboardManager = LocalClipboardManager.current
    val imageBitmap by produceState<ImageBitmap?>(null, message.id, message.plaintext) {
        if (message.plaintext == ChatMessagePayload.IMAGE_PLACEHOLDER) {
            val bytes = viewModel.loadImageAttachment(message.id)
            value = withContext(Dispatchers.IO) {
                bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
            }
        }
    }
    var diagnosticCopied by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(diagnosticCopied) {
        if (diagnosticCopied) {
            delay(1_500)
            diagnosticCopied = false
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        horizontalArrangement = if (message.isMine) Arrangement.End else Arrangement.Start
    ) {
        Column(
            Modifier.background(
                if (message.isMine) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
                RoundedCornerShape(16.dp)
            ).padding(horizontal = 13.dp, vertical = 9.dp)
        ) {
            if (message.plaintext == ChatMessagePayload.IMAGE_PLACEHOLDER) {
                if (imageBitmap == null) {
                    Text("No se pudo cargar la imagen", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Image(
                        bitmap = imageBitmap!!,
                        contentDescription = "Imagen adjunta",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .width(240.dp)
                            .heightIn(max = 300.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
            } else {
                Text(message.plaintext, style = MaterialTheme.typography.bodyLarge)
            }
            Text(
                when (message.encryptionMode) {
                    MessageEncryptionMode.E2EE -> "Cifrado de extremo a extremo"
                    MessageEncryptionMode.PLAINTEXT -> "Sin cifrado E2EE"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.align(Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                IconButton(
                    onClick = {
                        clipboardManager.setText(
                            AnnotatedString(
                                message.deliveryDiagnostic
                                    ?: "message_id=${message.id}\nstate=${message.deliveryState}\n" +
                                    "detail=No hay diagnóstico de entrega disponible."
                            )
                        )
                        diagnosticCopied = true
                    },
                    modifier = Modifier.semantics {
                        contentDescription = if (diagnosticCopied) {
                            "Detalles del mensaje copiados"
                        } else {
                            "Copiar detalles internos del mensaje"
                        }
                    }
                ) {
                    MaterialSymbol(
                        if (diagnosticCopied) "check" else "content_copy",
                        size = 18.sp
                    )
                }
            }
            if (message.isMine) {
                Text(
                    when (message.deliveryState) {
                        "PENDING", "SENDING", "QUEUED" -> "◷"
                        "SENT" -> "✓"
                        "DELIVERED" -> "✓✓"
                        else -> "!"
                    },
                    Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = when (message.deliveryState) {
                        "DELIVERED" -> if (message.readAt != null)
                            MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}
