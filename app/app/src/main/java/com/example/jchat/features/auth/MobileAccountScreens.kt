package com.example.jchat.features.auth

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.jchat.R
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.core.ui.ScreenTitle
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.JChatApiException
import com.example.jchat.data.auth.GoogleMobileSignIn
import com.example.jchat.data.auth.LinkedDevice
import com.example.jchat.data.auth.MobileAccountSession
import com.example.jchat.data.auth.MobileRegistrationResult
import com.example.jchat.data.auth.QrDeviceDetails
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

@Composable
fun MobileAccountScreen(
    serverUrl: String,
    serverConnected: Boolean,
    loginNotice: String? = null,
    loginDiagnostic: String? = null,
    onConfigureServer: () -> Unit,
    onLoggedIn: (MobileAccountSession) -> Unit,
    onCancel: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var email by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var termsAccepted by remember { mutableStateOf(false) }
    var isRegistering by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var diagnosticCopied by remember(loginDiagnostic) { mutableStateOf(false) }
    var accountNotice by remember(loginNotice) { mutableStateOf(loginNotice) }
    var registrationResult by remember { mutableStateOf<MobileRegistrationResult?>(null) }
    var googleEnabled by remember(serverUrl) { mutableStateOf(false) }
    var googleConfigMessage by remember(serverUrl) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(diagnosticCopied) {
        if (diagnosticCopied) {
            delay(1_500)
            diagnosticCopied = false
        }
    }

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
                Text(
                    if (isRegistering) "Crea tu cuenta" else "Inicia sesión para continuar",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                if (registrationResult == null) accountNotice?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                registrationResult?.let { result ->
                    val needsVerification = result.accountStatus == "verification_pending"
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MaterialSymbol(
                                    if (result.emailSent == true) "mark_email_read" else "mail",
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    result.notificationTitle ?: when {
                                        result.emailSent == true ->
                                            "Se envió el correo de verificación"
                                        needsVerification -> "Revisa tu correo para verificar la cuenta"
                                        else -> "Cuenta creada"
                                    },
                                    modifier = Modifier.padding(start = 8.dp),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                            if (needsVerification) {
                                Text(
                                    when (result.emailStatus) {
                                        "sent" ->
                                            "Se envió a $email. Revisa la bandeja de entrada y el spam."
                                        "failed" ->
                                            "La cuenta queda pendiente, pero el servidor no pudo enviar el correo."
                                        "unknown" ->
                                            "El servidor no pudo confirmar el envío a $email. Revisa el correo y el spam."
                                        else -> "La cuenta se registró con $email y requiere verificación."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                            Text(
                                result.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            TextButton(
                                onClick = { registrationResult = null },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Volver al inicio de sesión")
                            }
                        }
                    }
                }
                loginDiagnostic?.let { diagnostic ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                "Diagnóstico del cierre de sesión",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                "Incluye el paso que falló, la respuesta del servidor y los detalles técnicos. " +
                                    "Los tokens y secretos se ocultan.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            TextButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(diagnostic))
                                    diagnosticCopied = true
                                }
                            ) {
                                MaterialSymbol(
                                    if (diagnosticCopied) "check" else "content_copy",
                                    size = 18.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    if (diagnosticCopied) "  Diagnóstico copiado"
                                    else "  Copiar diagnóstico",
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
                if (isRegistering) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Nombre de usuario") },
                        leadingIcon = { MaterialSymbol("person") },
                        singleLine = true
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
                if (isRegistering) {
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Confirmar contraseña") },
                        leadingIcon = { MaterialSymbol("lock") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = termsAccepted,
                            onCheckedChange = { termsAccepted = it },
                            enabled = !submitting
                        )
                        Text(
                            "Acepto los términos de servicio y la política de privacidad.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.clickable(enabled = !submitting) {
                                termsAccepted = !termsAccepted
                            }
                        )
                    }
                    Text(
                        "Si esta es la primera cuenta de la instancia, recibirá el rol de administrador.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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
                        if (isRegistering) {
                            val cleanUsername = username.trim()
                            val cleanEmail = email.trim()
                            val validationError = when {
                                !Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(cleanEmail) ->
                                    "Escribe un correo electrónico válido."
                                password.length !in 6..100 ->
                                    "La contraseña debe tener entre 6 y 100 caracteres."
                                password != confirmPassword ->
                                    "Las contraseñas no coinciden."
                                !termsAccepted ->
                                    "Acepta los términos para poder crear tu cuenta."
                                else -> null
                            }
                            if (validationError != null) {
                                error = validationError
                                return@Button
                            }
                            submitting = true
                            error = null
                            scope.launch {
                                try {
                                    val result = JChatApi.register(
                                        serverUrl,
                                        cleanUsername,
                                        cleanEmail,
                                        password,
                                        termsAccepted
                                    )
                                    email = cleanEmail
                                    password = ""
                                    confirmPassword = ""
                                    isRegistering = false
                                    error = null
                                    accountNotice = null
                                    registrationResult = result
                                } catch (registrationError: Exception) {
                                    error = registrationError.message ?: "No se pudo crear la cuenta."
                                } finally {
                                    submitting = false
                                }
                            }
                            return@Button
                        }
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
                        Text(if (isRegistering) "  Creando cuenta…" else "  Iniciando sesión…")
                    } else {
                        Text(if (isRegistering) "Crear cuenta" else "Iniciar sesión")
                    }
                }
                if (!isRegistering) OutlinedButton(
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
                if (!isRegistering) googleConfigMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = {
                        isRegistering = !isRegistering
                        error = null
                        accountNotice = null
                        registrationResult = null
                    },
                    enabled = !submitting
                ) {
                    Text(
                        if (isRegistering) "¿Ya tienes cuenta? Inicia sesión"
                        else "¿No tienes cuenta? Regístrate"
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (!isRegistering) {
            Text(
                "Tu cuenta debe tener el correo verificado. La sesión se guarda cifrada en este dispositivo.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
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
fun LinkedDevicesScreen(
    serverUrl: String,
    token: String,
    historyTransferDiagnostics: List<String> = emptyList(),
    onLinkedProfileSync: suspend (String) -> Boolean = { false },
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<LinkedDevice>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var approval by remember { mutableStateOf<ApprovalPrompt?>(null) }
    var closingDevice by remember { mutableStateOf<LinkedDevice?>(null) }
    var closingDiagnostic by remember { mutableStateOf<String?>(null) }
    var closingStatus by remember { mutableStateOf<String?>(null) }
    var historyDiagnosticCopied by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }

    LaunchedEffect(historyDiagnosticCopied) {
        if (historyDiagnosticCopied) {
            delay(1_500)
            historyDiagnosticCopied = false
        }
    }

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
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                MaterialSymbol("arrow_back", size = 28.sp)
            }
            Text(
                "Dispositivos vinculados",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(2.dp))
            Image(
                painter = painterResource(R.drawable.dispositivos_conectados),
                contentDescription = "Dispositivos vinculados",
                modifier = Modifier.fillMaxWidth().height(190.dp),
                contentScale = ContentScale.Fit
            )
            Text(
                "Puedes vincular otros dispositivos a esta cuenta.",
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    "Más ",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Text(
                    "información",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(2.dp))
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
                modifier = Modifier.fillMaxWidth().height(56.dp),
                enabled = !scanning,
                shape = RoundedCornerShape(28.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF00C853),
                    contentColor = Color(0xFF101820)
                )
            ) {
                if (scanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = Color(0xFF101820)
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(if (scanning) "Comprobando código…" else "Vincular dispositivo")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(8.dp))
            Text(
                "Estado del dispositivo",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Toca un dispositivo para cambiar su nombre o cerrar sesión.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (loading) {
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            } else if (devices.isEmpty()) {
                Text("No hay sesiones activas.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                devices.forEach { device ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(52.dp).clip(CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            MaterialSymbol(
                                when {
                                    device.deviceType.uppercase() == "MOBILE" -> "smartphone"
                                    device.deviceName.contains("Windows", ignoreCase = true) -> "laptop_windows"
                                    else -> "public"
                                },
                                size = 30.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Column(
                            Modifier.weight(1f).padding(start = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                device.deviceName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (device.current) {
                                Text(
                                    "Este dispositivo · ${device.createdAt}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!device.current) {
                                Text(
                                    "Última actividad ${device.createdAt}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (device.deviceType.equals("WEB", ignoreCase = true)) {
                                Text(
                                    historyTransferDiagnostics.lastOrNull()?.substringAfter(' ')
                                        ?: "Esperando una solicitud de historial desde JChat Web. Aún no se han exportado ni enviado chats.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2
                                )
                                TextButton(
                                    onClick = {
                                        clipboardManager.setText(
                                            AnnotatedString(
                                                historyTransferDiagnostics.joinToString("\n")
                                                    .ifBlank {
                                                        """
                                                        Estado: esperando solicitud de historial desde JChat Web.
                                                        No se ha leído ni exportado el historial.
                                                        No se han enviado bloques.
                                                        Abre JChat Web, corrige el registro/conexión Realtime y vuelve a solicitar la importación.
                                                        """.trimIndent()
                                                    }
                                            )
                                        )
                                        historyDiagnosticCopied = true
                                        feedback = "Proceso de transferencia copiado."
                                    },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 0.dp,
                                        vertical = 0.dp
                                    )
                                ) {
                                    MaterialSymbol("content_copy", size = 16.sp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (historyDiagnosticCopied) "Proceso copiado"
                                        else "Copiar proceso de chats"
                                    )
                                }
                            }
                        }
                        if (!device.current) {
                            TextButton(
                                enabled = closingDevice == null,
                                onClick = {
                                closingDevice = device
                                closingDiagnostic = null
                                closingStatus = "Enviando solicitud de cierre…"
                                scope.launch {
                                    try {
                                        val unlinkResponse = JChatApi.unlinkDevice(serverUrl, token, device.sessionId)
                                        feedback = unlinkResponse.optString("message")
                                        val gatewayReached = unlinkResponse.optBoolean("realtimeGatewayReached", false)
                                        val disconnected = unlinkResponse.optInt("realtimeDisconnected", 0)
                                        val realtimeStatus = unlinkResponse.optInt("realtimeHttpStatus", 0)
                                        closingStatus = "Esperando confirmación del servidor…"
                                        var confirmed = false
                                        repeat(20) { attempt ->
                                            if (attempt > 0) delay(500)
                                            try {
                                                val status = JChatApi.revocationStatus(serverUrl, token, device.sessionId)
                                                if (status.optBoolean("confirmed", false)) {
                                                    confirmed = true
                                                    val refreshed = JChatApi.linkedDevices(serverUrl, token)
                                                    devices = refreshed
                                                    feedback = "Sesión cerrada y confirmada por el dispositivo"
                                                    closingStatus = "Sesión cerrada correctamente"
                                                    closingDevice = null
                                                    closingDiagnostic = null
                                                    return@repeat
                                                }
                                            } catch (pollError: Exception) {
                                                closingDiagnostic = buildString {
                                                    append("GET /bak/api/mobile/auth/linked-devices\n")
                                                    append(pollError.javaClass.simpleName)
                                                    append(": ")
                                                    append(pollError.message ?: "Error desconocido")
                                                }
                                            }
                                        }
                                        if (!confirmed) {
                                            closingStatus = null
                                            closingDiagnostic = buildString {
                                                append("DELETE /bak/api/mobile/auth/linked-devices/")
                                                append(device.sessionId)
                                                append('\n')
                                                append("La sesión no dejó de aparecer después de 10 segundos.")
                                                append('\n')
                                                append("Realtime token configurado: ")
                                                append(if (unlinkResponse.optBoolean("realtimeAdminTokenConfigured", false)) "sí" else "no")
                                                append('\n')
                                                append("Realtime base URL: ")
                                                append(unlinkResponse.optString("realtimeBaseUrl"))
                                                append('\n')
                                                append("Realtime motivo: ")
                                                append(unlinkResponse.optString("realtimeReason"))
                                                append('\n')
                                                append("Realtime gateway alcanzable: ")
                                                append(if (unlinkResponse.optBoolean("realtimeGatewayReached", false)) "sí" else "no")
                                                append('\n')
                                                append("Realtime HTTP: ")
                                                append(unlinkResponse.optInt("realtimeHttpStatus", 0))
                                            }
                                        }
                                    } catch (unlinkError: Exception) {
                                        closingStatus = null
                                        closingDiagnostic = if (unlinkError is JChatApiException) {
                                            buildString {
                                                append(unlinkError.method)
                                                append(' ')
                                                append(unlinkError.path)
                                                append('\n')
                                                append("HTTP ")
                                                append(unlinkError.statusCode)
                                                append('\n')
                                                append(unlinkError.message ?: "Error desconocido")
                                                if (unlinkError.responseBody.isNotBlank()) {
                                                    append('\n')
                                                    append("Respuesta: ")
                                                    append(unlinkError.responseBody)
                                                }
                                            }
                                        } else {
                                            buildString {
                                                append(unlinkError.javaClass.simpleName)
                                                append(": ")
                                                append(unlinkError.message ?: "No se pudo desvincular el dispositivo.")
                                            }
                                        }
                                    }
                                }
                            }) { Text("Cerrar") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (closingDevice != null) {
        AlertDialog(
            onDismissRequest = {
                if (closingDiagnostic != null) {
                    closingDevice = null
                    closingDiagnostic = null
                    closingStatus = null
                }
            },
            title = {
                Text(
                    if (closingDiagnostic != null) "No se pudo confirmar el cierre"
                    else "Cerrando sesión"
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (closingDiagnostic != null) {
                        Text(closingDiagnostic ?: "Error desconocido.")
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(
                                closingStatus ?: "Esperando confirmación…",
                                Modifier.padding(start = 10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (closingDiagnostic != null) {
                    TextButton(onClick = {
                        clipboardManager.setText(AnnotatedString(closingDiagnostic ?: ""))
                        feedback = "Diagnóstico copiado"
                    }) {
                        Text("Copiar diagnóstico")
                    }
                }
            },
            dismissButton = {
                if (closingDiagnostic != null) {
                    TextButton(onClick = {
                        closingDevice = null
                        closingDiagnostic = null
                        closingStatus = null
                    }) { Text("Cerrar") }
                }
            }
        )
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
                        val previousSessionIds = devices.map { it.sessionId }.toSet()
                        var approvalSucceeded = false
                        try {
                            feedback = JChatApi.approveQr(
                                serverUrl,
                                token,
                                prompt.qr.challengeId,
                                prompt.qr.secret
                            )
                            approvalSucceeded = true
                        } catch (approvalError: Exception) {
                            error = approvalError.message ?: "No se pudo aprobar el acceso."
                        } finally {
                            scanning = false
                        }
                        if (!approvalSucceeded) return@launch
                        scanning = true
                        var linkedDeviceAdded = false
                        for (attempt in 0 until 30) {
                            if (attempt > 0) delay(500)
                            try {
                                val refreshedDevices = JChatApi.linkedDevices(serverUrl, token)
                                linkedDeviceAdded = refreshedDevices.any {
                                    it.sessionId !in previousSessionIds
                                }
                                if (linkedDeviceAdded) {
                                    devices = refreshedDevices
                                    break
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // La sesión puede tardar unos momentos en aparecer.
                            }
                        }
                        scanning = false
                        if (!linkedDeviceAdded) {
                            refresh += 1
                            feedback = "El dispositivo fue aprobado, pero aún no aparece en la lista."
                            return@launch
                        }

                        try {
                            val profile = JChatApi.currentAccount(serverUrl, token)
                                ?: throw IllegalStateException(
                                    "No se pudieron cargar los datos de perfil de la cuenta."
                                )
                            feedback = if (onLinkedProfileSync(profile.username)) {
                                "Dispositivo vinculado. Se enviaron el nombre, la foto y los nombres " +
                                    "guardados de tus contactos."
                            } else {
                                "Dispositivo vinculado, pero no se pudo enviar el perfil ahora. " +
                                    "Deja ambos dispositivos conectados e inténtalo de nuevo."
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (syncError: Exception) {
                            feedback = "Dispositivo vinculado, pero falló la sincronización del perfil: " +
                                (syncError.message ?: "error desconocido")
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
