package com.example.jchat.core.navigation

import androidx.compose.foundation.isSystemInDarkTheme
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.LocalActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.jchat.JChatApplication
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.jchat.data.auth.JChatApi
import com.example.jchat.data.auth.JChatApiException
import com.example.jchat.data.auth.AccountProfile
import com.example.jchat.data.auth.SavedAccount
import com.example.jchat.data.auth.SecureTokenStore
import com.example.jchat.data.auth.ServerConfigStore
import com.example.jchat.data.realtime.RealtimePresenceStatus
import com.example.jchat.data.call.CallManager
import com.example.jchat.data.call.CallUiStatus
import com.example.jchat.data.call.JChatCallForegroundService
import com.example.jchat.data.media.LocalProfilePhotoStore
import com.example.jchat.data.media.PrivateMediaFileManager
import com.example.jchat.data.settings.ThemeModeStore
import com.example.jchat.data.settings.DevelopmentModeSettings
import com.example.jchat.data.settings.DevelopmentModeStore
import com.example.jchat.data.push.PushTokenRegistrar
import com.example.jchat.data.realtime.JChatRealtimeService
import com.example.jchat.features.CallsScreen
import com.example.jchat.features.ChatsScreen
import com.example.jchat.features.CallScreen
import com.example.jchat.MainActivity
import com.example.jchat.PendingEmailVerificationLink
import com.example.jchat.features.ContactsScreen
import com.example.jchat.features.DetailScreen
import com.example.jchat.features.DevelopmentModeScreen
import com.example.jchat.features.MyProfileScreen
import com.example.jchat.features.SettingsScreen
import com.example.jchat.features.update.UpdateCenterScreen
import com.example.jchat.features.auth.LinkedDevicesScreen
import com.example.jchat.features.auth.AccountsScreen
import com.example.jchat.features.auth.IdentitySecurityScreen
import com.example.jchat.features.auth.MobileAccountScreen
import com.example.jchat.features.auth.EmailVerificationScreen
import com.example.jchat.features.auth.ServerConnectionState
import com.example.jchat.features.auth.ServerIdentifiers
import com.example.jchat.features.auth.ServerSettingsScreen
import com.example.jchat.features.auth.buildSessionErrorDiagnostic
import com.example.jchat.features.conversation.ConversationScreen
import com.example.jchat.features.conversation.ConversationInfoScreen
import com.example.jchat.features.conversation.ConversationMediaScreen
import com.example.jchat.features.conversation.ConversationStorageScreen
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "JChatApp"

private enum class AppGate {
    SERVER,
    LOGIN,
    AUTHENTICATED
}

private data class MainDestination(val route: String, val title: String, val icon: String)

private val destinations = listOf(
    MainDestination("chats", "Chats", "chat"),
    MainDestination("contacts", "Contactos", "contacts"),
    MainDestination("calls", "Llamadas", "call"),
    MainDestination("settings", "Ajustes", "settings")
)

@Composable
fun JChatApp(
    appViewModel: AppViewModel = viewModel(),
    pendingEmailVerification: PendingEmailVerificationLink? = null,
    onEmailVerificationConsumed: () -> Unit = {}
) {
    if (pendingEmailVerification != null) {
        EmailVerificationScreen(
            serverUrl = pendingEmailVerification.serverUrl,
            token = pendingEmailVerification.token,
            onDone = onEmailVerificationConsumed
        )
        return
    }

    val context = LocalContext.current
    val application = remember(context) {
        context.applicationContext as JChatApplication
    }
    val localChatStore = remember(application) { application.localChatStore }
    val localProfilePhotoStore = remember(context, localChatStore) {
        LocalProfilePhotoStore(context, localChatStore)
    }
    val mediaFileManager = remember(context) { PrivateMediaFileManager(context) }
    val tokenStore = remember(context) { SecureTokenStore(context) }
    val serverStore = remember(context) { ServerConfigStore(context) }
    val themeModeStore = remember(context) { ThemeModeStore(context) }
    val developmentModeStore = remember(context) { DevelopmentModeStore(context) }
    val realtimePresenceClient = application.realtimePresenceClient
    val scope = rememberCoroutineScope()
    val darkSetting by appViewModel.darkTheme.collectAsState()
    val themeMode = ThemeMode.fromDarkSetting(darkSetting)
    var developmentSettings by remember(developmentModeStore) {
        mutableStateOf(developmentModeStore.read())
    }
    var serverUrl by remember { mutableStateOf(serverStore.readUrl()) }
    var serverUrls by remember { mutableStateOf(serverStore.readUrls()) }
    var mobileToken by remember { mutableStateOf<String?>(null) }
    var accounts by remember { mutableStateOf<List<SavedAccount>>(emptyList()) }
    var activeAccountId by remember { mutableStateOf<String?>(null) }
    var addingAccount by remember { mutableStateOf(false) }
    var loginNotice by remember { mutableStateOf<String?>(null) }
    var loginDiagnostic by remember { mutableStateOf<String?>(null) }
    var gate by remember { mutableStateOf(AppGate.SERVER) }
    var connectionState by remember { mutableStateOf(ServerConnectionState.CHECKING) }
    var connectionMessage by remember { mutableStateOf<String?>(null) }
    var serverIdentifiers by remember { mutableStateOf<ServerIdentifiers?>(null) }
    var identifiersLoading by remember { mutableStateOf(false) }
    var identifiersError by remember { mutableStateOf<String?>(null) }
    val realtimeStatus by realtimePresenceClient.status.collectAsState()
    val currentAccounts by rememberUpdatedState(accounts)
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    LaunchedEffect(
        appViewModel,
        localChatStore,
        localProfilePhotoStore,
        mediaFileManager,
        activeAccountId
    ) {
        appViewModel.attachLocalStore(
            localChatStore,
            activeAccountId,
            localProfilePhotoStore,
            mediaFileManager,
            context
        )
    }

    LaunchedEffect(appViewModel, tokenStore, serverUrl) {
        appViewModel.profileNameUpdates.collect { update ->
            val savedAccount = currentAccounts.firstOrNull {
                it.serverUrl == serverUrl && it.userId == update.ownerUserId
            } ?: return@collect
            if (savedAccount.username == update.username) return@collect
            tokenStore.updateAccountProfile(
                serverUrl,
                AccountProfile(
                    userId = savedAccount.userId,
                    email = savedAccount.email,
                    username = update.username,
                    firstName = savedAccount.firstName,
                    lastName = savedAccount.lastName,
                    picture = savedAccount.picture
                )
            )
            accounts = tokenStore.accounts(serverUrl)
        }
    }

    LaunchedEffect(themeModeStore) {
        appViewModel.setDarkTheme(themeModeStore.read().darkSetting)
    }

    fun setThemeMode(mode: ThemeMode) {
        themeModeStore.save(mode)
        appViewModel.setDarkTheme(mode.darkSetting)
    }

    fun storeAccount(
        address: String,
        profile: AccountProfile,
        token: String,
        previousLegacyAccount: SavedAccount? = null
    ): SavedAccount {
        val hadAccount = tokenStore.accounts(address).isNotEmpty()
        val saved = tokenStore.saveAccount(address, profile, token)
        val identityRef = localChatStore.accountIdentityRef(address, profile.userId)
        localChatStore.saveAccount(
            address,
            profile.userId,
            profile.email,
            identityRef
        )
        if (previousLegacyAccount != null) {
            localChatStore.reassignConversations(
                address,
                previousLegacyAccount.id,
                saved.id
            )
            tokenStore.removeAccount(previousLegacyAccount)
        } else if (!hadAccount) {
            localChatStore.claimLegacyConversations(address, saved.id)
        }
        appViewModel.setActiveAccount(saved.id)
        return saved
    }

    suspend fun verifyServer(address: String) {
        connectionState = ServerConnectionState.CHECKING
        connectionMessage = null
        loginNotice = null
        loginDiagnostic = null
        val previousUrl = serverStore.readUrl()
        val requestedUrl = try {
            ServerConfigStore.normalizeServerUrl(address)
        } catch (exception: Exception) {
            connectionState = ServerConnectionState.UNAVAILABLE
            connectionMessage = exception.message ?: "La dirección del servidor no es válida."
            return
        }
        tokenStore.migrateLegacyToken(requestedUrl, serverStore.legacyUrl())
        val savedToken = tokenStore.readToken(requestedUrl)
        val savedAccount = tokenStore.activeAccount(requestedUrl)
        try {
            val detectedUrl = JChatApi.detectServerUrl(requestedUrl)
            val accountIdMigrations =
                if (previousUrl != detectedUrl) {
                    tokenStore.migrateServer(previousUrl, detectedUrl)
                } else {
                    emptyMap()
                }
            if (previousUrl != detectedUrl) {
                withContext(Dispatchers.IO) {
                    localChatStore.migrateServerOrigin(
                        previousUrl,
                        detectedUrl,
                        accountIdMigrations
                    )
                }
            }
            serverUrl = serverStore.saveUrl(detectedUrl)
            serverUrls = serverStore.readUrls()
            connectionState = ServerConnectionState.CONNECTED
            connectionMessage = serverUrl

            tokenStore.migrateLegacyToken(detectedUrl, serverStore.legacyUrl())
            var detectedAccount = tokenStore.activeAccount(detectedUrl)
            var detectedToken = detectedAccount?.let(tokenStore::readToken)
                ?: tokenStore.readToken(detectedUrl)
            if (!detectedToken.isNullOrBlank()) {
                val profile = JChatApi.currentAccount(detectedUrl, detectedToken)
                if (profile != null) {
                    if (detectedAccount == null || detectedAccount.userId == "legacy") {
                        detectedAccount = storeAccount(
                            detectedUrl,
                            profile,
                            detectedToken,
                            detectedAccount?.takeIf { it.userId == "legacy" }
                        )
                    } else if (detectedAccount.userId != profile.userId) {
                        tokenStore.clearToken(detectedAccount)
                        tokenStore.clear(detectedUrl)
                        detectedToken = null
                        loginNotice = "La sesión guardada pertenece a otra cuenta. Inicia sesión de nuevo."
                        loginDiagnostic = buildSessionErrorDiagnostic(
                            serverUrl = detectedUrl,
                            operation = "GET /bak/api/mobile/auth/check",
                            reason = "saved_session_account_mismatch",
                            serverResponse = "authenticated=true, saved_account_matches=false",
                            nextAction = "cleared_saved_token_and_returned_to_login"
                        )
                    } else {
                        detectedAccount = tokenStore.updateAccountProfile(detectedUrl, profile)
                            ?: detectedAccount
                    }
                } else {
                    tokenStore.clear(detectedUrl)
                    if (detectedAccount?.userId == "legacy") {
                        tokenStore.removeAccount(detectedAccount)
                        detectedAccount = null
                    } else if (detectedAccount != null) {
                        tokenStore.clearToken(detectedAccount)
                    }
                    detectedToken = null
                    loginNotice = "La sesión guardada ya no es válida. Inicia sesión de nuevo."
                    loginDiagnostic = buildSessionErrorDiagnostic(
                        serverUrl = detectedUrl,
                        operation = "GET /bak/api/mobile/auth/check",
                        reason = "saved_session_not_authenticated",
                        serverResponse = "authenticated=false",
                        nextAction = "cleared_saved_token_and_returned_to_login"
                    )
                }
                detectedToken = if (detectedAccount != null) {
                    tokenStore.readToken(detectedAccount)
                } else {
                    tokenStore.readToken(detectedUrl)
                }
            }
            accounts = tokenStore.accounts(detectedUrl)
            activeAccountId = detectedAccount?.id
            detectedAccount?.let { appViewModel.setActiveAccount(it.id) }
            if (!detectedToken.isNullOrBlank()) {
                mobileToken = detectedToken
                gate = AppGate.AUTHENTICATED
            } else {
                mobileToken = null
                gate = AppGate.LOGIN
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            connectionState = ServerConnectionState.UNAVAILABLE
            serverUrl = serverStore.saveUrl(requestedUrl)
            serverUrls = serverStore.readUrls()
            var offlineAccount = savedAccount
            val offlineToken = savedAccount?.let(tokenStore::readToken) ?: savedToken
            if (!offlineToken.isNullOrBlank() && offlineAccount == null) {
                offlineAccount = storeAccount(
                    requestedUrl,
                    AccountProfile("legacy", "", "", "", ""),
                    offlineToken
                )
            }
            accounts = tokenStore.accounts(requestedUrl)
            activeAccountId = offlineAccount?.id
            offlineAccount?.let { appViewModel.setActiveAccount(it.id) }
            mobileToken = offlineAccount?.let(tokenStore::readToken) ?: offlineToken
            connectionMessage = exception.message
                ?.lineSequence()
                ?.firstOrNull()
                ?.take(180)
                ?: "No se pudo verificar el servidor."
            gate = if (offlineToken.isNullOrBlank()) AppGate.SERVER else AppGate.AUTHENTICATED
        }
    }

    suspend fun refreshServerIdentifiers() {
        val sessionToken = mobileToken?.takeIf(String::isNotBlank)
        if (gate != AppGate.AUTHENTICATED || sessionToken == null) {
            serverIdentifiers = null
            identifiersError = null
            identifiersLoading = false
            return
        }

        identifiersLoading = true
        identifiersError = null
        try {
            val identity = JChatApi.currentIdentity(serverUrl, sessionToken)
            val localIdentityKeyId = identity.identityRef?.let { identityRef ->
                withContext(Dispatchers.IO) {
                    localChatStore.identityKeyId(identityRef)
                }
            }
            val serverId = try {
                JChatApi.serverId(serverUrl, sessionToken)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                identifiersError = (exception as? JChatApiException)?.let {
                    "HTTP ${it.statusCode} ${it.method} ${it.path}: ${it.message}"
                } ?: exception.message
                    ?.lineSequence()
                    ?.firstOrNull()
                    ?.take(180)
                    ?: "No se pudo consultar server_id."
                null
            }
            serverIdentifiers = ServerIdentifiers(
                serverId = serverId,
                userId = identity.userId,
                sessionId = identity.sessionId,
                identityConfigured = identity.configured,
                identityId = identity.identityId,
                identityRef = identity.identityRef,
                deviceId = identity.sessionDeviceId,
                identityKeyId = localIdentityKeyId
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            val apiException = exception as? JChatApiException
            if (apiException?.statusCode == 401 && mobileToken != sessionToken) {
                return
            }
            serverIdentifiers = null
            if (apiException?.statusCode == 401) {
                val activeAccount = accounts.firstOrNull { it.id == activeAccountId }
                if (activeAccount != null) {
                    tokenStore.clearToken(activeAccount)
                } else {
                    tokenStore.clear(serverUrl)
                }
                loginDiagnostic = buildSessionErrorDiagnostic(
                    serverUrl = serverUrl,
                    operation = "Consultar identidad para restaurar la sesión",
                    reason = "server_rejected_active_session",
                    failure = exception,
                    nextAction = "cleared_saved_token_and_returned_to_login"
                )
                mobileToken = null
                gate = AppGate.LOGIN
                loginNotice = "El servidor rechazó la sesión. Inicia sesión de nuevo."
                identifiersError = null
            } else {
                identifiersError = apiException?.let {
                    "HTTP ${it.statusCode} ${it.method} ${it.path}: ${it.message}"
                } ?: exception.message
                    ?.lineSequence()
                    ?.firstOrNull()
                    ?.take(180)
                    ?: "No se pudieron consultar los identificadores."
            }
        } finally {
            identifiersLoading = false
        }
    }

    LaunchedEffect(Unit) {
        verifyServer(serverUrl)
    }

    LaunchedEffect(gate, serverUrl, mobileToken, activeAccountId) {
        if (gate == AppGate.AUTHENTICATED) {
            refreshServerIdentifiers()
        } else {
            serverIdentifiers = null
            identifiersError = null
        }
    }

    DisposableEffect(application, appViewModel, gate) {
        val registration = if (gate == AppGate.AUTHENTICATED) {
            application.registerRealtimeCallbacks(
                onEvent = appViewModel::onRealtimeEvent,
                onConnected = appViewModel::onRealtimeConnected,
                bindSession = appViewModel::bindRealtimeSession
            )
        } else {
            null
        }
        onDispose { registration?.let(application::releaseRealtimeCallbacks) }
    }

    LaunchedEffect(gate, serverUrl, activeAccountId) {
        if (gate != AppGate.AUTHENTICATED) return@LaunchedEffect
        PushTokenRegistrar.registerCurrent(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(gate, serverUrl, mobileToken, activeAccountId) {
        if (gate != AppGate.AUTHENTICATED) return@LaunchedEffect
        val sessionToken = mobileToken?.takeIf(String::isNotBlank) ?: return@LaunchedEffect
        val remoteUserId = accounts.firstOrNull { it.id == activeAccountId }?.userId
            ?: return@LaunchedEffect
        appViewModel.configureRealtime(
            serverUrl,
            sessionToken,
            realtimePresenceClient,
            remoteUserId,
            onSessionTokenUpdated = { updatedToken ->
                mobileToken = updatedToken
                accounts.firstOrNull { it.id == activeAccountId }
                    ?.let { tokenStore.writeToken(it, updatedToken) }
            }
        )
    }

    LaunchedEffect(gate, serverUrl, activeAccountId, mobileToken) {
        if (gate == AppGate.AUTHENTICATED) {
            JChatRealtimeService.start(context, serverUrl, activeAccountId)
        } else if (gate == AppGate.LOGIN) {
            JChatRealtimeService.stop(context)
        }
    }

    LaunchedEffect(gate, serverUrl) {
        if (gate != AppGate.AUTHENTICATED) return@LaunchedEffect
        while (true) {
            delay(10_000)
            val reachable = JChatApi.isServerReachable(serverUrl)
            connectionState = if (reachable) {
                connectionMessage = serverUrl
                ServerConnectionState.CONNECTED
            } else {
                connectionMessage = "El servidor no responde. Se mantienen los datos guardados localmente."
                ServerConnectionState.UNAVAILABLE
            }
        }
    }

    when (gate) {
        AppGate.SERVER -> ServerSettingsScreen(
            currentUrl = serverUrl,
            connectionState = connectionState,
            connectionMessage = connectionMessage,
            onConnect = { address -> scope.launch { verifyServer(address) } },
            nextThemeIcon = themeMode.nextIcon,
            onCycleTheme = { setThemeMode(themeMode.next()) },
            realtimeStatus = realtimeStatus
        )

        AppGate.LOGIN -> MobileAccountScreen(
            serverUrl = serverUrl,
            serverConnected = connectionState == ServerConnectionState.CONNECTED,
            loginNotice = loginNotice,
            loginDiagnostic = loginDiagnostic,
            onConfigureServer = {
                JChatRealtimeService.stop(context)
                gate = AppGate.SERVER
            },
            onCancel = if (addingAccount && !mobileToken.isNullOrBlank()) {
                { addingAccount = false; gate = AppGate.AUTHENTICATED }
            } else null,
            onLoggedIn = { session ->
                val saved = storeAccount(serverUrl, session.profile, session.token)
                accounts = tokenStore.accounts(serverUrl)
                activeAccountId = saved.id
                mobileToken = session.token
                loginNotice = null
                loginDiagnostic = null
                addingAccount = false
                gate = AppGate.AUTHENTICATED
            }
        )

        AppGate.AUTHENTICATED -> key(serverUrl, activeAccountId) {
            AuthenticatedJChatApp(
                appViewModel = appViewModel,
                serverUrl = serverUrl,
                serverUrls = serverUrls,
                developmentSettings = developmentSettings,
                onDevelopmentSettingsChange = { settings ->
                    developmentSettings = settings
                    developmentModeStore.save(settings)
                },
                token = mobileToken.orEmpty(),
                localChatStore = localChatStore,
                localProfilePhotoStore = localProfilePhotoStore,
                accounts = accounts,
                activeAccountId = activeAccountId,
                onSelectAccount = { account ->
                    val selectedToken = tokenStore.readToken(account)
                    if (selectedToken.isNullOrBlank()) {
                        addingAccount = true
                        gate = AppGate.LOGIN
                    } else {
                        tokenStore.selectAccount(serverUrl, account.id)
                        activeAccountId = account.id
                        mobileToken = selectedToken
                        appViewModel.setActiveAccount(account.id)
                    }
                },
                onAddAccount = {
                    addingAccount = true
                    gate = AppGate.LOGIN
                },
                onRemoveAccount = { account ->
                    val accountToken = tokenStore.readToken(account)
                    if (!accountToken.isNullOrBlank()) {
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                JChatApi.revokePushToken(serverUrl, accountToken)
                            }
                        }
                    }
                    tokenStore.removeAccount(account)
                    accounts = tokenStore.accounts(serverUrl)
                    if (account.id == activeAccountId) {
                        val next = accounts.firstOrNull {
                            !tokenStore.readToken(it).isNullOrBlank()
                        }
                        if (next == null) {
                            activeAccountId = null
                            mobileToken = null
                            gate = AppGate.LOGIN
                        } else {
                            val nextToken = tokenStore.readToken(next)
                            if (nextToken.isNullOrBlank()) {
                                activeAccountId = null
                                mobileToken = null
                                addingAccount = true
                                gate = AppGate.LOGIN
                            } else {
                                tokenStore.selectAccount(serverUrl, next.id)
                                activeAccountId = next.id
                                mobileToken = nextToken
                                appViewModel.setActiveAccount(next.id)
                            }
                        }
                    }
                },
                onSessionTokenUpdated = { updatedToken ->
                    mobileToken = updatedToken
                    val active = accounts.firstOrNull { it.id == activeAccountId }
                    if (active != null) tokenStore.writeToken(active, updatedToken)
                },
                onSaveUsername = { account, newUsername ->
                    val token = tokenStore.readToken(account)
                        ?: error("No hay una sesión activa para esta cuenta.")
                    val updatedProfile = JChatApi.updateUsername(
                        account.serverUrl,
                        token,
                        newUsername
                    )
                    tokenStore.updateAccountProfile(account.serverUrl, updatedProfile)
                        ?: error("No se pudo actualizar la cuenta guardada.")
                    accounts = tokenStore.accounts(account.serverUrl)
                    appViewModel.publishProfileUsername(newUsername)
                },
                connectionState = connectionState,
                connectionMessage = connectionMessage,
                realtimeStatus = realtimeStatus,
                serverIdentifiers = serverIdentifiers,
                identifiersLoading = identifiersLoading,
                identifiersError = identifiersError,
                onRefreshIdentifiers = {
                    scope.launch { refreshServerIdentifiers() }
                },
                nextThemeIcon = themeMode.nextIcon,
                onThemeChange = { selectedMode ->
                    setThemeMode(ThemeMode.fromDarkSetting(selectedMode))
                },
                onConnectServer = { address, onSameServer ->
                    scope.launch {
                        verifyServer(address)
                        onSameServer(gate == AppGate.AUTHENTICATED)
                    }
                }
            )
        }
    }
}

@Composable
private fun AuthenticatedJChatApp(
    appViewModel: AppViewModel,
    serverUrl: String,
    serverUrls: List<String>,
    developmentSettings: DevelopmentModeSettings,
    onDevelopmentSettingsChange: (DevelopmentModeSettings) -> Unit,
    token: String,
    localChatStore: com.example.jchat.data.local.SqlCipherChatStore,
    localProfilePhotoStore: LocalProfilePhotoStore,
    accounts: List<SavedAccount>,
    activeAccountId: String?,
    onSelectAccount: (SavedAccount) -> Unit,
    onAddAccount: () -> Unit,
    onRemoveAccount: (SavedAccount) -> Unit,
    onSessionTokenUpdated: (String) -> Unit,
    onSaveUsername: suspend (SavedAccount, String) -> Boolean,
    connectionState: ServerConnectionState,
    connectionMessage: String?,
    realtimeStatus: RealtimePresenceStatus,
    serverIdentifiers: ServerIdentifiers?,
    identifiersLoading: Boolean,
    identifiersError: String?,
    onRefreshIdentifiers: () -> Unit,
    nextThemeIcon: String,
    onThemeChange: (Boolean?) -> Unit,
    onConnectServer: (String, (Boolean) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val application = context.applicationContext as JChatApplication
    val callManager = remember(application, activeAccountId) {
        application.callManagerForAccount(activeAccountId)
            ?: CallManager(
                context = application,
                signaling = appViewModel,
                onCallSessionStarting = { manager ->
                    JChatCallForegroundService.start(
                        application,
                        manager,
                        appViewModel,
                        activeAccountId
                    )
                },
                onIncomingCallMissed = appViewModel::recordMissedCall
            )
    }
    val callState by callManager.state.collectAsState()
    val activeCallSignal by appViewModel.activeCallSignal.collectAsState()
    LaunchedEffect(callManager, appViewModel.callSignals) {
        callManager.collectSignals(
            appViewModel.callSignals,
            appViewModel.callErrors
        )
    }
    LaunchedEffect(callManager, activeCallSignal) {
        callManager.observeActiveSignal(activeCallSignal)
    }
    DisposableEffect(callManager) {
        onDispose {
            if (application.activeCallManager !== callManager) {
                callManager.close()
            }
        }
    }
    val navController = rememberNavController()
    var automaticSecuritySetupAccountId by remember { mutableStateOf<String?>(null) }
    var mediaPickerTab by rememberSaveable { mutableIntStateOf(0) }
    val activity = LocalActivity.current as? MainActivity
    val pendingCallAction = activity?.pendingCallAction
    var notificationAnswerCallId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(navController) {
        val conversationId = activity?.intent?.getStringExtra(
            "jchat.extra.conversation_id"
        )
        if (!conversationId.isNullOrBlank()) {
            activity.intent.removeExtra("jchat.extra.conversation_id")
            navController.navigate("conversation/$conversationId")
        }
    }
    val darkSetting by appViewModel.darkTheme.collectAsState()
    val dynamicColors by appViewModel.dynamicColors.collectAsState()
    val profilePhotoRevision by appViewModel.profilePhotoRevision.collectAsState()
    val activeProfileAccount = accounts.firstOrNull { it.id == activeAccountId }
    val messageDeletionDiagnostics by appViewModel.messageDeletionDiagnostics.collectAsState()
    val fileTransferDiagnostics by appViewModel.fileTransferDiagnostics.collectAsState()
    val historyTransferStatus by appViewModel.historyTransferStatus.collectAsState()
    val historyTransferDiagnostics by appViewModel.historyTransferDiagnostics.collectAsState()
    val dark = darkSetting ?: isSystemInDarkTheme()
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route.orEmpty()
    val callRouteName = entry?.arguments?.getString("name")
    val showNavigation = route in destinations.map { it.route }
    LaunchedEffect(navController, serverUrl, token, activeAccountId) {
        val accountId = activeAccountId ?: return@LaunchedEffect
        val shouldOpenSecuritySetup = try {
            val identity = JChatApi.currentIdentity(serverUrl, token)
            if (!identity.configured || identity.identityRef == null) {
                true
            } else {
                JChatApi.recoveryKeyStatus(serverUrl, token).status != "ACTIVE"
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true
        }
        if (shouldOpenSecuritySetup) {
            automaticSecuritySetupAccountId = accountId
        } else if (automaticSecuritySetupAccountId == accountId) {
            automaticSecuritySetupAccountId = null
        }
        if (shouldOpenSecuritySetup && route != "identity-security") {
            navController.navigate("identity-security") {
                launchSingleTop = true
            }
        }
    }
    LaunchedEffect(
        callState?.callId,
        callState?.status,
        callRouteName,
        pendingCallAction
    ) {
        val activeCall = callState
        if (
            activeCall?.isIncoming == true &&
            activeCall.status == CallUiStatus.INCOMING_RINGING &&
            callRouteName != "incoming-${activeCall.callId}"
        ) {
            navController.navigate("call/incoming-${activeCall.callId}") {
                launchSingleTop = true
            }
        }
        val action = pendingCallAction
        if (
            activeCall?.isIncoming == true &&
            activeCall.status == CallUiStatus.INCOMING_RINGING &&
            action?.callId == activeCall.callId
        ) {
            activity?.consumeCallAction(action)
            when (action.action) {
                com.example.jchat.data.push.CallNotificationPublisher.ACTION_ANSWER ->
                    notificationAnswerCallId = action.callId
                com.example.jchat.data.push.CallNotificationPublisher.ACTION_DECLINE ->
                    callManager.rejectIncoming()
            }
        }
    }
    LaunchedEffect(activeProfileAccount?.id, activeProfileAccount?.picture, serverUrl) {
        val account = activeProfileAccount ?: return@LaunchedEffect
        try {
            val result = withContext(Dispatchers.IO) {
                val changed = account.picture?.let {
                    localProfilePhotoStore.prepareGoogleAvatar(
                        account.serverUrl,
                        account.userId,
                        it
                    )
                } ?: false
                changed to localProfilePhotoStore.metadata(account.serverUrl, account.userId)
            }
            if (result.second != null || result.first) {
                appViewModel.onLocalProfilePhotoChanged(result.second, !result.first)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            Log.w(TAG, "No se pudo preparar la foto de perfil local.", exception)
        }
    }

    Scaffold(
        topBar = {
            Column {
                if (connectionState != ServerConnectionState.CONNECTED) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MaterialSymbol("cloud_off", size = 18.sp)
                            Text(
                                "Sin conexión con los servidores · se muestran los datos locales disponibles",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
                historyTransferStatus?.let { status ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ) {
                        Text(
                            status,
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        },
        bottomBar = {
            if (showNavigation) {
                NavigationBar {
                    destinations.forEach { destination ->
                        val selected = route == destination.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                MaterialSymbol(
                                    destination.icon,
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            label = { Text(destination.title) }
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (route == "chats") {
                FloatingActionButton(
                    onClick = { navController.navigate("contacts") },
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    MaterialSymbol("add", color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "chats",
            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)
        ) {
            composable("chats") {
                ChatsScreen(
                    viewModel = appViewModel,
                    serverOrigin = serverUrl,
                    accountUserId = activeProfileAccount?.userId,
                    profilePhotoStore = localProfilePhotoStore,
                    profilePhotoRefreshKey = profilePhotoRevision
                ) {
                    if (it == "accounts") navController.navigate("accounts")
                    else navController.navigate(it.asRoute())
                }
            }
            composable("contacts") {
                ContactsScreen(
                    serverUrl = serverUrl,
                    localAccountId = activeAccountId.orEmpty(),
                    token = token,
                    serverConnected = connectionState == ServerConnectionState.CONNECTED,
                    profilePhotoStore = localProfilePhotoStore,
                    profilePhotoRefreshKey = profilePhotoRevision,
                    viewModel = appViewModel,
                    onOpenConversation = { conversationId ->
                        navController.navigate("conversation/$conversationId")
                    }
                )
            }
            composable("calls") { CallsScreen() }
            composable("updates") {
                UpdateCenterScreen(onBack = { navController.popBackStack() })
            }
            composable("settings") {
                val activeAccount = accounts.firstOrNull { it.id == activeAccountId }
                SettingsScreen(
                    onOpen = { navController.navigate(it) },
                    dark = dark,
                    onDarkChange = { onThemeChange(it) },
                    account = activeAccount,
                    profilePhotoStore = localProfilePhotoStore,
                    profilePhotoRefreshKey = profilePhotoRevision
                )
            }
            composable("identity-security") {
                val account = accounts.firstOrNull { it.id == activeAccountId }
                if (account == null) {
                    Text("No hay una cuenta activa.")
                } else {
                    IdentitySecurityScreen(
                        serverUrl = serverUrl,
                        account = account,
                        initialToken = token,
                        store = localChatStore,
                        onSessionTokenUpdated = onSessionTokenUpdated,
                        autoSetupOnEnter = automaticSecuritySetupAccountId == activeAccountId,
                        onBack = { navController.popBackStack() }
                    )
                }
            }
            composable("server") {
                ServerSettingsScreen(
                    currentUrl = serverUrl,
                    savedServers = serverUrls,
                    connectionState = connectionState,
                    connectionMessage = connectionMessage,
                    realtimeStatus = realtimeStatus,
                    identifiers = serverIdentifiers,
                    identifiersLoading = identifiersLoading,
                    identifiersError = identifiersError,
                    onRefreshIdentifiers = onRefreshIdentifiers,
                    onOpenIdentity = { navController.navigate("identity-security") },
                    onBack = { navController.popBackStack() },
                    nextThemeIcon = nextThemeIcon,
                    onCycleTheme = {
                        onThemeChange(
                            ThemeMode.fromDarkSetting(darkSetting).next().darkSetting
                        )
                    },
                    onConnect = { address ->
                        onConnectServer(address) { stillAuthenticated ->
                            if (stillAuthenticated) {
                                navController.popBackStack()
                            }
                        }
                    }
                )
            }
            composable("linked-devices") {
                LinkedDevicesScreen(
                    serverUrl = serverUrl,
                    token = token,
                    historyTransferDiagnostics = historyTransferDiagnostics,
                    onLinkedProfileSync = appViewModel::syncProfileAfterDeviceLink,
                    onBack = { navController.popBackStack() }
                )
            }
            composable("development-mode") {
                DevelopmentModeScreen(
                    settings = developmentSettings,
                    onSettingsChange = onDevelopmentSettingsChange,
                    onBack = { navController.popBackStack() },
                    messageDeletionDiagnostics = messageDeletionDiagnostics,
                    onClearMessageDeletionDiagnostics =
                        appViewModel::clearMessageDeletionDiagnostics,
                    fileTransferDiagnostics = fileTransferDiagnostics,
                    onClearFileTransferDiagnostics =
                        appViewModel::clearFileTransferDiagnostics
                )
            }
            composable("accounts") {
                AccountsScreen(
                    accounts = accounts,
                    activeAccountId = activeAccountId,
                    onBack = { navController.popBackStack() },
                    onAddAccount = onAddAccount,
                    onSelectAccount = onSelectAccount,
                    onRemoveAccount = onRemoveAccount
                )
            }
            composable(
                "conversation/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                ConversationScreen(
                    backStack.arguments?.getString("id").orEmpty(),
                    appViewModel,
                    serverUrl,
                    { navController.popBackStack() },
                    {
                        navController.navigate(
                            "conversation-info/${backStack.arguments?.getString("id").orEmpty()}"
                        )
                    },
                    developmentSettings,
                    {
                        navController.navigate(
                            "conversation-media/${backStack.arguments?.getString("id").orEmpty()}"
                        )
                    },
                    {
                        navController.navigate(
                            "conversation-storage/${backStack.arguments?.getString("id").orEmpty()}"
                        )
                    },
                    { video ->
                        val conversationId = backStack.arguments?.getString("id").orEmpty()
                        navController.navigate(
                            "${if (video) "video" else "call"}/$conversationId"
                        )
                    },
                    mediaPickerTab,
                    { mediaPickerTab = it },
                    localProfilePhotoStore,
                    profilePhotoRevision
                )
            }
            composable(
                "conversation-media/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                ConversationMediaScreen(
                    id = backStack.arguments?.getString("id").orEmpty(),
                    viewModel = appViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(
                "conversation-storage/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                ConversationStorageScreen(
                    id = backStack.arguments?.getString("id").orEmpty(),
                    viewModel = appViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(
                "conversation-info/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                ConversationInfoScreen(
                    id = backStack.arguments?.getString("id").orEmpty(),
                    viewModel = appViewModel,
                    serverOrigin = serverUrl,
                    profilePhotoStore = localProfilePhotoStore,
                    profilePhotoRefreshKey = profilePhotoRevision,
                    onBack = { navController.popBackStack() },
                    onOpenMedia = {
                        navController.navigate(
                            "conversation-media/${backStack.arguments?.getString("id").orEmpty()}"
                        )
                    },
                    onOpenStorage = {
                        navController.navigate(
                            "conversation-storage/${backStack.arguments?.getString("id").orEmpty()}"
                        )
                    }
                )
            }
            composable(
                "contact/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                DetailScreen(
                    "contact:${backStack.arguments?.getString("id")}",
                    { navController.popBackStack() },
                    onThemeChange,
                    dark,
                    darkSetting == null,
                    dynamicColors,
                    appViewModel::setDynamicColors
                )
            }
            composable(
                "group/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                DetailScreen(
                    "group:${backStack.arguments?.getString("id")}",
                    { navController.popBackStack() },
                    onThemeChange,
                    dark,
                    darkSetting == null,
                    dynamicColors,
                    appViewModel::setDynamicColors
                )
            }
            listOf("profile", "privacy", "notifications", "appearance", "about").forEach { detail ->
                composable(detail) {
                    if (detail == "profile") {
                        val activeAccount = accounts.firstOrNull { it.id == activeAccountId }
                        if (activeAccount != null) {
                            MyProfileScreen(
                                account = activeAccount,
                                chatStore = localChatStore,
                                profilePhotoRefreshKey = profilePhotoRevision,
                                onBack = { navController.popBackStack() },
                                onLocalProfilePhotoChanged = { metadata, initialLoad ->
                                    appViewModel.onLocalProfilePhotoChanged(metadata, initialLoad)
                                },
                                onProfileSharingChanged = appViewModel::onProfileSharingChanged,
                                onCopyProfileAvatarDiagnostic = appViewModel::profileAvatarDiagnosticReport,
                                onResendProfileAvatarUpdate = appViewModel::onResendProfileAvatarUpdate,
                                onPrepareProfileAvatarContacts =
                                    appViewModel::prepareProfileAvatarContacts,
                                onSaveUsername = { newUsername ->
                                    onSaveUsername(activeAccount, newUsername)
                                }
                            )
                        } else {
                            DetailScreen(
                                detail,
                                { navController.popBackStack() },
                                onThemeChange,
                                dark,
                                darkSetting == null,
                                dynamicColors,
                                appViewModel::setDynamicColors
                            )
                        }
                    } else {
                        DetailScreen(
                            detail,
                            { navController.popBackStack() },
                            onThemeChange,
                            dark,
                            darkSetting == null,
                            dynamicColors,
                            appViewModel::setDynamicColors
                        )
                    }
                }
            }
            composable("call/{name}", arguments = listOf(navArgument("name") { type = NavType.StringType })) {
                CallScreen(
                    "call:${it.arguments?.getString("name")}",
                    callManager,
                    answerRequested = notificationAnswerCallId == callState?.callId
                ) { navController.popBackStack() }
            }
            composable("video/{name}", arguments = listOf(navArgument("name") { type = NavType.StringType })) {
                CallScreen(
                    "video:${it.arguments?.getString("name")}",
                    callManager
                ) { navController.popBackStack() }
            }
        }
    }
}

private fun String.asRoute(): String = when {
    startsWith("chat:") -> "conversation/${substringAfter(':')}"
    startsWith("group:") -> "group/${substringAfter(':')}"
    startsWith("contact:") -> "contact/${substringAfter(':')}"
    startsWith("call:") -> "call/${substringAfter(':')}"
    startsWith("video:") -> "video/${substringAfter(':')}"
    else -> this
}
