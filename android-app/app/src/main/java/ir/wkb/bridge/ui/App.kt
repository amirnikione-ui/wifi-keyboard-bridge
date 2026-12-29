package ir.wkb.bridge.ui

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
    var screen by remember { mutableStateOf("connect") }
    var showScanner by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    val state by app.client.state.collectAsState()
    val stats by app.client.stats.collectAsState()
    val servers by app.discovery.servers.collectAsState()
    val logLines by app.client.connectionLog.collectAsState()
    val serverHeard by app.client.heard.collectAsState()
    val localTranscript by app.client.voice.result.collectAsState()
    val heard = serverHeard ?: localTranscript?.let { ir.wkb.bridge.core.ServerMessage.Heard(it.text, it.error) }
    val voiceActive by app.client.voice.active.collectAsState()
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

    LaunchedEffect(showScanner) {
        if (showScanner) app.discovery.stop() else app.discovery.start()
    }
    LaunchedEffect(state) {
        when (state) {
            is ConnectionState.Connected -> {
                showScanner = false
                screen = "keyboard"
            }
            ConnectionState.Disconnected -> screen = "connect"
            else -> Unit
        }
    }
    LaunchedEffect(Unit) {
        app.client.autoConnectLast()
    }
    // Offline transcripts stay on the phone; while connected they also go to the laptop.
    LaunchedEffect(localTranscript) {
        val transcript = localTranscript ?: return@LaunchedEffect
        if (transcript.text.isNotEmpty() && state is ConnectionState.Connected) {
            app.client.sendText(transcript.text)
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

                        screen == "keyboard" && state !is ConnectionState.Disconnected -> KeyboardScreen(
                            state = state,
                            stats = stats,
                            onSendText = { text -> app.client.sendText(text) },
                            onSendBack = { count -> app.client.sendBackspace(count) },
                            onSendKey = { key, mods -> app.client.sendKey(key, mods) },
                            onDisconnect = {
                                app.client.disconnect()
                                screen = "connect"
                            },
                            onOpenSettings = { showSettings = true },
                            onSendMove = { dx, dy -> app.client.sendMove(dx, dy) },
                            onSendScroll = { dy, dx -> app.client.sendScroll(dy, dx) },
                            onSendClick = { button -> app.client.sendClick(button) },
                            onSendButton = { button, down -> app.client.sendButton(button, down) },
                            onSendFile = { name, mime, data -> app.client.sendFile(name, mime, data) },
                            mouseSpeed = mouseSpeed,
                            voiceActive = voiceActive,
                            onVoiceToggle = { app.client.voice.toggle() },
                            heard = heard,
                            onHeardConsumed = {
                                app.client.clearHeard()
                                app.client.voice.clearResult()
                            },
                            offlineVoice = app.asr.ready,
                        )

                        else -> ConnectScreen(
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
