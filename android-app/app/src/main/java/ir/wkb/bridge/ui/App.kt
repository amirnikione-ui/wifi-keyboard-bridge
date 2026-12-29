package ir.wkb.bridge.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import ir.wkb.bridge.ScreenShareService
import ir.wkb.bridge.TouchService
import ir.wkb.bridge.VoiceBubbleService
import ir.wkb.bridge.WkbApplication
import ir.wkb.bridge.core.ConnectionState
import ir.wkb.bridge.core.PairResult
import ir.wkb.bridge.ui.theme.WkbTheme
import kotlinx.coroutines.launch

@Composable
fun WkbApp(app: WkbApplication) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("wkb_settings", Context.MODE_PRIVATE) }
    var langCode by remember { mutableStateOf(prefs.getString("lang", "fa") ?: "fa") }
    var themeCode by remember { mutableStateOf(prefs.getString("theme", "system") ?: "system") }
    var inputMode by remember { mutableStateOf(prefs.getString("input_mode", "auto") ?: "auto") }
    var mouseSpeed by remember { mutableStateOf(prefs.getFloat("mouse_speed", 1f)) }
    var tab by remember { mutableStateOf("home") }
    var showScanner by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var liveTranscript by remember { mutableStateOf("") }

    val state by app.client.state.collectAsState()
    val stats by app.client.stats.collectAsState()
    val servers by app.discovery.servers.collectAsState()
    val logLines by app.client.connectionLog.collectAsState()
    val serverHeard by app.client.heard.collectAsState()
    val localTranscript by app.client.voice.result.collectAsState()
    val heard = serverHeard ?: localTranscript?.let { ir.wkb.bridge.core.ServerMessage.Heard(it.text, it.error) }
    val voiceActive by app.client.voice.active.collectAsState()
    val liveActive by app.liveVoice.active.collectAsState()
    val livePartial by app.liveVoice.partial.collectAsState()
    val liveError by app.liveVoice.error.collectAsState()
    val bubbleOn by VoiceBubbleService.runningState.collectAsState()
    val screenSharing by ScreenShareService.running.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val lang = if (langCode == "en") Lang.EN else Lang.FA
    val strings = if (lang == Lang.EN) EnStrings else FaStrings
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (themeCode) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }

    fun save(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            notice = ""
            if (!VoiceBubbleService.start(context)) notice = strings.bubblePermissionNeeded
        } else {
            notice = strings.bubblePermissionNeeded
        }
    }

    val projectionManager = remember {
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
    }
    val screenConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenShareService.start(context, result.resultCode, data)
        }
    }

    fun toggleBubble(on: Boolean) {
        if (!on) {
            VoiceBubbleService.stop(context)
            notice = ""
            return
        }
        if (!VoiceBubbleService.canDraw(context)) {
            notice = strings.bubblePermissionNeeded
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            )
            return
        }
        if (!app.liveVoice.hasPermission()) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!TouchService.enabled) {
            notice = strings.bubbleServiceOff
        } else {
            notice = ""
        }
        if (!VoiceBubbleService.start(context)) notice = strings.bubblePermissionNeeded
    }

    fun toggleScreenShare(on: Boolean) {
        if (on) {
            val intent = projectionManager?.createScreenCaptureIntent()
            if (intent != null) screenConsent.launch(intent)
        } else {
            ScreenShareService.stop(context)
        }
    }

    LaunchedEffect(showScanner) {
        if (showScanner) app.discovery.stop() else app.discovery.start()
    }
    LaunchedEffect(state) {
        if (state is ConnectionState.Connected) showScanner = false
    }
    LaunchedEffect(Unit) {
        app.client.autoConnectLast()
    }
    // Offline transcripts stay on the phone; while connected they also go to the laptop.
    LaunchedEffect(localTranscript) {
        val transcript = localTranscript ?: return@LaunchedEffect
        if (transcript.text.isNotEmpty() && app.client.state.value is ConnectionState.Connected) {
            app.client.sendText(transcript.text)
        }
    }
    // Live voice typing: words land in the transcript (and on the laptop when connected).
    LaunchedEffect(Unit) {
        app.liveVoice.committed.collect { chunk ->
            if (chunk.isNotEmpty()) {
                liveTranscript = if (liveTranscript.isEmpty()) chunk else "$liveTranscript $chunk"
                if (app.client.state.value is ConnectionState.Connected) app.client.sendText("$chunk ")
            }
        }
    }
    LaunchedEffect(servers) {
        app.client.autoConnect(servers)
    }

    fun connectTo(device: ir.wkb.bridge.core.PairedDevice) {
        app.client.connect(device)
    }

    fun manualConnect(host: String, port: Int, code: String) {
        val paired = app.client.findPaired(host, port)
        if (paired != null && code.isEmpty()) {
            connectTo(paired)
            return
        }
        if (code.length != 6) {
            scope.launch { snackbar.showSnackbar("${strings.errorPrefix}: ${strings.pairingCodeHint}") }
            return
        }
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { strings.deviceName }
        scope.launch {
            when (val result = app.client.pairManual(host, port, code, deviceName)) {
                is PairResult.Success -> connectTo(result.device)
                is PairResult.Failure -> snackbar.showSnackbar("${strings.errorPrefix}: ${result.reason}")
            }
        }
    }

    CompositionLocalProvider(
        LocalStrings provides strings,
        LocalLayoutDirection provides if (lang == Lang.FA) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
        WkbTheme(darkTheme = darkTheme) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(modifier = Modifier.fillMaxSize()) {
                    when {
                        showScanner -> ScannerScreen(
                            onQr = { raw ->
                                val payload = ir.wkb.bridge.core.PairingPayload.parse(raw)
                                if (payload == null) {
                                    scope.launch { snackbar.showSnackbar(strings.invalidQr) }
                                } else {
                                    showScanner = false
                                    val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { strings.deviceName }
                                    scope.launch {
                                        when (val result = app.client.pairWithPayload(payload, deviceName)) {
                                            is PairResult.Success -> connectTo(result.device)
                                            is PairResult.Failure -> snackbar.showSnackbar("${strings.errorPrefix}: ${result.reason}")
                                        }
                                    }
                                }
                            },
                            onCancel = { showScanner = false },
                        )

                        state is ConnectionState.Disconnected -> ConnectScreen(
                            state = state,
                            stats = stats,
                            servers = servers,
                            devices = app.client.pairedDevices(),
                            darkTheme = darkTheme,
                            onScanQr = { showScanner = true },
                            onConnectDevice = { device -> connectTo(device) },
                            onForget = { id -> app.client.forget(id) },
                            onManualConnect = { host, port, code -> manualConnect(host, port, code) },
                            logLines = logLines,
                            onOpenSettings = { showSettings = true },
                            onToggleTheme = {
                                themeCode = if (darkTheme) "light" else "dark"
                                save("theme", themeCode)
                            },
                        )

                        else -> Scaffold(
                            containerColor = MaterialTheme.colorScheme.background,
                            bottomBar = {
                                NavigationBar {
                                    NavigationBarItem(
                                        selected = tab == "home",
                                        onClick = { tab = "home" },
                                        icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                                        label = { Text(strings.tabHome) },
                                    )
                                    NavigationBarItem(
                                        selected = tab == "typing",
                                        onClick = { tab = "typing" },
                                        icon = { Icon(Icons.Rounded.Keyboard, contentDescription = null) },
                                        label = { Text(strings.tabTyping) },
                                    )
                                    NavigationBarItem(
                                        selected = tab == "voice",
                                        onClick = { tab = "voice" },
                                        icon = { Icon(Icons.Rounded.Mic, contentDescription = null) },
                                        label = { Text(strings.tabVoice) },
                                    )
                                }
                            },
                        ) { padding ->
                            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                                when (tab) {
                                    "typing" -> KeyboardScreen(
                                        state = state,
                                        stats = stats,
                                        onSendText = { text -> app.client.sendText(text) },
                                        onSendBack = { count -> app.client.sendBackspace(count) },
                                        onSendKey = { key, mods -> app.client.sendKey(key, mods) },
                                        onDisconnect = {
                                            app.client.disconnect()
                                            tab = "home"
                                        },
                                        onOpenSettings = { showSettings = true },
                                        onSendMove = { dx, dy -> app.client.sendMove(dx, dy) },
                                        onSendScroll = { dy, dx -> app.client.sendScroll(dy, dx) },
                                        onSendClick = { button -> app.client.sendClick(button) },
                                        onSendButton = { button, down -> app.client.sendButton(button, down) },
                                        onSendFile = { name, mime, data -> app.client.sendFile(name, mime, data) },
                                        mouseSpeed = mouseSpeed,
                                        voiceActive = voiceActive,
                                        offlineVoice = app.asr.ready,
                                        onVoiceToggle = { app.client.voice.toggle() },
                                        heard = heard,
                                        onHeardConsumed = {
                                            app.client.clearHeard()
                                            app.client.voice.clearResult()
                                        },
                                    )

                                    "voice" -> VoiceScreen(
                                        active = liveActive,
                                        partial = livePartial,
                                        transcript = liveTranscript,
                                        error = liveError,
                                        onToggle = {
                                            if (liveActive) {
                                                app.liveVoice.stop()
                                            } else if (!app.liveVoice.hasPermission()) {
                                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                                            } else {
                                                liveTranscript = ""
                                                app.liveVoice.start()
                                            }
                                        },
                                        onClear = { liveTranscript = "" },
                                        bubbleOn = bubbleOn,
                                        onToggleBubble = { on -> toggleBubble(on) },
                                        notice = notice,
                                    )

                                    else -> HomeScreen(
                                        state = state,
                                        stats = stats,
                                        onOpenTyping = { tab = "typing" },
                                        onOpenVoice = { tab = "voice" },
                                        onOpenConnect = { app.client.disconnect() },
                                        onDisconnect = { app.client.disconnect() },
                                        onOpenSettings = { showSettings = true },
                                        bubbleOn = bubbleOn,
                                        onToggleBubble = { on -> toggleBubble(on) },
                                        screenSharing = screenSharing,
                                        onToggleScreenShare = { on -> toggleScreenShare(on) },
                                        notice = notice,
                                    )
                                }
                            }
                        }
                    }

                    SnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }

            if (showSettings) {
                SettingsSheet(
                    langCode = langCode,
                    themeCode = themeCode,
                    inputMode = inputMode,
                    mouseSpeed = mouseSpeed,
                    onSelectLang = {
                        langCode = it
                        save("lang", it)
                    },
                    onSelectTheme = {
                        themeCode = it
                        save("theme", it)
                    },
                    onSelectInputMode = {
                        inputMode = it
                        save("input_mode", it)
                        app.client.inputMode = it
                    },
                    onSelectMouseSpeed = {
                        mouseSpeed = it
                        prefs.edit().putFloat("mouse_speed", it).apply()
                    },
                    onDismiss = { showSettings = false },
                )
            }
        }
    }
}
