package com.netcompss.walight

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.netcompss.walight.data.WaPreferences
import com.netcompss.walight.model.WaCallPhase
import com.netcompss.walight.model.WaConnectionState
import com.netcompss.walight.model.WaFontSize
import com.netcompss.walight.service.WaCallService
import com.netcompss.walight.service.WaNotificationHelper
import com.netcompss.walight.service.WaWebMonitorService
import com.netcompss.walight.ui.screens.ArchivedChatsScreen
import com.netcompss.walight.ui.screens.CallScreen
import com.netcompss.walight.ui.screens.ChatListScreen
import com.netcompss.walight.ui.screens.ConversationScreen
import com.netcompss.walight.ui.screens.FontSizeScreen
import com.netcompss.walight.ui.screens.ImagePickerScreen
import com.netcompss.walight.ui.screens.ImageViewerScreen
import com.netcompss.walight.ui.screens.LinkingScreen
import com.netcompss.walight.ui.screens.SettingsScreen
import com.netcompss.walight.ui.screens.VoiceRecorderScreen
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

    private var pendingCallAction: (() -> Unit)? = null

    private var pendingImageAction: (() -> Unit)? = null

    private var pendingMicAction: (() -> Unit)? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingMicAction
        pendingMicAction = null
        if (granted || hasRecordAudioPermission()) {
            action?.invoke()
        } else {
            Toast.makeText(this, "Microphone permission required for voice messages", Toast.LENGTH_SHORT).show()
        }
    }

    private val imagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingImageAction
        pendingImageAction = null
        if (granted || hasImageReadPermission()) {
            action?.invoke()
        } else {
            Toast.makeText(this, "Photo permission required to attach pictures", Toast.LENGTH_SHORT).show()
        }
    }

    private val callPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true || hasRecordAudioPermission()
        val action = pendingCallAction
        pendingCallAction = null
        if (micGranted) {
            action?.invoke()
        } else {
            Toast.makeText(this, "Microphone permission required for calls", Toast.LENGTH_SHORT).show()
        }
    }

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
            var fontSize by remember { mutableStateOf(preferences.fontSize) }

            WaLightTheme(fontScale = fontSize.scale) {
                WaLightApp(
                    controller = controller,
                    pendingDeepLinkChat = pendingDeepLinkChat,
                    fontSize = fontSize,
                    onFontSizeChanged = { selected ->
                        fontSize = selected
                        preferences.fontSize = selected
                    },
                    onKeepScreenOnChanged = { keepOn ->
                        if (keepOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    },
                    onStartCall = { chatId, chatName ->
                        runWithCallPermissions {
                            controller.startCall(chatId, chatName)
                        }
                    },
                    onAnswerCall = {
                        runWithCallPermissions {
                            controller.answerCall()
                        }
                    },
                    onRequestImagePicker = { onGranted ->
                        runWithImagePermission(onGranted)
                    },
                    onRequestVoiceRecorder = { onGranted ->
                        runWithMicPermission(onGranted)
                    },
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
        if (intent?.action == WaCallService.ACTION_ANSWER) {
            runWithCallPermissions {
                controller.answerCall()
            }
            return
        }
        val chatId = intent?.getStringExtra(WaNotificationHelper.EXTRA_CHAT_ID)
        val chatName = intent?.getStringExtra(WaNotificationHelper.EXTRA_CHAT_NAME)
        if (!chatId.isNullOrBlank()) {
            pendingDeepLinkChat.value = chatId to (chatName ?: chatId)
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun imageReadPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    private fun hasImageReadPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            imageReadPermission()
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun runWithImagePermission(action: () -> Unit) {
        if (hasImageReadPermission()) {
            action()
        } else {
            pendingImageAction = action
            imagePermissionLauncher.launch(imageReadPermission())
        }
    }

    private fun runWithMicPermission(action: () -> Unit) {
        if (hasRecordAudioPermission()) {
            action()
        } else {
            pendingMicAction = action
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun runWithCallPermissions(action: () -> Unit) {
        val needed = mutableListOf<String>()
        if (!hasRecordAudioPermission()) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) {
            action()
        } else {
            pendingCallAction = action
            callPermissionLauncher.launch(needed.toTypedArray())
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
    fontSize: WaFontSize,
    onFontSizeChanged: (WaFontSize) -> Unit,
    onKeepScreenOnChanged: (Boolean) -> Unit,
    onStartCall: (String, String) -> Unit,
    onAnswerCall: () -> Unit,
    onRequestImagePicker: (() -> Unit) -> Unit,
    onRequestVoiceRecorder: (() -> Unit) -> Unit,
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
    val callState by controller.callState.collectAsState()
    val isSpeakerEnabled by controller.isSpeakerEnabled.collectAsState()

    val isInCall = callState.phase != WaCallPhase.IDLE
    var isRecordingVoice by remember { mutableStateOf(false) }
    LaunchedEffect(callState.phase, isRecordingVoice) {
        onKeepScreenOnChanged((isInCall && callState.phase != WaCallPhase.ENDED) || isRecordingVoice)
    }

    LaunchedEffect(deepLinkChat, connectionState) {
        val target = deepLinkChat
        if (target != null && connectionState == WaConnectionState.READY) {
            pendingDeepLinkChat.value = null
            controller.openChat(target.first)
            navController.navigate("chat/${Uri.encode(target.first)}/${Uri.encode(target.second)}")
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                chatId = chatId,
                chatName = chatName,
                canCall = !chatId.endsWith("@g.us"),
                messages = messages,
                sendStatusText = sendStatusText,
                loadThumbnail = { cid, mid -> controller.loadMessageThumbnail(cid, mid) },
                fetchAudioFile = { cid, mid -> controller.fetchAudioFile(cid, mid) },
                onViewImage = { msg ->
                    val route = "view_image/${Uri.encode(chatId)}/${Uri.encode(msg.id)}" +
                        "?caption=${Uri.encode(msg.imageCaption)}" +
                        "&sender=${Uri.encode(msg.sender)}" +
                        "&time=${Uri.encode(msg.time)}"
                    navController.navigate(route)
                },
                onRecordVoice = {
                    onRequestVoiceRecorder {
                        navController.navigate("record_voice/${Uri.encode(chatId)}/${Uri.encode(chatName)}")
                    }
                },
                onCall = { onStartCall(chatId, chatName) },
                onAttachImage = {
                    onRequestImagePicker {
                        navController.navigate("pick_image/${Uri.encode(chatId)}/${Uri.encode(chatName)}")
                    }
                },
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

        composable(
            route = "view_image/{chatId}/{msgId}?caption={caption}&sender={sender}&time={time}",
            arguments = listOf(
                navArgument("chatId") { type = NavType.StringType },
                navArgument("msgId") { type = NavType.StringType },
                navArgument("caption") {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument("sender") {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument("time") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) { backStackEntry ->
            val chatId = Uri.decode(backStackEntry.arguments?.getString("chatId").orEmpty())
            val msgId = Uri.decode(backStackEntry.arguments?.getString("msgId").orEmpty())
            val caption = Uri.decode(backStackEntry.arguments?.getString("caption").orEmpty())
            val sender = Uri.decode(backStackEntry.arguments?.getString("sender").orEmpty())
            val time = Uri.decode(backStackEntry.arguments?.getString("time").orEmpty())

            ImageViewerScreen(
                chatId = chatId,
                msgId = msgId,
                sender = sender,
                time = time,
                caption = caption,
                loadThumbnail = { cid, mid -> controller.loadMessageThumbnail(cid, mid) },
                loadFullImage = { cid, mid -> controller.loadFullImage(cid, mid) },
                onClose = { navController.popBackStack() }
            )
        }

        composable(
            route = "pick_image/{chatId}/{chatName}",
            arguments = listOf(
                navArgument("chatId") { type = NavType.StringType },
                navArgument("chatName") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val chatId = Uri.decode(backStackEntry.arguments?.getString("chatId").orEmpty())
            val chatName = Uri.decode(backStackEntry.arguments?.getString("chatName").orEmpty())
            val ctx = androidx.compose.ui.platform.LocalContext.current

            ImagePickerScreen(
                chatName = chatName,
                onSendImage = { uri, caption ->
                    Toast.makeText(ctx, "Sending photo…", Toast.LENGTH_SHORT).show()
                    controller.sendImage(chatId, uri, caption)
                    navController.popBackStack()
                },
                onCancel = { navController.popBackStack() }
            )
        }

        composable(
            route = "record_voice/{chatId}/{chatName}",
            arguments = listOf(
                navArgument("chatId") { type = NavType.StringType },
                navArgument("chatName") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val chatId = Uri.decode(backStackEntry.arguments?.getString("chatId").orEmpty())
            val chatName = Uri.decode(backStackEntry.arguments?.getString("chatName").orEmpty())
            val ctx = androidx.compose.ui.platform.LocalContext.current

            DisposableEffect(Unit) {
                isRecordingVoice = true
                onDispose { isRecordingVoice = false }
            }

            VoiceRecorderScreen(
                chatName = chatName,
                onSendVoice = { note ->
                    Toast.makeText(ctx, "Sending voice note…", Toast.LENGTH_SHORT).show()
                    controller.sendAudio(
                        chatId = chatId,
                        audioFile = note.file,
                        mimeType = note.mimeType,
                        durationSeconds = note.durationSeconds,
                        waveform = note.waveform
                    )
                    navController.popBackStack()
                },
                onCancel = { navController.popBackStack() }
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
                fontSize = fontSize,
                onToggleMonitoring = onToggleMonitoring,
                onOpenFontSize = { navController.navigate("font_size") },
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

        composable("font_size") {
            FontSizeScreen(
                currentFontSize = fontSize,
                onSelectFontSize = onFontSizeChanged
            )
        }
    }

    if (isInCall) {
        CallScreen(
            callState = callState,
            isSpeakerEnabled = isSpeakerEnabled,
            onAnswer = onAnswerCall,
            onReject = { controller.rejectCall() },
            onHangup = { controller.hangupCall() },
            onToggleMute = { controller.setCallMuted(!callState.isMuted) },
            onToggleSpeaker = { controller.toggleSpeaker() },
            onDismissEnded = { controller.dismissEndedCall() }
        )
    }
    }
}
