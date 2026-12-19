package com.example.jchat.features.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.core.ui.ScreenTitle
import com.example.jchat.data.auth.IdentityKeyMaterial
import com.example.jchat.data.auth.IdentityKeyService
import com.example.jchat.data.auth.IdentityProtocol
import com.example.jchat.data.auth.PendingDeviceAuthorization
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.JChatApiException
import com.example.jchat.data.auth.RecoveryPhraseMaterial
import com.example.jchat.data.auth.RecoveryPhraseService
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
import java.security.SecureRandom
import java.time.Instant

@Composable
fun IdentitySecurityScreen(
    serverUrl: String,
    account: SavedAccount,
    initialToken: String,
    store: SqlCipherChatStore,
    onSessionTokenUpdated: (String) -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var sessionToken by remember(initialToken) { mutableStateOf(initialToken) }
    var identityStatus by remember { mutableStateOf<RemoteIdentityStatus?>(null) }
    var recoveryStatus by remember { mutableStateOf<RemoteRecoveryKeyStatus?>(null) }
    var localRecoveryStatus by remember { mutableStateOf<String?>(null) }
    var recoveryMaterial by remember { mutableStateOf<RecoveryPhraseMaterial?>(null) }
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
    var confirmationWords by remember(recoveryMaterial) { mutableStateOf(List(3) { "" }) }
    val confirmationError = "Las palabras de confirmación no coinciden con la frase mostrada."

    val confirmationPositions = remember(recoveryMaterial) {
        if (recoveryMaterial == null) emptyList()
        else buildSet {
            val random = SecureRandom()
            while (size < 3) add(random.nextInt(24))
        }.sorted()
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

    fun prepareRecoveryPhrase() {
        val identityRef = identityStatus?.identityRef ?: return
        if (working || recoveryMaterial != null) return
        working = true
        error = null
        errorDiagnostic = null
        scope.launch {
            try {
                val material = withContext(Dispatchers.Default) {
                    RecoveryPhraseService.generate(identityRef)
                }
                recoveryMaterial = material
                localRecoveryStatus = "PENDING"
                store.saveRecoveryState(
                    serverUrl,
                    account.userId,
                    identityRef,
                    "PENDING",
                    material.keyId,
                    RecoveryPhraseService.PROTOCOL_VERSION,
                    null
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                reportFailure(failure, "Generar frase de recuperación")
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
    fun registerRecoveryKey() {
        val material = recoveryMaterial ?: return
        val identityRef = identityStatus?.identityRef ?: return
        if (working) return
        val mismatchedPositions = recoveryConfirmationMismatchPositions(
            material.words,
            confirmationPositions,
            confirmationWords
        )
        if (mismatchedPositions.isNotEmpty()) {
            error = confirmationError
            errorDiagnostic = buildRecoveryConfirmationDiagnostic(
                confirmationPositions,
                confirmationWords,
                mismatchedPositions
            )
            diagnosticCopied = false
            return
        }

        working = true
        error = null
        errorDiagnostic = null
        scope.launch {
            var identityKey: StoredIdentityKey? = null
            var deviceKey: StoredDeviceKey? = null
            var lastCompletedStep = "confirmation_words_validated"
            try {
                identityKey = store.identityKey(identityRef)
                    ?: throw IllegalStateException(
                        "No se encontró la clave privada local de identidad. " +
                            "La frase de recuperación no puede reconstruirla; restaura los datos " +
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
                    RecoveryPhraseService.signRecoveryProof(
                        material.words,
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
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                refresh(sessionToken)
                reportFailure(failure, "Registrar Recovery Key", lastCompletedStep)
            } finally {
                identityKey?.close()
                deviceKey?.close()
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

    val phraseWords = remember(recoveryMaterial) {
        recoveryMaterial?.let { String(it.words).split(' ') }.orEmpty()
    }
    val identity = identityStatus
    val localStatus = localRecoveryStatus

    Column(Modifier.fillMaxSize()) {
        ScreenTitle(
            "Identidad y recuperación",
            "Claves criptográficas de esta cuenta",
            trailing = {
                TextButton(onClick = onBack) {
                    MaterialSymbol("arrow_back")
                    Text(" Volver")
                }
            }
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
                                "La frase de recuperación no puede reconstruir esta clave. Restaura los " +
                                    "datos de la aplicación desde el dispositivo que creó la identidad " +
                                    "o autoriza este dispositivo desde otro dispositivo autorizado.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (recoveryMaterial == null) {
                    if (localStatus == "PENDING") {
                        Text(
                            "La frase nunca se guarda en el dispositivo. Para continuar después de cerrar esta pantalla, " +
                                "vuelve a iniciar el registro con una frase nueva.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = ::prepareRecoveryPhrase,
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (working) CircularProgressIndicator()
                        else Text("Generar frase de recuperación")
                    }
                } else {
                    Text(
                        "Guarda estas 24 palabras fuera de este dispositivo. No se envían al servidor ni se guardan en la aplicación.",
                        fontWeight = FontWeight.SemiBold
                    )
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            phraseWords.forEachIndexed { index, word ->
                                Text("${index + 1}. $word", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    Text(
                        "Confirma tres palabras para verificar que guardaste la frase.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    confirmationPositions.forEachIndexed { fieldIndex, wordIndex ->
                        OutlinedTextField(
                            value = confirmationWords[fieldIndex],
                            onValueChange = { value ->
                                confirmationWords = confirmationWords.toMutableList().also {
                                    it[fieldIndex] = value.take(24)
                                }
                                if (error == confirmationError) {
                                    error = null
                                    errorDiagnostic = null
                                    diagnosticCopied = false
                                }
                            },
                            label = { Text("Palabra ${wordIndex + 1}") },
                            singleLine = true,
                            enabled = !working,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(
                        onClick = ::registerRecoveryKey,
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (working) CircularProgressIndicator()
                        else Text("Registrar Recovery Key")
                    }
                    TextButton(
                        onClick = { recoveryMaterial = null },
                        enabled = !working
                    ) {
                        Text("Descartar frase")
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
    }
}

internal fun recoveryPhraseWord(words: CharArray, targetWordIndex: Int): String? {
    if (targetWordIndex < 0) return null
    var wordIndex = 0
    var wordStart = 0
    for (characterIndex in 0..words.size) {
        if (characterIndex != words.size && words[characterIndex] != ' ') continue
        if (wordIndex == targetWordIndex) {
            return if (characterIndex > wordStart) {
                String(words, wordStart, characterIndex - wordStart)
            } else {
                null
            }

        }
        wordIndex++
        wordStart = characterIndex + 1
    }
    return null
}

internal fun normalizeRecoveryConfirmation(value: String): String =
    value.trim()
        .replace(Regex("^\\s*[0-9]+\\s*[.:)]\\s*"), "")
        .trim()

internal fun recoveryConfirmationMismatchPositions(
    words: CharArray,
    positions: List<Int>,
    confirmations: List<String>
): List<Int> {
    if (positions.size != 3 || confirmations.size != positions.size) {
        return listOf(0)
    }

    return positions.mapIndexedNotNull { fieldIndex, wordIndex ->
        val expectedWord = recoveryPhraseWord(words, wordIndex)
        val enteredWord = normalizeRecoveryConfirmation(confirmations[fieldIndex])
        if (expectedWord == null ||
            enteredWord.isEmpty() ||
            !enteredWord.equals(expectedWord, ignoreCase = true)
        ) {
            wordIndex + 1
        } else {
            null
        }
    }
}

internal fun buildRecoveryConfirmationDiagnostic(
    positions: List<Int>,
    confirmations: List<String>,
    mismatchedPositions: List<Int>
): String = buildString {
    appendLine("reason=confirmation_words_mismatch")
    appendLine("requested_positions=${positions.joinToString(",") { (it + 1).toString() }}")
    appendLine("mismatched_positions=${mismatchedPositions.joinToString(",")}")
    append("empty_fields=${confirmations.count(String::isBlank)}")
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
