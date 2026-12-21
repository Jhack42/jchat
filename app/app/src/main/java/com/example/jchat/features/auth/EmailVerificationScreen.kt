package com.example.jchat.features.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.data.auth.JChatApi
import kotlinx.coroutines.launch

@Composable
fun EmailVerificationScreen(
    serverUrl: String,
    token: String,
    onDone: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var submitting by remember { mutableStateOf(false) }
    var verified by remember { mutableStateOf(false) }
    var message by remember {
        mutableStateOf(
            "Confirma tu correo para activar la cuenta. La solicitud se enviará al servidor " +
                "que generó este enlace; tu servidor guardado en JChat no cambiará."
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                MaterialSymbol(
                    if (verified) "mark_email_read" else "mail",
                    size = 42.sp,
                    color = if (verified) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.primary
                )
                Text(
                    if (verified) "Correo verificado" else "Verifica tu correo",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    serverUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (verified) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!verified) {
                    Button(
                        onClick = {
                            if (submitting) return@Button
                            submitting = true
                            scope.launch {
                                try {
                                    message = JChatApi.verifyEmail(serverUrl, token)
                                    verified = true
                                } catch (verificationError: Exception) {
                                    message = verificationError.message
                                        ?: "No se pudo verificar el correo."
                                } finally {
                                    submitting = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !submitting
                    ) {
                        if (submitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.height(18.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp
                            )
                            Text("  Verificando…")
                        } else {
                            Text("Verificar mi correo")
                        }
                    }
                }
                TextButton(onClick = onDone, enabled = !submitting) {
                    Text(if (verified) "Continuar a JChat" else "Cancelar")
                }
            }
        }
    }
}
