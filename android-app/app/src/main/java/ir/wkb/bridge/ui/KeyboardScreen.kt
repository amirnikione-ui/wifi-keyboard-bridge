package ir.wkb.bridge.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.wkb.bridge.core.ConnectionState
import ir.wkb.bridge.core.LinkStats
import kotlinx.coroutines.delay

@Composable
fun KeyboardScreen(
    state: ConnectionState,
    stats: LinkStats,
    onSendText: (String) -> Unit,
    onSendBack: (Int) -> Unit,
    onSendKey: (String, List<String>) -> Unit,
    onDisconnect: () -> Unit,
    onOpenSettings: () -> Unit,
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

    fun sendInserted(text: String, withMods: List<String> = emptyList()) {
        val parts = text.split("\n")
        parts.forEachIndexed { index, part ->
            if (part.isNotEmpty()) onSendText(part)
            if (index < parts.lastIndex) onSendKey("enter", withMods)
        }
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
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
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
                }
                Text(
                    strings.liveDescription,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
                )

                Spacer(Modifier.weight(1f))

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
