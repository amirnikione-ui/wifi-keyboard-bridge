package ir.wkb.bridge.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.content.ContextCompat
import ir.wkb.bridge.core.ServerMessage
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.wkb.bridge.ScreenShareService
import ir.wkb.bridge.core.BridgeClient
import ir.wkb.bridge.core.ConnectionState
import ir.wkb.bridge.core.LinkStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun KeyboardScreen(
    state: ConnectionState,
    stats: LinkStats,
    onSendText: (String) -> Unit,
    onSendBack: (Int) -> Unit,
    onSendKey: (String, List<String>) -> Unit,
    onDisconnect: () -> Unit,
    onOpenSettings: () -> Unit,
    onSendMove: (Int, Int) -> Unit = { _, _ -> },
    onSendScroll: (Int, Int) -> Unit = { _, _ -> },
    onSendClick: (String) -> Unit = {},
    onSendButton: (String, Boolean) -> Unit = { _, _ -> },
    onSendFile: (String, String, ByteArray) -> Unit = { _, _, _ -> },
    mouseSpeed: Float = 1f,
    voiceActive: Boolean = false,
    offlineVoice: Boolean = false,
    onVoiceToggle: () -> Unit = {},
    heard: ServerMessage.Heard? = null,
    onHeardConsumed: () -> Unit = {},
) {
    val strings = LocalStrings.current
    val haptics = LocalHapticFeedback.current

    // Default: type with the phone's own keyboard, mirrored live on the laptop.
    var liveMode by remember { mutableStateOf(true) }
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    // Custom on-screen keyboard state (secondary mode).
    var lang by remember { mutableStateOf(Lang.FA) }
    var symbols by remember { mutableStateOf(false) }
    var shiftState by remember { mutableIntStateOf(0) } // 0 off, 1 one-shot, 2 locked
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var showLongText by remember { mutableStateOf(false) }

    val connected = state is ConnectionState.Connected
    val preview = field.text.takeLast(70)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var attachError by remember { mutableStateOf("") }
    var editBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var editName by remember { mutableStateOf("image.png") }
    val screenSharing by ScreenShareService.running.collectAsState()
    var transcribing by remember { mutableStateOf(false) }
    var micAllowed by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val micConsent = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micAllowed = granted
        if (granted) onVoiceToggle()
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
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val mime = context.contentResolver.getType(uri) ?: ""
            val pickedName = displayNameOf(context, uri)
            if (mime.startsWith("image/")) {
                scope.launch {
                    val bitmap = withContext(Dispatchers.IO) { decodePickedImage(context, uri) }
                    if (bitmap == null) {
                        attachError = strings.attachTooBig
                    } else {
                        attachError = ""
                        editName = pickedName
                        editBitmap = bitmap
                    }
                }
            } else {
                scope.launch {
                    val picked = withContext(Dispatchers.IO) { readPickedFile(context, uri) }
                    if (picked == null) {
                        attachError = strings.attachTooBig
                    } else {
                        attachError = ""
                        onSendFile(picked.first, picked.second, picked.third)
                    }
                }
            }
        }
    }

    val editing = editBitmap
    if (editing != null) {
        ImageEditorScreen(
            bitmap = editing,
            onCancel = { editBitmap = null },
            onSend = { png ->
                editBitmap = null
                onSendFile("annotated-" + editName, "image/png", png)
            },
        )
        return
    }

    // The laptop already typed the transcript; mirror it here without re-sending.
    LaunchedEffect(heard) {
        val message = heard ?: return@LaunchedEffect
        transcribing = false
        if (message.text.isNotEmpty()) {
            val next = field.text + message.text
            field = TextFieldValue(next, TextRange(next.length))
        } else if (message.error.isNotEmpty()) {
            attachError = strings.voiceFailed
        }
        onHeardConsumed()
    }

    fun toggleVoice() {
        if (voiceActive) {
            transcribing = true
            onVoiceToggle()
        } else if (micAllowed) {
            attachError = ""
            onVoiceToggle()
        } else {
            micConsent.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun mods(): List<String> = buildList {
        if (ctrl) add("ctrl")
        if (alt) add("alt")
        if (shiftState != 0) add("shift")
    }

    fun consumeModifiers() {
        ctrl = false
        alt = false
        if (shiftState == 1) shiftState = 0
    }

    fun appendToField(text: String) {
        var next = field.text + text
        if (next.length > 240) next = next.takeLast(120)
        field = TextFieldValue(next, TextRange(next.length))
    }

    // Pasted multi-line text goes to the laptop in one paste, not line by line.
    fun sendInserted(text: String) {
        if (text.isNotEmpty()) onSendText(text)
    }

    /** Mirrors the phone IME text field to the laptop in real time. */
    fun onFieldChange(value: TextFieldValue) {
        val oldText = field.text
        val newText = value.text
        if (newText == oldText) {
            field = value
            return
        }
        val edit = LiveInput.diff(oldText, newText)
        if (edit.removed > 0) onSendBack(edit.removed)
        if (edit.inserted.isNotEmpty()) sendInserted(edit.inserted)
        if (newText.length > 240) {
            val trimmed = newText.takeLast(120)
            field = TextFieldValue(trimmed, TextRange(trimmed.length))
        } else {
            field = value
        }
    }

    fun handleKey(key: KeyDef) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        when (key.kind) {
            KeyKind.CHAR, KeyKind.SPACE -> {
                val text = if (key.kind == KeyKind.SPACE) " " else key.value
                if ((ctrl || alt) && key.kind == KeyKind.CHAR) {
                    onSendKey(text.lowercase(), mods())
                    consumeModifiers()
                } else {
                    onSendText(text)
                    appendToField(text)
                    if (shiftState == 1) shiftState = 0
                }
            }
            KeyKind.BACKSPACE -> {
                onSendBack(1)
                field = TextFieldValue(LiveInput.dropLastCodePoint(field.text))
            }
            KeyKind.ENTER -> {
                onSendKey("enter", mods())
                appendToField("\n")
                ctrl = false
                alt = false
            }
            KeyKind.SPECIAL -> {
                onSendKey(key.value, mods())
                if (shiftState == 1) shiftState = 0
            }
            KeyKind.COMBO -> onSendKey(key.value, key.mods)
            KeyKind.SHIFT -> shiftState = (shiftState + 1) % 3
            KeyKind.CTRL -> ctrl = !ctrl
            KeyKind.ALT -> alt = !alt
            KeyKind.LANG -> {
                lang = if (lang == Lang.FA) Lang.EN else Lang.FA
                symbols = false
                shiftState = 0
            }
            KeyKind.SYMBOLS -> {
                symbols = !symbols
                shiftState = 0
            }
        }
    }

    LaunchedEffect(liveMode) {
        if (liveMode) {
            delay(250)
            try {
                focusRequester.requestFocus()
            } catch (_: Exception) {
            }
            keyboardController?.show()
        } else {
            keyboardController?.hide()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
            .imePadding()
    ) {
        // ------------------------------------------------------------- top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(connected)
                    Spacer(Modifier.width(8.dp))
                    val name = (state as? ConnectionState.Connected)?.serverName ?: strings.reconnecting
                    Text(
                        name.ifEmpty { strings.connectedLabel },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val statusLine = when (state) {
                    is ConnectionState.Connected -> "${strings.connectedLabel} · ${stats.latencyMs} ms · ${stats.charsSent} ${strings.chars}"
                    is ConnectionState.Reconnecting -> "${strings.reconnecting} (${strings.attempt} ${state.attempt})"
                    is ConnectionState.Connecting -> strings.connecting
                    ConnectionState.Disconnected -> strings.disconnectedLabel
                }
                Text(
                    statusLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = strings.settings)
            }
            FilledTonalButton(
                onClick = onDisconnect,
                shape = RoundedCornerShape(12.dp),
            ) {
                Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(strings.disconnect, fontSize = 12.sp)
            }
        }

        // -------------------------------------------------------- mode switch
        Ltr {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = liveMode,
                    onClick = { liveMode = true },
                    label = { Text(strings.liveTyping) },
                )
                FilterChip(
                    selected = !liveMode,
                    onClick = { liveMode = false },
                    label = { Text(strings.customKeyboard) },
                )
                Spacer(Modifier.weight(1f))
                FilterChip(
                    selected = screenSharing,
                    onClick = {
                        if (screenSharing) {
                            ScreenShareService.stop(context)
                        } else {
                            val intent = projectionManager?.createScreenCaptureIntent()
                            if (intent != null) screenConsent.launch(intent)
                        }
                    },
                    label = { Text(if (screenSharing) strings.screenSharing else strings.screenShare) },
                )
            }
        }

        if (liveMode) {
            // --------------------------------------------------- live input
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
                            if (field.text.isEmpty()) {
                                Text(
                                    strings.liveHint,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            BasicTextField(
                                value = field,
                                onValueChange = ::onFieldChange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.None),
                                maxLines = 5,
                            )
                        }
                        IconButton(onClick = ::toggleVoice) {
                            Icon(
                                if (voiceActive) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                contentDescription = if (voiceActive) strings.voiceStop else strings.voiceStart,
                                tint = if (voiceActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                            Icon(
                                Icons.Rounded.AttachFile,
                                contentDescription = strings.attach,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                if (voiceActive || transcribing) {
                    Row(
                        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .background(
                                    if (voiceActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    CircleShape,
                                ),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                voiceActive && offlineVoice -> strings.voiceListening + " · " + strings.voiceOffline
                                voiceActive -> strings.voiceListening
                                else -> strings.voiceThinking
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    Text(
                        strings.liveDescription,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                    )
                }
                if (attachError.isNotEmpty()) {
                    Text(
                        attachError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 4.dp),
                    )
                }

                // Touchpad: the empty middle of the live tab drives the laptop pointer.
                TrackpadArea(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 8.dp),
                    onMove = onSendMove,
                    onScroll = onSendScroll,
                    onClick = onSendClick,
                    onClickButton = onSendButton,
                    speed = mouseSpeed,
                )

                Ltr {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        UtilityKeys.all.forEach { key ->
                            KeyButton(
                                key = KeyDef(key.label, KeyKind.SPECIAL, key.value, repeatable = key.repeatable),
                                modifier = Modifier.weight(1f),
                                compact = true,
                                onKey = ::handleKey,
                            )
                        }
                        KeyButton(
                            key = Layouts.backspaceKey(),
                            modifier = Modifier.weight(1.2f),
                            compact = true,
                            onKey = { onSendBack(1); field = TextFieldValue(LiveInput.dropLastCodePoint(field.text)) },
                        )
                        KeyButton(
                            key = Layouts.enterKey(),
                            modifier = Modifier.weight(1.2f),
                            compact = true,
                            accent = true,
                            onKey = { onSendKey("enter", mods()); appendToField("\n"); ctrl = false; alt = false },
                        )
                    }
                }
                Ltr {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        KeyButton(
                            key = Layouts.ctrlKey(),
                            modifier = Modifier.weight(1.15f),
                            active = ctrl,
                            compact = true,
                            accent = true,
                            onKey = ::handleKey,
                        )
                        KeyButton(
                            key = Layouts.altKey(),
                            modifier = Modifier.weight(1.15f),
                            active = alt,
                            compact = true,
                            accent = true,
                            onKey = ::handleKey,
                        )
                        UtilityKeys.combos.forEach { key ->
                            KeyButton(
                                key = key,
                                modifier = Modifier.weight(1f),
                                compact = true,
                                accent = true,
                                onKey = ::handleKey,
                            )
                        }
                    }
                }
            }
        } else {
            // ------------------------------------------------- custom keyboard
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        strings.lastSent + ":",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        preview.ifEmpty { strings.nothingSent }.replace("\n", " ⏎ "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (preview.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    androidx.compose.material3.TextButton(onClick = { showLongText = true }) {
                        Text(strings.longText, fontSize = 12.sp)
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Ltr {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        UtilityKeys.all.forEach { key ->
                            KeyButton(
                                key = KeyDef(key.label, KeyKind.SPECIAL, key.value, repeatable = key.repeatable),
                                modifier = Modifier.weight(1f),
                                compact = true,
                                onKey = ::handleKey,
                            )
                        }
                    }
                }
                Ltr {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        UtilityKeys.combos.forEach { key ->
                            KeyButton(
                                key = key,
                                modifier = Modifier.weight(1f),
                                compact = true,
                                accent = true,
                                onKey = ::handleKey,
                            )
                        }
                    }
                }

                val rows = Layouts.charRows(lang, symbols, shiftState != 0)
                val rtl = lang == Lang.FA && !symbols
                ProvideDirection(if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    rows.forEachIndexed { index, row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (index == rows.lastIndex) {
                                KeyButton(
                                    key = Layouts.shiftKey(),
                                    modifier = Modifier.weight(1.5f),
                                    active = shiftState != 0,
                                    locked = shiftState == 2,
                                    compact = true,
                                    onKey = ::handleKey,
                                )
                            }
                            row.forEach { key ->
                                KeyButton(
                                    key = key,
                                    modifier = Modifier.weight(1f),
                                    compact = row.size > 10,
                                    onKey = ::handleKey,
                                )
                            }
                            if (index == rows.lastIndex) {
                                KeyButton(
                                    key = Layouts.backspaceKey(),
                                    modifier = Modifier.weight(1.5f),
                                    compact = true,
                                    onKey = ::handleKey,
                                )
                            }
                        }
                    }
                }

                Ltr {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KeyButton(
                            key = Layouts.ctrlKey(),
                            modifier = Modifier.weight(1.25f),
                            active = ctrl,
                            compact = true,
                            accent = true,
                            onKey = ::handleKey,
                        )
                        KeyButton(
                            key = Layouts.altKey(),
                            modifier = Modifier.weight(1.25f),
                            active = alt,
                            compact = true,
                            accent = true,
                            onKey = ::handleKey,
                        )
                        KeyButton(
                            key = Layouts.langKey(lang),
                            modifier = Modifier.weight(1.25f),
                            compact = true,
                            onKey = ::handleKey,
                        )
                        KeyButton(
                            key = Layouts.symbolsKey(if (symbols) "ABC" else "۱۲۳"),
                            modifier = Modifier.weight(1.25f),
                            active = symbols,
                            compact = true,
                            onKey = ::handleKey,
                        )
                        KeyButton(
                            key = Layouts.spaceKey(strings.space),
                            modifier = Modifier.weight(2.3f),
                            onKey = ::handleKey,
                        )
                        KeyButton(
                            key = Layouts.enterKey(),
                            modifier = Modifier.weight(1.5f),
                            accent = true,
                            onKey = ::handleKey,
                        )
                    }
                }
            }
        }
    }

    if (showLongText) {
        LongTextSheet(
            onDismiss = { showLongText = false },
            onSend = { text, withEnter ->
                onSendText(text)
                if (withEnter) onSendKey("enter", emptyList())
                appendToField(text.takeLast(60))
                showLongText = false
            },
        )
    }
}

@Composable
private fun Ltr(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}

@Composable
private fun ProvideDirection(direction: LayoutDirection, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides direction, content = content)
}

@Composable
private fun StatusDot(connected: Boolean) {
    val color = if (connected) Color(0xFF22C55E) else MaterialTheme.colorScheme.error
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
private fun KeyButton(
    key: KeyDef,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    locked: Boolean = false,
    accent: Boolean = false,
    compact: Boolean = false,
    onKey: (KeyDef) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = tween(durationMillis = 70),
        label = "keyScale",
    )
    val background = when {
        active -> scheme.primary
        accent -> scheme.secondaryContainer
        key.kind == KeyKind.CHAR -> scheme.surfaceContainerHighest
        else -> scheme.surfaceContainerHigh
    }
    val foreground = when {
        active -> scheme.onPrimary
        accent -> scheme.onSecondaryContainer
        else -> scheme.onSurface
    }
    LaunchedEffect(pressed) {
        if (pressed && key.repeatable) {
            delay(420)
            while (pressed) {
                onKey(key)
                delay(55)
            }
        }
    }
    Box(
        modifier = modifier
            .height(if (compact) 44.dp else 50.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .then(if (locked) Modifier.border(2.dp, scheme.tertiary, RoundedCornerShape(12.dp)) else Modifier)
            .pointerInput(key) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    try {
                        onKey(key)
                        waitForUpOrCancellation()
                    } finally {
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = key.label,
            color = foreground,
            fontSize = if (compact) 15.sp else 19.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LongTextSheet(onDismiss: () -> Unit, onSend: (String, Boolean) -> Unit) {
    val strings = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember { mutableStateOf("") }
    var withEnter by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(strings.longText, style = MaterialTheme.typography.titleLarge)
            Text(
                strings.longTextHint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 5,
                maxLines = 8,
                shape = RoundedCornerShape(16.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = withEnter, onCheckedChange = { withEnter = it })
                Spacer(Modifier.width(10.dp))
                Text(strings.sendWithEnter, style = MaterialTheme.typography.bodyLarge)
            }
            Button(
                onClick = { onSend(text, withEnter) },
                enabled = text.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(strings.send, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

// ------------------------------------------------------------------ touchpad

private const val POINTER_SCALE = 1.6f
private const val SCROLL_STEP = 14f

/**
 * The middle of the live-typing tab doubles as a laptop touchpad:
 * drag with one finger to move the pointer, tap for a left click,
 * drag/scroll with two fingers and two-finger tap for a right click.
 */
@Composable
private fun TrackpadArea(
    modifier: Modifier = Modifier,
    onMove: (Int, Int) -> Unit,
    onScroll: (Int, Int) -> Unit,
    onClick: (String) -> Unit,
    onClickButton: (String, Boolean) -> Unit,
    speed: Float = 1f,
) {
    val strings = LocalStrings.current
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(speed) {
                    awaitPointerEventScope {
                        var mode = 0 // 0 idle, 1 pointer drag, 2 two-finger scroll
                        var moved = 0f
                        var lastCentroid = Offset.Zero
                        var scrollAcc = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.any { it.isConsumed }) {
                                mode = 0
                                continue
                            }
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                if (mode == 1 && moved < 12f) onClick("left")
                                if (mode == 2 && moved < 24f) onClick("right")
                                mode = 0
                                moved = 0f
                                continue
                            }
                            val centroid = pressed.fold(Offset.Zero) { acc, c -> acc + c.position } /
                                pressed.size.toFloat()
                            if (mode == 0) {
                                mode = if (pressed.size >= 2) 2 else 1
                                lastCentroid = centroid
                                moved = 0f
                                scrollAcc = 0f
                                continue
                            }
                            if (mode == 1 && pressed.size == 1) {
                                val delta = centroid - lastCentroid
                                lastCentroid = centroid
                                moved += delta.getDistance()
                                if (delta != Offset.Zero) {
                                    onMove(
                                        (delta.x * POINTER_SCALE * speed).roundToInt(),
                                        (delta.y * POINTER_SCALE * speed).roundToInt(),
                                    )
                                }
                            } else if (mode == 2) {
                                val dy = centroid.y - lastCentroid.y
                                lastCentroid = centroid
                                moved += abs(dy)
                                scrollAcc += dy
                                while (abs(scrollAcc) >= SCROLL_STEP) {
                                    val dir = if (scrollAcc > 0) 1 else -1
                                    onScroll(dir, 0)
                                    scrollAcc -= dir * SCROLL_STEP
                                }
                            }
                        }
                    }
                },
        ) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    strings.trackpadHint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = { onClick("left") },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(strings.mouseLeft, fontSize = 12.sp)
                }
                FilledTonalButton(
                    onClick = { onClick("right") },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(strings.mouseRight, fontSize = 12.sp)
                }
                HoldButton(
                    label = strings.mouseDrag,
                    modifier = Modifier.weight(1f),
                    onDown = { onClickButton("left", true) },
                    onUp = { onClickButton("left", false) },
                )
            }
        }
    }
}

/** A button that holds the mouse button down while the finger stays on it. */
@Composable
private fun HoldButton(
    label: String,
    modifier: Modifier = Modifier,
    onDown: () -> Unit,
    onUp: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (pressed) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                onDown()
                waitForUpOrCancellation()
                pressed = false
                onUp()
            }
        },
    ) {
        Box(
            modifier = Modifier.padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (pressed) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                },
            )
        }
    }
}

// ------------------------------------------------------------ file attachment

/** Reads the picked document, refusing anything above the upload limit. */
private fun readPickedFile(context: Context, uri: Uri): Triple<String, String, ByteArray>? {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri) ?: "application/octet-stream"
    var name = "file"
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
        }
    }
    val input = runCatching { resolver.openInputStream(uri) }.getOrNull() ?: return null
    val buffer = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(64 * 1024)
    input.use { stream ->
        while (true) {
            val read = stream.read(chunk)
            if (read < 0) break
            if (buffer.size() + read > BridgeClient.MAX_FILE_BYTES) return null
            buffer.write(chunk, 0, read)
        }
    }
    val bytes = buffer.toByteArray()
    if (bytes.isEmpty()) return null
    return Triple(name, mime, bytes)
}

private fun displayNameOf(context: Context, uri: Uri): String {
    var name = "file"
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
        }
    }
    return name
}
