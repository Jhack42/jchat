package com.example.jchat.core.navigation

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import com.example.jchat.features.*
import com.example.jchat.features.conversation.ConversationScreen

private data class MainDestination(val route: String, val title: String, val icon: String)
private val destinations = listOf(
    MainDestination("chats", "Chats", "▤"),
    MainDestination("contacts", "Contactos", "◎"),
    MainDestination("calls", "Llamadas", "☎"),
    MainDestination("settings", "Ajustes", "⚙"),
)

@Composable
fun JChatApp(appViewModel: AppViewModel = viewModel()) {
    val navController = rememberNavController()
    val darkSetting by appViewModel.darkTheme.collectAsState()
    val dynamicColors by appViewModel.dynamicColors.collectAsState()
    val dark = darkSetting ?: isSystemInDarkTheme()
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route.orEmpty()
    val showNavigation = route in destinations.map { it.route }
    Scaffold(
        bottomBar = {
            if (showNavigation) NavigationBar {
                destinations.forEach { destination ->
                    NavigationBarItem(
                        selected = route == destination.route,
                        onClick = { navController.navigate(destination.route) { popUpTo(navController.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } },
                        icon = { Text(destination.icon, style = MaterialTheme.typography.titleLarge) },
                        label = { Text(destination.title) },
                    )
                }
            }
        },
        floatingActionButton = {
            if (route == "chats") FloatingActionButton(onClick = { navController.navigate("contacts") }, containerColor = MaterialTheme.colorScheme.primary) { Text("＋", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimary) }
        },
    ) { innerPadding ->
        NavHost(navController, startDestination = "chats", modifier = Modifier.padding(innerPadding)) {
            composable("chats") { ChatsScreen { navController.navigate(it.asRoute()) } }
            composable("contacts") { ContactsScreen { navController.navigate(it.asRoute()) } }
            composable("calls") { CallsScreen { navController.navigate(it.asRoute()) } }
            composable("settings") { SettingsScreen(onOpen = { navController.navigate(it) }, dark = dark, onDarkChange = appViewModel::setDarkTheme) }
            composable("conversation/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) { backStack ->
                ConversationScreen(backStack.arguments?.getString("id").orEmpty(), appViewModel, { navController.popBackStack() }, { navController.navigate(it.asRoute()) })
            }
            composable("contact/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) { backStack -> DetailScreen("contact:${backStack.arguments?.getString("id")}", { navController.popBackStack() }, appViewModel::setDarkTheme, dark, darkSetting == null, dynamicColors, appViewModel::setDynamicColors) }
            composable("group/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) { backStack -> DetailScreen("group:${backStack.arguments?.getString("id")}", { navController.popBackStack() }, appViewModel::setDarkTheme, dark, darkSetting == null, dynamicColors, appViewModel::setDynamicColors) }
            listOf("profile", "privacy", "notifications", "appearance", "about").forEach { detail ->
                composable(detail) { DetailScreen(detail, { navController.popBackStack() }, appViewModel::setDarkTheme, dark, darkSetting == null, dynamicColors, appViewModel::setDynamicColors) }
            }
            composable("call/{name}", arguments = listOf(navArgument("name") { type = NavType.StringType })) { backStack -> CallScreen("call:${backStack.arguments?.getString("name")}") { navController.popBackStack() } }
            composable("video/{name}", arguments = listOf(navArgument("name") { type = NavType.StringType })) { backStack -> CallScreen("video:${backStack.arguments?.getString("name")}") { navController.popBackStack() } }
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
