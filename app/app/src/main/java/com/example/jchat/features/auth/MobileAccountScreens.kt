package com.example.jchat.features.auth

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.core.ui.ScreenTitle
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.GoogleMobileSignIn
import com.example.jchat.data.auth.LinkedDevice
import com.example.jchat.data.auth.MobileAccountSession
import com.example.jchat.data.auth.QrDeviceDetails
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch

@Composable
fun MobileAccountScreen(
    serverUrl: String,
    serverConnected: Boolean,
    loginNotice: String? = null,
    onConfigureServer: () -> Unit,
    onLoggedIn: (MobileAccountSession) -> Unit,
    onCancel: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var googleEnabled by remember(serverUrl) { mutableStateOf(false) }
    var googleConfigMessage by remember(serverUrl) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(serverUrl, serverConnected) {
        googleEnabled = false
        googleConfigMessage = null
        if (!serverConnected) return@LaunchedEffect
        try {
            val config = JChatApi.googleOAuthConfig(serverUrl)
            googleEnabled = config.enabled
            if (!config.enabled) {
                googleConfigMessage = "El inicio de sesión con Google no está habilitado en este servidor."
            }
        } catch (configError: Exception) {
            googleConfigMessage = configError.message ?: "No se pudo consultar la configuración de Google."
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        MaterialSymbol(
            "chat_bubble",
            size = 44.sp,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(10.dp))
        Text("JChat", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Tus conversaciones, en un solo lugar",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(24.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MaterialSymbol(
                        if (serverConnected) "check_circle" else "error",
                        color = if (serverConnected) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.error
                    )
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(
                            if (serverConnected) "Servidor conectado" else "Servidor no verificado",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            serverUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text("Inicia sesión para continuar", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                loginNotice?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Correo electrónico") },
                    leadingIcon = { MaterialSymbol("mail") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Contraseña") },
                    leadingIcon = { MaterialSymbol("lock") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                error?.let {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MaterialSymbol("error", color = MaterialTheme.colorScheme.error)
                        Text(
                            it,
                            Modifier.padding(start = 8.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Button(
                    onClick = {
                        if (submitting) return@Button
                        submitting = true
                        error = null
                        scope.launch {
                            try {
                                onLoggedIn(JChatApi.login(serverUrl, email.trim(), password))
                            } catch (loginError: Exception) {
                                error = loginError.message ?: "No se pudo iniciar sesión."
                            } finally {
                                submitting = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting && serverConnected
                ) {
                    if (submitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.height(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Text("  Iniciando sesión…")
                    } else {
                        Text("Iniciar sesión")
                    }
                }
                OutlinedButton(
                    onClick = {
                        if (submitting) return@OutlinedButton
                        submitting = true
                        error = null
                        scope.launch {
                            try {
                                val config = JChatApi.googleOAuthConfig(serverUrl)
                                if (!config.enabled) {
                                    throw IllegalStateException(
                                        "El inicio de sesión con Google no está habilitado en este servidor."
                                    )
                                }
                                onLoggedIn(GoogleMobileSignIn(context).signIn(serverUrl, config.clientId))
                            } catch (loginError: Exception) {
                                error = loginError.message ?: "No se pudo iniciar sesión con Google."
                            } finally {
                                submitting = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting && serverConnected && googleEnabled
                ) {
                    if (submitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.height(18.dp),
                            strokeWidth = 2.dp
                        )
                        Text("  Conectando con Google…")
                    } else {
                        Text("Continuar con Google")
                    }
                }
                googleConfigMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "Tu cuenta debe tener el correo verificado. La sesión se guarda cifrada en este dispositivo.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = onConfigureServer) {
            MaterialSymbol("dns", size = 18.sp, color = MaterialTheme.colorScheme.primary)
            Text("  Cambiar servidor")
        }
        onCancel?.let {
            TextButton(onClick = it) { Text("Volver a la cuenta abierta") }
        }
    }
}

private data class ScannedQr(val challengeId: String, val secret: String)
private data class ApprovalPrompt(val qr: ScannedQr, val details: QrDeviceDetails)

@Composable
fun LinkedDevicesScreen(serverUrl: String, token: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<LinkedDevice>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var approval by remember { mutableStateOf<ApprovalPrompt?>(null) }
    var refresh by remember { mutableStateOf(0) }

    LaunchedEffect(token, refresh) {
        loading = true
        error = null
        try {
            devices = JChatApi.linkedDevices(serverUrl, token)
        } catch (loadError: Exception) {
            error = loadError.message ?: "No se pudieron cargar los dispositivos."
        } finally {
            loading = false
        }
    }

    fun openApproval(rawValue: String?) {
        if (rawValue == null) {
            error = "El código no contiene información de vinculación."
            return
        }
        val uri = Uri.parse(rawValue)
        if (uri.scheme != "jchat" || uri.host != "link") {
            error = "Este código QR no es de vinculación de JChat."
            return
        }
        val challengeId = uri.getQueryParameter("challengeId")
        val secret = uri.getQueryParameter("secret")
        if (challengeId.isNullOrBlank() || secret.isNullOrBlank()) {
            error = "El código QR está incompleto."
            return
        }
        val qr = ScannedQr(challengeId, secret)
        scanning = true
        error = null
        scope.launch {
            try {
                val details = JChatApi.qrDetails(serverUrl, token, qr.challengeId, qr.secret)
                approval = ApprovalPrompt(qr, details)
            } catch (detailsError: Exception) {
                error = detailsError.message ?: "No se pudo validar el código QR."
            } finally {
                scanning = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Dispositivos vinculados", "Administra dónde está abierta tu cuenta")
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    error = null
                    GmsBarcodeScanning.getClient(context).startScan()
                        .addOnSuccessListener { barcode -> openApproval(barcode.rawValue) }
                        .addOnCanceledListener { }
                        .addOnFailureListener { scanError ->
                            error = scanError.message ?: "No se pudo abrir el lector QR."
                        }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !scanning
            ) {
                if (scanning) {
                    CircularProgressIndicator()
                    Spacer(Modifier.width(10.dp))
                }
                Text(if (scanning) "Comprobando código…" else "Vincular dispositivo")
            }
            Text(
                "Escanea únicamente códigos que estés viendo en la página de inicio de sesión de JChat.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Text("Sesiones activas", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (loading) {
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            } else if (devices.isEmpty()) {
                Text("No hay sesiones activas.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                devices.forEach { device ->
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                device.deviceName,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (device.current) {
                                Text("Este dispositivo", color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall)
                            } else {
                                TextButton(onClick = {
                                    scope.launch {
                                        try {
                                            feedback = JChatApi.unlinkDevice(serverUrl, token, device.sessionId)
                                            refresh += 1
                                        } catch (unlinkError: Exception) {
                                            error = unlinkError.message ?: "No se pudo desvincular el dispositivo."
                                        }
                                    }
                                }) { Text("Desvincular") }
                            }
                        }
                        Text(
                            "${device.deviceType} · ${device.createdAt}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    approval?.let { prompt ->
        AlertDialog(
            onDismissRequest = { approval = null },
            title = { Text("¿Vincular este dispositivo?") },
            text = {
                Text(
                    "Se iniciará sesión en:\n${prompt.details.deviceName}\n\n" +
                        "Solo continúa si reconoces este navegador."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    approval = null
                    scanning = true
                    scope.launch {
                        try {
                            feedback = JChatApi.approveQr(
                                serverUrl,
                                token,
                                prompt.qr.challengeId,
                                prompt.qr.secret
                            )
                            refresh += 1
                        } catch (approvalError: Exception) {
                            error = approvalError.message ?: "No se pudo aprobar el acceso."
                        } finally {
                            scanning = false
                        }
                    }
                }) { Text("Vincular dispositivo") }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    approval = null
                    scanning = true
                    scope.launch {
                        try {
                            feedback = JChatApi.rejectQr(
                                serverUrl,
                                token,
                                prompt.qr.challengeId,
                                prompt.qr.secret
                            )
                            refresh += 1
                        } catch (rejectError: Exception) {
                            error = rejectError.message ?: "No se pudo rechazar el acceso."
                        } finally {
                            scanning = false
                        }
                    }
                }) { Text("Rechazar") }
            }
        )
    }
}
