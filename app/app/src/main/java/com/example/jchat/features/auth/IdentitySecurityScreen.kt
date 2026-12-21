package com.example.jchat.features.auth

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.core.ui.ScreenTitle
import com.example.jchat.data.auth.IdentityKeyMaterial
import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.auth.IdentityProtocol
import com.example.jchat.data.auth.PendingDeviceAuthorization
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.JChatApiException
import com.example.jchat.data.auth.RecoveryCodeMaterial
import com.example.jchat.data.auth.RecoveryCodeService
import com.example.jchat.data.auth.RemoteIdentityStatus
import com.example.jchat.data.auth.RemoteRecoveryKeyStatus
import com.example.jchat.data.auth.SavedAccount
import com.example.jchat.data.local.SqlCipherChatStore
import com.example.jchat.data.local.StoredDeviceKey
import com.example.jchat.data.local.StoredIdentityKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

@Composable
fun IdentitySecurityScreen(
    serverUrl: String,
    account: SavedAccount,
    initialToken: String,
    store: SqlCipherChatStore,
    onSessionTokenUpdated: (String) -> Unit,
    autoSetupOnEnter: Boolean = false,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var sessionToken by remember(initialToken) { mutableStateOf(initialToken) }
    var identityStatus by remember { mutableStateOf<RemoteIdentityStatus?>(null) }
    var recoveryStatus by remember { mutableStateOf<RemoteRecoveryKeyStatus?>(null) }
    var localRecoveryStatus by remember { mutableStateOf<String?>(null) }
    var recoveryMaterial by remember { mutableStateOf<RecoveryCodeMaterial?>(null) }
    var recoveryVerificationCode by remember(recoveryMaterial) { mutableStateOf("") }
    val recoveryCode = remember(recoveryMaterial) {
        recoveryMaterial?.let { String(it.code) }.orEmpty()
    }
    var recoveryCodeCopied by remember { mutableStateOf(false) }
    var recoveryFileNotice by remember { mutableStateOf<String?>(null) }
    var pendingRecoveryCodeExport by remember { mutableStateOf<String?>(null) }
    var automaticIdentityCreationStarted by remember(serverUrl, account.userId) {
        mutableStateOf(false)
    }
    var automaticRecoveryGenerationStarted by remember(serverUrl, account.userId) {
        mutableStateOf(false)
    }
    var hasLocalIdentityKey by remember { mutableStateOf(false) }
    var hasActiveLocalDevice by remember { mutableStateOf(false) }
    var deviceAuthorizationNotice by remember { mutableStateOf<String?>(null) }
    var pendingDeviceAuthorizations by remember {
        mutableStateOf<List<PendingDeviceAuthorization>>(emptyList())
    }
    var loading by remember { mutableStateOf(true) }
    var statusUnavailable by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorDiagnostic by remember { mutableStateOf<String?>(null) }
    var diagnosticCopied by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val recoveryCodeFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { destination ->
        val codeToSave = pendingRecoveryCodeExport
        pendingRecoveryCodeExport = null
        if (destination != null && codeToSave != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val output = requireNotNull(
                            context.contentResolver.openOutputStream(destination, "wt")
                        ) {
                            "No se pudo abrir el archivo seleccionado."
                        }
                        output.bufferedWriter(Charsets.UTF_8).use { writer ->
                            writer.appendLine(codeToSave)
                        }
                    }
                    recoveryFileNotice = "Archivo guardado. Consérvalo en un lugar seguro."
                    error = null
                    errorDiagnostic = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: "No se pudo guardar el archivo de recuperación."
                    errorDiagnostic = buildIdentityErrorDiagnostic(
                        serverUrl,
                        "Guardar archivo Recovery Key",
                        failure
                    )
                }
            }
        }
    }

    val recoveryCodeImportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { source ->
        if (source != null) {
            scope.launch {
                try {
                    recoveryVerificationCode = withContext(Dispatchers.IO) {
                        val input = requireNotNull(context.contentResolver.openInputStream(source)) {
                            "No se pudo abrir el archivo seleccionado."
                        }
                        input.use { stream ->
                            val bytes = ByteArray(257)
                            try {
                                var size = 0
                                while (size < bytes.size) {
                                    val count = stream.read(bytes, size, bytes.size - size)
                                    if (count < 0) break
                                    size += count
                                }
                                require(size <= 256) {
                                    "El archivo no contiene una clave de recuperación válida."
                                }
                                String(bytes, 0, size, Charsets.US_ASCII).trim()
                            } finally {
                                bytes.fill(0)
                            }
                        }
                    }
                    recoveryFileNotice = "Archivo cargado. La clave se comprobará en este dispositivo."
                    error = null
                    errorDiagnostic = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = failure.message ?: "No se pudo leer el archivo de recuperación."
                    errorDiagnostic = null
                }
            }
        }
    }

    DisposableEffect(recoveryMaterial) {
        val materialToClose = recoveryMaterial
        onDispose { materialToClose?.close() }
    }

    LaunchedEffect(diagnosticCopied) {
        if (diagnosticCopied) {
            delay(1_500)
            diagnosticCopied = false
        }
    }

    LaunchedEffect(recoveryCodeCopied) {
        if (recoveryCodeCopied) {
            delay(1_500)
            recoveryCodeCopied = false
        }
    }

    suspend fun refresh(currentToken: String) {
        loading = true
        error = null
        errorDiagnostic = null
        statusUnavailable = false
        identityStatus = null
        recoveryStatus = null
        hasLocalIdentityKey = false
        pendingDeviceAuthorizations = emptyList()
        localRecoveryStatus = null
        try {
            val identity = JChatApi.currentIdentity(serverUrl, currentToken)
            identityStatus = identity
            if (identity.configured && identity.identityRef != null) {
                hasLocalIdentityKey = store.identityKeyId(identity.identityRef) != null
                recoveryStatus = JChatApi.recoveryKeyStatus(serverUrl, currentToken)
                val remote = recoveryStatus!!
                val activeDevice = store.activeDeviceKey(
                    serverUrl,
                    account.userId,
                    identity.identityRef
                )
                hasActiveLocalDevice = activeDevice != null
                activeDevice?.close()
                if (activeDevice != null) {
                    pendingDeviceAuthorizations =
                        JChatApi.pendingDeviceAuthorizations(serverUrl, currentToken)
                }
                val savedState = store.recoveryState(
                    serverUrl,
                    account.userId,
                    identity.identityRef
                )
                val localStatus = when (remote.status) {
                    "ACTIVE" -> "REGISTERED"
                    "REVOKED" -> "REVOKED"
                    else -> when (savedState?.status) {
                        "PENDING", "ERROR" -> savedState.status
                        else -> "UNCONFIGURED"
                    }
                }
                localRecoveryStatus = localStatus
                store.saveRecoveryState(
                    serverOrigin = serverUrl,
                    remoteUserId = account.userId,
                    identityRef = identity.identityRef,
                    status = localStatus,
                    keyId = remote.keyId ?: savedState?.keyId,
                    protocolVersion = remote.protocolVersion ?: savedState?.protocolVersion,
                    configuredAt = remote.registeredAt?.let {
                        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
                    } ?: savedState?.configuredAt
                )
            } else {
                recoveryStatus = null
                localRecoveryStatus = null
                hasLocalIdentityKey = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (loadError: Exception) {
            statusUnavailable = true
            error = loadError.message ?: "No se pudo consultar la configuración de identidad."
            errorDiagnostic = buildIdentityErrorDiagnostic(
                serverUrl,
                "Consultar estado de identidad",
                loadError
            )
        } finally {
            loading = false
        }
    }

    LaunchedEffect(serverUrl, account.userId, sessionToken) {
        refresh(sessionToken)
    }

    fun reportFailure(
        failure: Exception,
        operation: String = "Operación de identidad",
        lastCompletedStep: String? = null
    ) {
        error = failure.message ?: "No se pudo completar la operación criptográfica."
        errorDiagnostic = buildIdentityErrorDiagnostic(
            serverUrl,
            operation,
            failure,
            lastCompletedStep
        )
        diagnosticCopied = false
        identityStatus?.identityRef?.let { identityRef ->
            try {
                localRecoveryStatus = "ERROR"
                val savedState = store.recoveryState(serverUrl, account.userId, identityRef)
                store.saveRecoveryState(
                    serverUrl,
                    account.userId,
                    identityRef,
                    "ERROR",
                    recoveryStatus?.keyId ?: savedState?.keyId,
                    recoveryStatus?.protocolVersion ?: savedState?.protocolVersion,
                    recoveryStatus?.registeredAt?.let {
                        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
                    } ?: savedState?.configuredAt
                )
            } catch (stateFailure: Exception) {
                error = "$error\nNo se pudo guardar el estado local de Recovery Key."
                errorDiagnostic = buildString {
                    append(errorDiagnostic.orEmpty())
                    appendLine("local_state_error_class=${stateFailure.javaClass.name}")
                    append("local_state_error_message=${redactDiagnostic(stateFailure.message.orEmpty())}")
                }
            }
        }
    }

    fun createIdentity() {
        if (working) return
        working = true
        error = null
        errorDiagnostic = null
        deviceAuthorizationNotice = null
        scope.launch {
            var generated: IdentityKeyMaterial? = null
            var storedCredentials: com.example.jchat.data.local.StoredIdentityCredentials? = null
            try {
                storedCredentials = store.pendingIdentityCredentials(serverUrl, account.userId)
                if (storedCredentials == null) {
                    generated = withContext(Dispatchers.Default) { IdentityKeyService.generate() }
                    store.savePendingIdentityKeys(serverUrl, account.userId, generated)
                }
                val identityPublicKey = storedCredentials?.identityPublicKey
                    ?: requireNotNull(generated).identityPublicKey
                val identityPrivateSeed = storedCredentials?.identityPrivateSeed
                    ?: requireNotNull(generated).identityPrivateSeed
                val devicePublicKey = storedCredentials?.devicePublicKey
                    ?: requireNotNull(generated).devicePublicKey
                val devicePrivateSeed = storedCredentials?.devicePrivateSeed
                    ?: requireNotNull(generated).devicePrivateSeed
                val identityRef = storedCredentials?.identityRef ?: requireNotNull(generated).identityRef
                val deviceKeyId = storedCredentials?.deviceKeyId ?: requireNotNull(generated).deviceKeyId

                val result = JChatApi.bootstrapIdentity(
                    serverUrl = serverUrl,
                    token = sessionToken,
                    userId = account.userId,
                    identityPublicKey = identityPublicKey,
                    identityPrivateSeed = identityPrivateSeed,
                    devicePublicKey = devicePublicKey,
                    devicePrivateSeed = devicePrivateSeed,
                    displayName = account.displayName,
                    deviceName = "Android"
                )
                store.markIdentityBootstrapped(
                    serverUrl,
                    account.userId,
                    identityRef,
                    deviceKeyId,
                    result.deviceId
                )
                sessionToken = result.accessToken
                onSessionTokenUpdated(result.accessToken)
                refresh(result.accessToken)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                refresh(sessionToken)
                reportFailure(failure, "Crear identidad segura")
            } finally {
                generated?.close()
                storedCredentials?.close()
                working = false
            }
        }
    }

    fun prepareRecoveryCode() {
        val identityRef = identityStatus?.identityRef ?: return
        if (working || recoveryMaterial != null) return
        working = true
        error = null
        errorDiagnostic = null
        scope.launch {
            try {
                val material = withContext(Dispatchers.Default) {
                    RecoveryCodeService.generate(identityRef)
                }
                recoveryCodeCopied = false
                recoveryFileNotice = null
                recoveryMaterial = material
                localRecoveryStatus = "PENDING"
                store.saveRecoveryState(
                    serverUrl,
                    account.userId,
                    identityRef,
                    "PENDING",
                    material.keyId,
                    RecoveryCodeService.PROTOCOL_VERSION,
                    null
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                reportFailure(failure, "Generar clave de recuperación")
            } finally {
                working = false
            }
        }
    }

    fun requestNewDeviceAuthorization() {
            val identity = identityStatus ?: return
            val identityRef = identity.identityRef ?: return
            val identityId = identity.identityId ?: return
            if (working) return
            working = true
            error = null
            scope.launch {
                var material: com.example.jchat.data.auth.DeviceKeyMaterial? = null
                try {
                    material = IdentityKeyService.generateDevice()
                    store.savePendingStandaloneDeviceKey(
                        serverUrl,
                        account.userId,
                        identityRef,
                        material
                    )
                    val challenge = JChatApi.requestDeviceAuthorization(
                        serverUrl,
                        sessionToken,
                        material.publicKey,
                        null,
                        "Android"
                    )
                    val proof = IdentityKeyService.sign(
                        material.privateSeed,
                        IdentityProtocol.deviceAuthorizationRequestMessage(
                            identityId,
                            challenge.requestId,
                            challenge.nonce,
                            material.publicKey,
                            "Android",
                            "ANDROID"
                        )
                    )
                    JChatApi.proveDeviceAuthorization(
                        serverUrl,
                        sessionToken,
                        challenge.requestId,
                        proof
                    )
                    deviceAuthorizationNotice =
                        "Solicitud creada. Aprueba este dispositivo desde otro dispositivo autorizado " +
                            "y después presiona «Comprobar aprobación»."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    reportFailure(failure, "Autorizar dispositivo")
                } finally {
                    material?.close()
                    working = false
                }
            }
        }

    fun checkNewDeviceAuthorization() {
            val identity = identityStatus ?: return
            val identityRef = identity.identityRef ?: return
            if (working) return
            working = true
            error = null
            errorDiagnostic = null
            deviceAuthorizationNotice = null
            scope.launch {
                var deviceKey: StoredDeviceKey? = null
                try {
                    deviceKey = store.pendingStandaloneDeviceKey(
                        serverUrl,
                        account.userId,
                        identityRef
                    ) ?: throw IllegalStateException("No hay una solicitud de dispositivo pendiente.")
                    val authorized = JChatApi.identityDevices(serverUrl, sessionToken).firstOrNull {
                        it.status == "ACTIVE" &&
                            it.signingPublicKey == IdentityProtocol.encode(deviceKey.publicKey)
                    }
                    if (authorized == null) {
                        deviceAuthorizationNotice =
                            "La solicitud sigue pendiente. Apruébala desde otro dispositivo autorizado " +
                                "y vuelve a presionar «Comprobar aprobación»."
                        return@launch
                    }
                    store.markStandaloneDeviceAuthorized(
                        serverUrl,
                        account.userId,
                        identityRef,
                        deviceKey.keyId,
                        authorized.deviceId
                    )
                    val boundToken = JChatApi.requestSessionDeviceBinding(
                        serverUrl,
                        sessionToken,
                        authorized.deviceId
                    )
                    val signature = IdentityKeyService.sign(
                        deviceKey.privateSeed,
                        IdentityProtocol.deviceSessionBindingMessage(boundToken)
                    )
                    val updatedToken = JChatApi.confirmSessionDeviceBinding(
                        serverUrl,
                        sessionToken,
                        boundToken,
                        byteArrayOf(),
                        signature
                    )
                    sessionToken = updatedToken
                    onSessionTokenUpdated(updatedToken)
                    hasActiveLocalDevice = true
                    deviceAuthorizationNotice = "Dispositivo autorizado correctamente."
                    refresh(updatedToken)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    reportFailure(failure, "Confirmar dispositivo")
                } finally {
                    deviceKey?.close()
                    working = false
                }
            }
        }

    fun approveDeviceAuthorization(request: PendingDeviceAuthorization) {
            val identity = identityStatus ?: return
            val identityRef = identity.identityRef ?: return
            if (working) return
            working = true
            error = null
            errorDiagnostic = null
            deviceAuthorizationNotice = null
            scope.launch {
                var deviceKey: StoredDeviceKey? = null
                try {
                    deviceKey = store.activeDeviceKey(serverUrl, account.userId, identityRef)
                        ?: throw IllegalStateException("Este dispositivo no está autorizado.")
                    val deviceId = deviceKey.deviceId
                        ?: throw IllegalStateException("El dispositivo local no está vinculado.")
                    val publicKey = IdentityProtocol.decodeCanonicalBase64Url(
                        request.signingPublicKey,
                        32
                    )
                    val signature = IdentityKeyService.sign(
                        deviceKey.privateSeed,
                        IdentityProtocol.deviceAuthorizationApprovalMessage(
                            requireNotNull(identity.identityId),
                            request.requestId,
                            request.nonce,
                            publicKey,
                            request.deviceName,
                            request.deviceType
                        )
                    )
                    JChatApi.approveDeviceAuthorization(
                        serverUrl,
                        sessionToken,
                        request.requestId,
                        deviceId,
                        signature
                    )
                    pendingDeviceAuthorizations = pendingDeviceAuthorizations.filterNot {
                        it.requestId == request.requestId
                    }
                    deviceAuthorizationNotice = "Solicitud aprobada. El otro dispositivo puede comprobarla."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    reportFailure(failure, "Aprobar dispositivo")
                } finally {
                    deviceKey?.close()
                    working = false
                }
            }
        }
    fun registerRecoveryKey(verificationCode: String) {
        val material = recoveryMaterial ?: return
        val identityRef = identityStatus?.identityRef ?: return
        if (working) return
        val suppliedCode = verificationCode.trim().toCharArray()
        working = true
        error = null
        errorDiagnostic = null
        scope.launch {
            var identityKey: StoredIdentityKey? = null
            var deviceKey: StoredDeviceKey? = null
            var lastCompletedStep = "recovery_code_validation_started"
            try {
                val matchesRegisteredKey = try {
                    withContext(Dispatchers.Default) {
                        RecoveryCodeService.matchesPublicKey(
                            suppliedCode,
                            identityRef,
                            material.publicKey
                        )
                    }
                } catch (failure: IllegalArgumentException) {
                    error = failure.message ?: "El formato de la clave de recuperación no es válido."
                    errorDiagnostic = null
                    return@launch
                }
                if (!matchesRegisteredKey) {
                    error = "La clave no coincide con la clave pública de recuperación esperada."
                    errorDiagnostic = null
                    return@launch
                }
                recoveryVerificationCode = ""
                lastCompletedStep = "recovery_code_validated"
                identityKey = store.identityKey(identityRef)
                    ?: throw IllegalStateException(
                        "No se encontró la clave privada local de identidad. " +
                        "La clave de recuperación no puede reconstruirla; restaura los datos " +
                            "de esta aplicación desde el dispositivo que creó la identidad o usa " +
                            "otro dispositivo autorizado."
                    )
                lastCompletedStep = "identity_private_key_loaded"
                var remoteDevice = store.activeDeviceKey(serverUrl, account.userId, identityRef)
                if (remoteDevice == null) {
                    val pending = store.pendingDeviceKey(serverUrl, account.userId, identityRef)
                        ?: throw IllegalStateException("No se encontró una clave privada local de dispositivo.")
                    val serverDevices = JChatApi.identityDevices(serverUrl, sessionToken)
                    val matching = serverDevices.firstOrNull {
                        it.status == "ACTIVE" &&
                            it.signingPublicKey == IdentityProtocol.encode(pending.publicKey)
                    } ?: throw IllegalStateException(
                        "Este dispositivo todavía no está autorizado en el servidor."
                    )
                    lastCompletedStep = "authorized_device_found"
                    store.markIdentityBootstrapped(
                        serverUrl,
                        account.userId,
                        identityRef,
                        pending.keyId,
                        matching.deviceId
                    )
                    pending.close()
                    remoteDevice = store.activeDeviceKey(serverUrl, account.userId, identityRef)
                    lastCompletedStep = "device_key_linked_locally"
                }
                deviceKey = remoteDevice
                    ?: throw IllegalStateException("No se encontró la clave privada local del dispositivo.")
                val deviceId = deviceKey.deviceId
                    ?: throw IllegalStateException("El dispositivo local no está vinculado al servidor.")
                lastCompletedStep = "device_private_key_loaded"

                var currentToken = sessionToken
                val currentIdentity = JChatApi.currentIdentity(serverUrl, currentToken)
                lastCompletedStep = "current_identity_loaded"
                if (currentIdentity.sessionDeviceId != deviceId) {
                    val binding = JChatApi.requestSessionDeviceBinding(
                        serverUrl,
                        currentToken,
                        deviceId
                    )
                    lastCompletedStep = "session_binding_challenge_received"
                    check(binding.userId == account.userId &&
                        binding.identityId == currentIdentity.identityId &&
                        binding.identityRef == identityRef &&
                        binding.deviceId == deviceId &&
                        binding.expiresAt > Instant.now().epochSecond) {
                        "El servidor devolvió un desafío de sesión inválido."
                    }
                    val identitySignature = IdentityKeyService.sign(
                        identityKey.privateSeed,
                        IdentityProtocol.identitySessionBindingMessage(binding)
                    )
                    val deviceSignature = IdentityKeyService.sign(
                        deviceKey.privateSeed,
                        IdentityProtocol.deviceSessionBindingMessage(binding)
                    )
                    currentToken = JChatApi.confirmSessionDeviceBinding(
                        serverUrl,
                        currentToken,
                        binding,
                        identitySignature,
                        deviceSignature
                    )
                    sessionToken = currentToken
                    onSessionTokenUpdated(currentToken)
                    lastCompletedStep = "session_bound_to_device"
                }

                val challenge = JChatApi.requestRecoveryKeyChallenge(
                    serverUrl,
                    currentToken,
                    material.publicKey
                )
                lastCompletedStep = "recovery_registration_challenge_received"
                check(challenge.identityRef == identityRef &&
                    challenge.identityId == identityStatus?.identityId &&
                    challenge.userId == account.userId &&
                    challenge.deviceId == deviceId &&
                    challenge.operation == "REGISTER_RECOVERY_KEY" &&
                    challenge.expiresAt > Instant.now().epochSecond &&
                    challenge.recoveryKeyId == material.keyId &&
                    challenge.recoveryPublicKey == IdentityProtocol.encode(material.publicKey)) {
                    "El servidor devolvió un desafío vinculado a otra clave."
                }
                lastCompletedStep = "recovery_registration_challenge_validated"
                val identitySignature = IdentityKeyService.sign(
                    identityKey.privateSeed,
                    IdentityProtocol.recoveryAuthorizationMessage(challenge)
                )
                val deviceSignature = IdentityKeyService.sign(
                    deviceKey.privateSeed,
                    IdentityProtocol.recoveryDeviceMessage(challenge)
                )
                val recoverySignature = withContext(Dispatchers.Default) {
                    RecoveryCodeService.signRecoveryProof(
                        suppliedCode,
                        identityRef,
                        IdentityProtocol.recoveryProofMessage(challenge)
                    )
                }
                lastCompletedStep = "recovery_key_proof_signed"
                val result = JChatApi.confirmRecoveryKey(
                    serverUrl,
                    currentToken,
                    challenge.challengeId,
                    challenge.nonce,
                    identitySignature,
                    deviceSignature,
                    recoverySignature
                )
                lastCompletedStep = "backend_confirmation_received"
                check(result.configured && result.status == "ACTIVE") {
                    "El servidor no confirmó el registro de la Recovery Key."
                }
                lastCompletedStep = "backend_confirmation_validated"
                recoveryStatus = result
                localRecoveryStatus = "REGISTERED"
                store.saveRecoveryState(
                    serverUrl,
                    account.userId,
                    identityRef,
                    "REGISTERED",
                    result.keyId,
                    result.protocolVersion,
                    result.registeredAt?.let { Instant.parse(it).toEpochMilli() }
                )
                lastCompletedStep = "local_recovery_state_saved"
                recoveryMaterial = null
                recoveryVerificationCode = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                refresh(sessionToken)
                reportFailure(failure, "Registrar Recovery Key", lastCompletedStep)
            } finally {
                identityKey?.close()
                deviceKey?.close()
                suppliedCode.fill('\u0000')
                working = false
            }
        }
    }

    fun revokeRecoveryKey() {
        val identityRef = identityStatus?.identityRef ?: return
        if (working) return
        working = true
        error = null
        errorDiagnostic = null
        scope.launch {
            var identityKey: StoredIdentityKey? = null
            var deviceKey: StoredDeviceKey? = null
            try {
                identityKey = store.identityKey(identityRef)
                    ?: throw IllegalStateException("No se encontró la clave privada local de identidad.")
                deviceKey = store.activeDeviceKey(serverUrl, account.userId, identityRef)
                    ?: throw IllegalStateException("No se encontró la clave privada local del dispositivo.")
                val deviceId = deviceKey.deviceId
                    ?: throw IllegalStateException("El dispositivo local no está vinculado al servidor.")
                var currentToken = sessionToken
                val currentIdentity = JChatApi.currentIdentity(serverUrl, currentToken)
                if (currentIdentity.sessionDeviceId != deviceId) {
                    val binding = JChatApi.requestSessionDeviceBinding(serverUrl, currentToken, deviceId)
                    check(binding.userId == account.userId &&
                        binding.identityId == currentIdentity.identityId &&
                        binding.identityRef == identityRef &&
                        binding.deviceId == deviceId &&
                        binding.expiresAt > Instant.now().epochSecond) {
                        "El servidor devolvió un desafío de sesión inválido."
                    }
                    val identityBindingSignature = IdentityKeyService.sign(
                        identityKey.privateSeed,
                        IdentityProtocol.identitySessionBindingMessage(binding)
                    )
                    val deviceBindingSignature = IdentityKeyService.sign(
                        deviceKey.privateSeed,
                        IdentityProtocol.deviceSessionBindingMessage(binding)
                    )
                    currentToken = JChatApi.confirmSessionDeviceBinding(
                        serverUrl,
                        currentToken,
                        binding,
                        identityBindingSignature,
                        deviceBindingSignature
                    )
                    sessionToken = currentToken
                    onSessionTokenUpdated(currentToken)
                }
                val challenge = JChatApi.requestRecoveryKeyRevocation(serverUrl, currentToken)
                check(challenge.identityRef == identityRef &&
                    challenge.identityId == identityStatus?.identityId &&
                    challenge.userId == account.userId &&
                    challenge.deviceId == deviceId &&
                    challenge.operation == "REVOKE_RECOVERY_KEY" &&
                    challenge.expiresAt > Instant.now().epochSecond &&
                    challenge.recoveryKeyId == recoveryStatus?.keyId) {
                    "El servidor devolvió un desafío de revocación inválido."
                }
                val identitySignature = IdentityKeyService.sign(
                    identityKey.privateSeed,
                    IdentityProtocol.recoveryAuthorizationMessage(challenge)
                )
                val deviceSignature = IdentityKeyService.sign(
                    deviceKey.privateSeed,
                    IdentityProtocol.recoveryDeviceMessage(challenge)
                )
                val result = JChatApi.revokeRecoveryKey(
                    serverUrl,
                    currentToken,
                    challenge,
                    identitySignature,
                    deviceSignature
                )
                check(result.status == "REVOKED") {
                    "El servidor no confirmó la revocación de la Recovery Key."
                }
                recoveryStatus = result
                localRecoveryStatus = "REVOKED"
                store.saveRecoveryState(
                    serverUrl,
                    account.userId,
                    identityRef,
                    "REVOKED",
                    result.keyId,
                    result.protocolVersion,
                    result.registeredAt?.let { Instant.parse(it).toEpochMilli() }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                refresh(sessionToken)
                reportFailure(failure, "Revocar Recovery Key")
            } finally {
                identityKey?.close()
                deviceKey?.close()
                working = false
            }
        }
    }

    LaunchedEffect(
        autoSetupOnEnter,
        loading,
        statusUnavailable,
        working,
        identityStatus,
        recoveryStatus,
        hasLocalIdentityKey,
        hasActiveLocalDevice,
        recoveryMaterial
    ) {
        if (!autoSetupOnEnter || loading || statusUnavailable || working || recoveryMaterial != null) {
            return@LaunchedEffect
        }
        if (identityStatus?.configured != true && !automaticIdentityCreationStarted) {
            automaticIdentityCreationStarted = true
            createIdentity()
        } else if (
            identityStatus?.configured == true &&
            recoveryStatus?.status != "ACTIVE" &&
            hasLocalIdentityKey &&
            hasActiveLocalDevice &&
            !automaticRecoveryGenerationStarted
        ) {
            automaticRecoveryGenerationStarted = true
            prepareRecoveryCode()
        }
    }

    val automaticSetupBlocking = autoSetupOnEnter &&
        !statusUnavailable &&
        recoveryStatus?.status != "ACTIVE" &&
        (loading || working || (hasLocalIdentityKey && hasActiveLocalDevice))
    BackHandler(enabled = automaticSetupBlocking) {}

    val identity = identityStatus
    val localStatus = localRecoveryStatus

    Column(Modifier.fillMaxSize()) {
        ScreenTitle(
            "Identidad y recuperación",
            "Claves criptográficas de esta cuenta",
            trailing = if (automaticSetupBlocking) null else ({
                TextButton(onClick = onBack) {
                    MaterialSymbol("arrow_back")
                    Text(" Volver")
                }
            })
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (loading) {
                CircularProgressIndicator()
            } else if (statusUnavailable) {
                statusCard("Estado no disponible", "No se pudo verificar el estado actual con el servidor.")
                TextButton(onClick = { scope.launch { refresh(sessionToken) } }) {
                    Text("Reintentar")
                }
            } else if (identity?.configured != true) {
                statusCard("Identidad sin configurar", "La identidad aún no está vinculada a esta cuenta.")
                Button(
                    onClick = ::createIdentity,
                    enabled = !working,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (working) CircularProgressIndicator()
                    else Text("Crear identidad segura")
                }
            } else {
                statusCard(
                    "Identidad activa",
                    identity.identityRef.orEmpty()
                )
                val recoveryLabel = when (recoveryStatus?.status) {
                    "ACTIVE" -> "Recuperación configurada"
                    "REVOKED" -> "Clave revocada"
                    else -> when (localStatus) {
                        "PENDING" -> "Registro pendiente"
                        "ERROR" -> "Error de verificación"
                        else -> "Recuperación sin configurar"
                    }
                }
                statusCard(
                    recoveryLabel,
                    recoveryStatus?.keyId ?: "Recovery Key Ed25519 · protocolo 1"
                )

                if (!hasActiveLocalDevice) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = .35f)
                        )
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Este dispositivo no tiene claves locales para esta identidad.",
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Genera una clave nueva de dispositivo y apruébala desde otro dispositivo autorizado.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = ::requestNewDeviceAuthorization,
                                enabled = !working,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Autorizar este dispositivo")
                            }
                            TextButton(
                                onClick = ::checkNewDeviceAuthorization,
                                enabled = !working
                            ) {
                                Text("Comprobar aprobación")
                            }
                        }
                    }
                }

                deviceAuthorizationNotice?.let { notice ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .45f)
                        )
                    ) {
                        Text(
                            notice,
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                if (pendingDeviceAuthorizations.isNotEmpty()) {
                    Text(
                        "Solicitudes pendientes de autorización",
                        fontWeight = FontWeight.SemiBold
                    )
                    pendingDeviceAuthorizations.forEach { request ->
                        Card {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(request.deviceName.ifBlank { "Dispositivo Android" })
                                Text(
                                    request.deviceType,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = { approveDeviceAuthorization(request) },
                                    enabled = !working
                                ) {
                                    Text("Aprobar dispositivo")
                                }
                            }
                        }
                    }
                }

                if (recoveryStatus?.status == "ACTIVE") {
                    Text(
                        "La Recovery Key está registrada y su posesión fue confirmada por el servidor.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = ::revokeRecoveryKey, enabled = !working) {
                        Text("Revocar Recovery Key")
                    }
                } else if (!hasLocalIdentityKey) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = .35f)
                        )
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "La clave privada local de identidad no está disponible.",
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "La Recovery Key no puede reconstruir esta clave. Restaura los " +
                                    "datos de la aplicación desde el dispositivo que creó la identidad " +
                                    "o autoriza este dispositivo desde otro dispositivo autorizado.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (recoveryMaterial == null) {
                    if (localStatus == "PENDING") {
                        Text(
                            "La clave secreta no se guarda en la app. Si descartaste el diálogo, genera una clave de recuperación nueva.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = ::prepareRecoveryCode,
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (working) CircularProgressIndicator()
                        else Text("Generar clave de recuperación")
                    }
                }
            }
            error?.let { message ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                    )
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                message,
                                modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.error
                            )
                            errorDiagnostic?.let { diagnostic ->
                                IconButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(diagnostic))
                                        diagnosticCopied = true
                                    },
                                    modifier = Modifier.semantics {
                                        contentDescription = if (diagnosticCopied) {
                                            "Diagnóstico del error copiado"
                                        } else {
                                            "Copiar diagnóstico del error"
                                        }
                                    }
                                ) {
                                    MaterialSymbol(
                                        if (diagnosticCopied) "check" else "content_copy",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                        if (diagnosticCopied) {
                            Text(
                                "Diagnóstico copiado",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        if (recoveryMaterial != null) {
            AlertDialog(
                onDismissRequest = {
                    if (!autoSetupOnEnter) {
                        recoveryVerificationCode = ""
                        recoveryMaterial = null
                    }
                },
                title = { Text("Guarda tu clave de recuperación") },
                text = {
                    Column(
                        Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "Copia o guarda el archivo con la clave completa. Respeta el prefijo JCR1 y el orden de los grupos. " +
                                "Copiarla la deja en el portapapeles; el archivo no está cifrado. No se envía al servidor."
                        )
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            )
                        ) {
                            Text(
                                recoveryCode,
                                Modifier.fillMaxWidth().padding(12.dp),
                                style = MaterialTheme.typography.bodyLarge,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TextButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(recoveryCode))
                                    recoveryCodeCopied = true
                                    recoveryFileNotice = null
                                }
                            ) {
                                Text(if (recoveryCodeCopied) "Clave copiada" else "Copiar clave")
                            }
                            TextButton(
                                onClick = {
                                    pendingRecoveryCodeExport = recoveryCode
                                    recoveryCodeFilePicker.launch("jchat-recovery-key.jchat")
                                }
                            ) {
                                Text("Guardar archivo")
                            }
                        }
                        recoveryFileNotice?.let { notice ->
                            Text(notice, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            "Guarda la clave completa fuera de este dispositivo. Para verificarla, pega la clave que guardaste o importa el archivo .jchat.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Verifica tu clave",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        OutlinedTextField(
                            value = recoveryVerificationCode,
                            onValueChange = { value ->
                                recoveryVerificationCode = value.take(256)
                                recoveryFileNotice = null
                                error = null
                                errorDiagnostic = null
                            },
                            label = { Text("Pegar clave completa") },
                            minLines = 2,
                            maxLines = 3,
                            enabled = !working,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Ascii
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = {
                                    val pastedCode = clipboardManager.getText()?.text
                                    if (pastedCode.isNullOrBlank()) {
                                        recoveryFileNotice =
                                            "El portapapeles no contiene una clave de recuperación."
                                    } else {
                                        recoveryVerificationCode = pastedCode.take(256)
                                        recoveryFileNotice = null
                                        error = null
                                        errorDiagnostic = null
                                    }
                                },
                                enabled = !working
                            ) {
                                Text("Pegar clave")
                            }
                            TextButton(
                                onClick = { recoveryCodeImportPicker.launch(arrayOf("*/*")) },
                                enabled = !working
                            ) {
                                Text("Importar archivo")
                            }
                        }
                        Text(
                            "El archivo contiene únicamente la clave JCR1 y su versión de formato. La validación y la derivación de la clave pública se realizan en este dispositivo; la clave secreta no se envía al servidor.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        error?.let { message ->
                            Text(message, color = MaterialTheme.colorScheme.error)
                            errorDiagnostic?.let { diagnostic ->
                                TextButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(diagnostic))
                                        diagnosticCopied = true
                                    }
                                ) {
                                    Text(if (diagnosticCopied) "Diagnóstico copiado" else "Copiar diagnóstico")
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { registerRecoveryKey(recoveryVerificationCode) },
                        enabled = !working && recoveryVerificationCode.isNotBlank()
                    ) {
                        if (working) CircularProgressIndicator()
                        else Text("Verificar clave")
                    }
                },
                dismissButton = if (autoSetupOnEnter) {
                    null
                } else {
                    {
                        TextButton(
                            onClick = {
                                recoveryVerificationCode = ""
                                recoveryMaterial = null
                            },
                            enabled = !working
                        ) {
                            Text("Descartar clave")
                        }
                    }
                }
            )
        }
    }
}

internal fun buildIdentityErrorDiagnostic(
    serverUrl: String,
    operation: String,
    failure: Exception,
    lastCompletedStep: String? = null
): String {
    val apiFailure = failure as? JChatApiException
    return buildString {
        appendLine("captured_at_utc=${Instant.now()}")
        appendLine("server_origin=${redactDiagnostic(serverUrl)}")
        appendLine("operation=${apiFailure?.let { "${it.method} ${it.path}" } ?: operation}")
        if (apiFailure != null) appendLine("operation_label=${redactDiagnostic(operation)}")
        lastCompletedStep?.let { appendLine("last_completed_step=$it") }
        appendLine("exception_class=${failure.javaClass.name}")
        appendLine("exception_message=${redactDiagnostic(failure.message.orEmpty())}")
        if (apiFailure != null) {
            appendLine("http_status=${apiFailure.statusCode}")
            append("response_body=${redactDiagnostic(apiFailure.responseBody.take(4_096))}")
        }
    }
}

internal fun buildSessionErrorDiagnostic(
    serverUrl: String,
    operation: String,
    reason: String,
    failure: Exception? = null,
    serverResponse: String? = null,
    nextAction: String
): String {
    val apiFailure = failure as? JChatApiException
    return buildString {
        appendLine("captured_at_utc=${Instant.now()}")
        appendLine("server_origin=${redactDiagnostic(serverUrl)}")
        appendLine("operation=${apiFailure?.let { "${it.method} ${it.path}" } ?: operation}")
        if (apiFailure != null) appendLine("operation_label=${redactDiagnostic(operation)}")
        appendLine("reason=${redactDiagnostic(reason)}")
        appendLine("next_action=${redactDiagnostic(nextAction)}")
        failure?.let {
            appendLine("exception_class=${it.javaClass.name}")
            appendLine("exception_message=${redactDiagnostic(it.message.orEmpty().take(1_200))}")
            it.cause?.let { cause ->
                appendLine("cause_class=${cause.javaClass.name}")
                appendLine("cause_message=${redactDiagnostic(cause.message.orEmpty().take(1_200))}")
            }
            appendLine("stack_trace=${redactDiagnostic(it.stackTraceToString().take(6_000))}")
        }
        if (apiFailure != null) {
            appendLine("http_status=${apiFailure.statusCode}")
            apiFailure.responseContentType?.let {
                appendLine("response_content_type=${redactDiagnostic(it)}")
            }
            appendLine("response_body=${redactDiagnostic(apiFailure.responseBody.take(4_096))}")
        }
        serverResponse?.let { appendLine("server_response=${redactDiagnostic(it)}") }
    }
}

@Composable
private fun statusCard(title: String, description: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
