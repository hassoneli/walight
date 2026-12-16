package com.netcompss.walight

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.netcompss.walight.data.WaPreferences
import com.netcompss.walight.model.WaConnectionState
import com.netcompss.walight.service.WaNotificationHelper
import com.netcompss.walight.service.WaWebMonitorService
import com.netcompss.walight.ui.screens.ArchivedChatsScreen
import com.netcompss.walight.ui.screens.ChatListScreen
import com.netcompss.walight.ui.screens.ConversationScreen
import com.netcompss.walight.ui.screens.LinkingScreen
import com.netcompss.walight.ui.screens.SettingsScreen
import com.netcompss.walight.ui.theme.WaLightTheme
import com.netcompss.walight.web.WaWebController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private lateinit var controller: WaWebController
    private lateinit var preferences: WaPreferences
    private val pendingDeepLinkChat = MutableStateFlow<Pair<String, String>?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Service starts regardless; notifications show if granted */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = (application as WaLightApplication).waController
        preferences = WaPreferences(applicationContext)
        controller.ensureStarted()

        // Only start background monitoring if the user previously enabled it
        if (preferences.isBackgroundMonitorEnabled) {
            WaWebMonitorService.start(this)
        }

        handleIntent(intent)

        setContent {
            WaLightTheme {
                WaLightApp(
                    controller = controller,
                    pendingDeepLinkChat = pendingDeepLinkChat,
                    onToggleMonitoring = { enable ->
                        preferences.isBackgroundMonitorEnabled = enable
                        if (enable) {
                            requestNotificationPermissionIfNeeded()
                            WaWebMonitorService.start(this)
                        } else {
                            WaWebMonitorService.stop(this)
                        }
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        controller.resumeWebView()
    }

    override fun onStop() {
        super.onStop()
        controller.pauseIfNotMonitoring()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val chatId = intent?.getStringExtra(WaNotificationHelper.EXTRA_CHAT_ID)
        val chatName = intent?.getStringExtra(WaNotificationHelper.EXTRA_CHAT_NAME)
        if (!chatId.isNullOrBlank()) {
            pendingDeepLinkChat.value = chatId to (chatName ?: chatId)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun WaLightApp(
    controller: WaWebController,
    pendingDeepLinkChat: MutableStateFlow<Pair<String, String>?>,
    onToggleMonitoring: (Boolean) -> Unit
) {
    val navController = rememberSwipeDismissableNavController()
    val connectionState by controller.connectionState.collectAsState()
    val statusDetail by controller.statusDetail.collectAsState()
    val qrBitmap by controller.qrBitmap.collectAsState()
    val pairingCode by controller.pairingCode.collectAsState()
    val chats by controller.chats.collectAsState()
    val archivedCount by controller.archivedCount.collectAsState()
    val archivedChats by controller.archivedChats.collectAsState()
    val isLoadingArchived by controller.isLoadingArchived.collectAsState()
    val messages by controller.messages.collectAsState()
    val isMonitoring by controller.isMonitoring.collectAsState()
    val deepLinkChat by pendingDeepLinkChat.collectAsState()

    LaunchedEffect(deepLinkChat, connectionState) {
        val target = deepLinkChat
        if (target != null && connectionState == WaConnectionState.READY) {
            pendingDeepLinkChat.value = null
            controller.openChat(target.first)
            navController.navigate("chat/${Uri.encode(target.first)}/${Uri.encode(target.second)}")
        }
    }

    SwipeDismissableNavHost(
        navController = navController,
        startDestination = "home"
    ) {
        composable("home") {
            DisposableEffect(Unit) {
                controller.setVisibleChatInUi(null)
                onDispose { }
            }

            if (connectionState == WaConnectionState.READY) {
                ChatListScreen(
                    chats = chats,
                    archivedCount = archivedCount,
                    isMonitoring = isMonitoring,
                    onChatSelected = { chat ->
                        controller.openChat(chat.id)
                        navController.navigate("chat/${Uri.encode(chat.id)}/${Uri.encode(chat.name)}")
                    },
                    onOpenArchived = {
                        controller.loadArchivedChats()
                        navController.navigate("archived")
                    },
                    onRefresh = { controller.syncDirectory() },
                    onOpenSettings = { navController.navigate("settings") }
                )
            } else {
                LinkingScreen(
                    connectionState = connectionState,
                    statusDetail = statusDetail,
                    qrBitmap = qrBitmap,
                    pairingCode = pairingCode,
                    onRequestPhoneLink = { phone -> controller.requestPhoneLink(phone) },
                    onReload = { controller.reload() },
                    onOpenSettings = { navController.navigate("settings") }
                )
            }
        }

        composable(
            route = "chat/{chatId}/{chatName}",
            arguments = listOf(
                navArgument("chatId") { type = NavType.StringType },
                navArgument("chatName") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val chatId = Uri.decode(backStackEntry.arguments?.getString("chatId").orEmpty())
            val chatName = Uri.decode(backStackEntry.arguments?.getString("chatName").orEmpty())
            var sendStatusText by remember { mutableStateOf<String?>(null) }

            DisposableEffect(chatId) {
                controller.setVisibleChatInUi(chatId)
                onDispose {
                    controller.setVisibleChatInUi(null)
                }
            }

            LaunchedEffect(Unit) {
                controller.sendResults.collect { result ->
                    sendStatusText = if (result.success) "Sent ✓" else (result.error ?: "Send failed")
                    delay(2000)
                    sendStatusText = null
                }
            }

            ConversationScreen(
                chatName = chatName,
                messages = messages,
                sendStatusText = sendStatusText,
                onLoadOlder = {
                    sendStatusText = "Loading older…"
                    controller.loadOlderMessages(chatId)
                },
                onSendReply = { text ->
                    sendStatusText = "Sending…"
                    controller.sendMessage(chatId, text)
                }
            )
        }

        composable("archived") {
            DisposableEffect(Unit) {
                controller.setVisibleChatInUi(null)
                onDispose { }
            }

            ArchivedChatsScreen(
                chats = archivedChats,
                isLoading = isLoadingArchived,
                onChatSelected = { chat ->
                    controller.openChat(chat.id)
                    navController.navigate("chat/${Uri.encode(chat.id)}/${Uri.encode(chat.name)}")
                },
                onRefresh = { controller.loadArchivedChats() }
            )
        }

        composable("settings") {
            SettingsScreen(
                connectionState = connectionState,
                statusDetail = statusDetail,
                isMonitoring = isMonitoring,
                onToggleMonitoring = onToggleMonitoring,
                onReload = {
                    controller.reload()
                    navController.popBackStack()
                },
                onResetSession = {
                    controller.resetSession()
                    navController.popBackStack("home", inclusive = false)
                }
            )
        }
    }
}
