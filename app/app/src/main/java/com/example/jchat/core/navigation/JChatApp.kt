package com.example.jchat.core.navigation

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import com.example.jchat.data.auth.SecureTokenStore
import com.example.jchat.data.auth.ServerConfigStore
import com.example.jchat.data.settings.ThemeModeStore
import com.example.jchat.features.CallsScreen
import com.example.jchat.features.ChatsScreen
import com.example.jchat.features.CallScreen
import com.example.jchat.features.ContactsScreen
import com.example.jchat.features.DetailScreen
import com.example.jchat.features.SettingsScreen
import com.example.jchat.features.auth.LinkedDevicesScreen
import com.example.jchat.features.auth.MobileAccountScreen
import com.example.jchat.features.auth.ServerConnectionState
import com.example.jchat.features.auth.ServerSettingsScreen
import com.example.jchat.features.conversation.ConversationScreen
import com.example.jchat.features.conversation.ConversationInfoScreen
import com.example.jchat.core.ui.MaterialSymbol
import com.example.jchat.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
fun JChatApp(appViewModel: AppViewModel = viewModel()) {
    val context = LocalContext.current
    val localChatStore = remember(context) { (context.applicationContext as JChatApplication).localChatStore }
    LaunchedEffect(appViewModel, localChatStore) {
        appViewModel.attachLocalStore(localChatStore)
    }
    val tokenStore = remember(context) { SecureTokenStore(context) }
    val serverStore = remember(context) { ServerConfigStore(context) }
    val themeModeStore = remember(context) { ThemeModeStore(context) }
    val scope = rememberCoroutineScope()
    val darkSetting by appViewModel.darkTheme.collectAsState()
    val themeMode = ThemeMode.fromDarkSetting(darkSetting)
    var serverUrl by remember { mutableStateOf(serverStore.readUrl()) }
    var serverUrls by remember { mutableStateOf(serverStore.readUrls()) }
    var mobileToken by remember(serverUrl) { mutableStateOf(tokenStore.readToken(serverUrl)) }
    var gate by remember { mutableStateOf(AppGate.SERVER) }
    var connectionState by remember { mutableStateOf(ServerConnectionState.CHECKING) }
    var connectionMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(themeModeStore) {
        appViewModel.setDarkTheme(themeModeStore.read().darkSetting)
    }

    fun setThemeMode(mode: ThemeMode) {
        themeModeStore.save(mode)
        appViewModel.setDarkTheme(mode.darkSetting)
    }

    suspend fun verifyServer(address: String) {
        connectionState = ServerConnectionState.CHECKING
        connectionMessage = null
        val requestedUrl = try {
            ServerConfigStore.normalizeServerUrl(address)
        } catch (exception: Exception) {
            connectionState = ServerConnectionState.UNAVAILABLE
            connectionMessage = exception.message ?: "La dirección del servidor no es válida."
            return
        }
        tokenStore.migrateLegacyToken(requestedUrl, serverStore.legacyUrl())
        val savedToken = tokenStore.readToken(requestedUrl)
        try {
            val detectedUrl = JChatApi.detectServerUrl(requestedUrl)
            serverUrl = serverStore.saveUrl(detectedUrl)
            serverUrls = serverStore.readUrls()
            connectionState = ServerConnectionState.CONNECTED
            connectionMessage = serverUrl

            val detectedToken = tokenStore.readToken(detectedUrl)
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
            mobileToken = savedToken
            connectionMessage = exception.message
                ?.lineSequence()
                ?.firstOrNull()
                ?.take(180)
                ?: "No se pudo verificar el servidor."
            gate = if (savedToken.isNullOrBlank()) AppGate.SERVER else AppGate.AUTHENTICATED
        }
    }

    LaunchedEffect(Unit) {
        verifyServer(serverUrl)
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
            onCycleTheme = { setThemeMode(themeMode.next()) }
        )

        AppGate.LOGIN -> MobileAccountScreen(
            serverUrl = serverUrl,
            serverConnected = connectionState == ServerConnectionState.CONNECTED,
            onConfigureServer = { gate = AppGate.SERVER }
        ) { token ->
            tokenStore.writeToken(serverUrl, token)
            mobileToken = token
            gate = AppGate.AUTHENTICATED
        }

        AppGate.AUTHENTICATED -> AuthenticatedJChatApp(
            appViewModel = appViewModel,
            serverUrl = serverUrl,
            serverUrls = serverUrls,
            token = mobileToken.orEmpty(),
            connectionState = connectionState,
            connectionMessage = connectionMessage,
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

@Composable
private fun AuthenticatedJChatApp(
    appViewModel: AppViewModel,
    serverUrl: String,
    serverUrls: List<String>,
    token: String,
    connectionState: ServerConnectionState,
    connectionMessage: String?,
    nextThemeIcon: String,
    onThemeChange: (Boolean?) -> Unit,
    onConnectServer: (String, (Boolean) -> Unit) -> Unit
) {
    val navController = rememberNavController()
    val darkSetting by appViewModel.darkTheme.collectAsState()
    val dynamicColors by appViewModel.dynamicColors.collectAsState()
    val dark = darkSetting ?: isSystemInDarkTheme()
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route.orEmpty()
    val showNavigation = route in destinations.map { it.route }

    Scaffold(
        topBar = {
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
            modifier = Modifier.padding(innerPadding)
        ) {
            composable("chats") { ChatsScreen(appViewModel) { navController.navigate(it.asRoute()) } }
            composable("contacts") {
                ContactsScreen(
                    serverUrl = serverUrl,
                    token = token,
                    serverConnected = connectionState == ServerConnectionState.CONNECTED,
                    viewModel = appViewModel,
                    onOpenConversation = { conversationId ->
                        navController.navigate("conversation/$conversationId")
                    }
                )
            }
            composable("calls") { CallsScreen() }
            composable("settings") {
                SettingsScreen(
                    onOpen = { navController.navigate(it) },
                    dark = dark,
                    onDarkChange = { onThemeChange(it) }
                )
            }
            composable("server") {
                ServerSettingsScreen(
                    currentUrl = serverUrl,
                    savedServers = serverUrls,
                    connectionState = connectionState,
                    connectionMessage = connectionMessage,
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
                LinkedDevicesScreen(serverUrl, token)
            }
            composable(
                "conversation/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                ConversationScreen(
                    backStack.arguments?.getString("id").orEmpty(),
                    appViewModel,
                    { navController.popBackStack() },
                    {
                        navController.navigate(
                            "conversation-info/${backStack.arguments?.getString("id").orEmpty()}"
                        )
                    }
                )
            }
            composable(
                "conversation-info/{id}",
                arguments = listOf(navArgument("id") { type = NavType.StringType })
            ) { backStack ->
                ConversationInfoScreen(
                    backStack.arguments?.getString("id").orEmpty(),
                    appViewModel
                ) { navController.popBackStack() }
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
            composable("call/{name}", arguments = listOf(navArgument("name") { type = NavType.StringType })) {
                CallScreen("call:${it.arguments?.getString("name")}") { navController.popBackStack() }
            }
            composable("video/{name}", arguments = listOf(navArgument("name") { type = NavType.StringType })) {
                CallScreen("video:${it.arguments?.getString("name")}") { navController.popBackStack() }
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
