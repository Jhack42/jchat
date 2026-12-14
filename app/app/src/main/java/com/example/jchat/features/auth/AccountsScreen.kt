package com.example.jchat.features.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.jchat.core.ui.ContactAvatar
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.core.ui.ScreenTitle
import com.example.jchat.data.auth.SavedAccount

@Composable
fun AccountsScreen(
    accounts: List<SavedAccount>,
    activeAccountId: String?,
    onBack: () -> Unit,
    onAddAccount: () -> Unit,
    onSelectAccount: (SavedAccount) -> Unit,
    onRemoveAccount: (SavedAccount) -> Unit
) {
    var pendingRemoval by remember { mutableStateOf<SavedAccount?>(null) }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle(
            "Cuentas",
            "Elige qué cuenta usar en este dispositivo",
            trailing = {
                IconButton(onClick = onBack) {
                    MaterialSymbol("arrow_back")
                }
            }
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(onClick = onAddAccount, modifier = Modifier.fillMaxWidth()) {
                MaterialSymbol("person_add", color = MaterialTheme.colorScheme.onPrimary)
                Text("  Agregar cuenta")
            }
            accounts.forEach { account ->
                val selected = account.id == activeAccountId
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelectAccount(account) }
                            .padding(start = 14.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ContactAvatar(
                            account.displayName.take(2).uppercase(),
                            0xFFD1F2E8,
                            size = 44
                        )
                        Column(
                            Modifier.weight(1f).padding(horizontal = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                account.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                account.email.ifBlank { account.serverUrl },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (selected) {
                                Text(
                                    "En uso",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(onClick = { pendingRemoval = account }) {
                            MaterialSymbol(
                                "delete_outline",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            if (accounts.isEmpty()) {
                Text(
                    "Todavía no hay cuentas guardadas.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    pendingRemoval?.let { account ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("¿Quitar esta cuenta?") },
            text = {
                Text(
                    "Se quitará la sesión guardada de este dispositivo. " +
                        "La cuenta y sus datos del servidor no se eliminarán."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemoval = null
                    onRemoveAccount(account)
                }) { Text("Quitar cuenta") }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingRemoval = null }) { Text("Cancelar") }
            }
        )
    }
}
