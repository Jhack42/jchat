package com.example.jchat.features.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.navigation.AppViewModel
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.core.ui.EmptyState
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.local.StoredImageAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import java.util.Locale

@Composable
fun ConversationStorageScreen(
    id: String,
    viewModel: AppViewModel,
    onBack: () -> Unit
) {
    val conversations by viewModel.conversations.collectAsState()
    val title = conversations.firstOrNull { it.id == id }?.title ?: "Conversación"
    var files by remember(id) { mutableStateOf<List<StoredImageAttachment>>(emptyList()) }
    var selectedIds by remember(id) { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember(id) { mutableStateOf(true) }
    var deleting by remember { mutableStateOf(false) }
    var loadError by remember(id) { mutableStateOf<String?>(null) }
    var deleteError by remember(id) { mutableStateOf<String?>(null) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var sortBySize by remember(id) { mutableStateOf(true) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var refreshKey by remember(id) { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(id, refreshKey) {
        loading = true
        loadError = null
        try {
            files = viewModel.loadImageStorageItems(id)
            selectedIds = selectedIds.intersect(files.map { it.message.id }.toSet())
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            loadError = exception.message ?: "No se pudo leer el almacenamiento del chat."
        } finally {
            loading = false
        }
    }

    val sortedFiles = remember(files, sortBySize) {
        if (sortBySize) files.sortedByDescending { it.sizeBytes }
        else files.sortedByDescending { it.message.createdAt }
    }
    val allSelected = files.isNotEmpty() &&
        selectedIds.containsAll(files.map { it.message.id })
    val selectedFiles = files.filter { it.message.id in selectedIds }
    val totalBytes = files.sumOf { it.sizeBytes }
    val selectedBytes = selectedFiles.sumOf { it.sizeBytes }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                MaterialSymbol("arrow_back", color = MaterialTheme.colorScheme.primary)
            }
            ContactAvatar(title.take(2).uppercase(), 0xFFD1F2E8, size = 44)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    formatStorageSize(totalBytes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                IconButton(
                    onClick = { sortMenuExpanded = true },
                    modifier = Modifier.semantics {
                        contentDescription = "Ordenar archivos"
                    }
                ) {
                    MaterialSymbol("filter_list", color = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(
                    expanded = sortMenuExpanded,
                    onDismissRequest = { sortMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Mayor tamaño") },
                        onClick = {
                            sortBySize = true
                            sortMenuExpanded = false
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Más recientes") },
                        onClick = {
                            sortBySize = false
                            sortMenuExpanded = false
                        }
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(start = 20.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (sortBySize) "TAMAÑO" else "FECHA",
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Seleccionar todos",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Checkbox(
                checked = allSelected,
                onCheckedChange = { checked ->
                    selectedIds = if (checked) files.map { it.message.id }.toSet()
                    else emptySet()
                },
                enabled = files.isNotEmpty() && !loading && !deleting
            )
        }

        if (loading) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (loadError != null) {
            EmptyState("No se pudo cargar", loadError.orEmpty())
        } else if (sortedFiles.isEmpty()) {
            EmptyState(
                "No hay imágenes para administrar",
                "Las imágenes compartidas en este chat aparecerán aquí."
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(sortedFiles, key = { it.message.id }) { file ->
                    val selected = file.message.id in selectedIds
                    Box(
                        Modifier.fillMaxWidth()
                            .aspectRatio(1f)
                            .clickable(enabled = !deleting) {
                                selectedIds = if (selected) {
                                    selectedIds - file.message.id
                                } else {
                                    selectedIds + file.message.id
                                }
                            }
                    ) {
                        ConversationMediaThumbnail(
                            message = file.message,
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxSize()
                        )
                        Text(
                            formatStorageSize(file.sizeBytes),
                            Modifier.align(Alignment.TopEnd)
                                .padding(5.dp)
                                .background(Color.Black.copy(alpha = 0.62f), CircleShape)
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                        if (selectedIds.isNotEmpty()) {
                            Box(
                                Modifier.align(Alignment.TopStart)
                                    .padding(6.dp)
                                    .size(24.dp)
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary
                                        else Color.Black.copy(alpha = 0.55f),
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    MaterialSymbol("check", size = 16.sp, color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (deleteError != null && !loading) {
            Text(
                deleteError.orEmpty(),
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (selectedFiles.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("${selectedFiles.size} seleccionados")
                    Text(
                        formatStorageSize(selectedBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = { showDeleteConfirmation = true },
                    enabled = !deleting
                ) {
                    if (deleting) {
                        CircularProgressIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        MaterialSymbol("delete", size = 18.sp)
                    }
                    Text("Eliminar", Modifier.padding(start = 8.dp))
                }
            }
        }
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = {
                if (!deleting) showDeleteConfirmation = false
            },
            title = { Text("Eliminar imágenes seleccionadas") },
            text = {
                Text(
                    "Se eliminarán ${selectedFiles.size} mensajes con imágenes de este dispositivo " +
                        "(${formatStorageSize(selectedBytes)}). Las copias que ya tengan otros " +
                        "participantes no se eliminarán."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        scope.launch {
                            deleting = true
                            deleteError = null
                            try {
                                viewModel.deleteImageMessages(
                                    id,
                                    selectedFiles.map { it.message.id }
                                )
                                selectedIds = emptySet()
                                showDeleteConfirmation = false
                                refreshKey += 1
                            } catch (exception: CancellationException) {
                                throw exception
                            } catch (exception: Exception) {
                                deleteError =
                                    exception.message ?: "No se pudieron eliminar las imágenes."
                            } finally {
                                deleting = false
                            }
                        }
                    }
                ) {
                    Text("Eliminar")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = { showDeleteConfirmation = false }
                ) {
                    Text("Cancelar")
                }
            }
        )
    }
}

@Composable
fun ConversationStorageAction(
    id: String,
    messageIds: List<String>,
    viewModel: AppViewModel,
    onClick: () -> Unit
) {
    var totalBytes by remember(id) { mutableStateOf<Long?>(null) }
    var loadError by remember(id) { mutableStateOf<String?>(null) }

    LaunchedEffect(id, messageIds) {
        totalBytes = null
        loadError = null
        try {
            totalBytes = viewModel.loadImageStorageItems(id).sumOf { it.sizeBytes }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            loadError = exception.message ?: "No se pudo calcular el tamaño."
        }
    }

    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MaterialSymbol(
            "perm_media",
            Modifier.padding(end = 20.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(Modifier.weight(1f)) {
            Text("Administrar almacenamiento", style = MaterialTheme.typography.titleMedium)
            Text(
                loadError ?: totalBytes?.let(::formatStorageSize) ?: "Calculando…",
                style = MaterialTheme.typography.bodyMedium,
                color = if (loadError == null) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error
            )
        }
        MaterialSymbol("chevron_right", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun formatStorageSize(sizeBytes: Long): String = when {
    sizeBytes < 1024 -> "$sizeBytes B"
    sizeBytes < 1024 * 1024 -> "${(sizeBytes / 1024.0).roundToInt()} kB"
    else -> String.format(Locale.getDefault(), "%.1f MB", sizeBytes / (1024.0 * 1024))
}
