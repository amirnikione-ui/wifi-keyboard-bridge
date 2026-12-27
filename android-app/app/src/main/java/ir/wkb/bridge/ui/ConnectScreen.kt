package ir.wkb.bridge.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ir.wkb.bridge.core.ConnectionState
import ir.wkb.bridge.core.DiscoveredServer
import ir.wkb.bridge.core.LinkStats
import ir.wkb.bridge.core.PairedDevice
import ir.wkb.bridge.core.Protocol

@Composable
fun ConnectScreen(
    state: ConnectionState,
    stats: LinkStats,
    servers: List<DiscoveredServer>,
    devices: List<PairedDevice>,
    darkTheme: Boolean,
    onScanQr: () -> Unit,
    onConnectDevice: (PairedDevice) -> Unit,
    onForget: (String) -> Unit,
    onManualConnect: (host: String, port: Int, code: String) -> Unit,
    logLines: List<String>,
    onOpenSettings: () -> Unit,
    onToggleTheme: () -> Unit,
) {
    val strings = LocalStrings.current
    var showManual by remember { mutableStateOf(false) }
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(Protocol.DEFAULT_PORT.toString()) }
    var manualCode by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // ------------------------------------------------------------ header
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Keyboard,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(strings.appName, style = MaterialTheme.typography.headlineSmall)
                Text(
                    strings.tagline,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleTheme) {
                Icon(
                    if (darkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                    contentDescription = strings.theme,
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = strings.settings)
            }
        }

        // ------------------------------------------------------ status card
        StatusCard(state = state, stats = stats)

        // -------------------------------------------------------- scan QR
        Button(
            onClick = onScanQr,
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp),
            shape = RoundedCornerShape(20.dp),
            enabled = state !is ConnectionState.Connecting && state !is ConnectionState.Reconnecting,
        ) {
            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Text(strings.scanQr, style = MaterialTheme.typography.titleMedium)
        }
        Text(
            strings.scanQrHint,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        // ------------------------------------------------- discovered servers
        SectionTitle(strings.discovered)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                if (servers.isEmpty()) {
                    Text(
                        strings.noDiscovered,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    servers.forEach { server ->
                        val paired = devices.firstOrNull {
                            it.host == server.host && it.port == server.port
                        } ?: devices.firstOrNull {
                            it.fingerprint == server.fingerprint && server.fingerprint.isNotEmpty()
                        }
                        ServerRow(
                            server = server,
                            isPaired = paired != null,
                            onClick = {
                                if (paired != null) {
                                    onConnectDevice(paired.copy(host = server.host, port = server.port))
                                } else {
                                    manualHost = server.host
                                    manualPort = server.port.toString()
                                    manualCode = ""
                                    showManual = true
                                }
                            },
                        )
                    }
                }
            }
        }

        // --------------------------------------------------- saved devices
        SectionTitle(strings.savedDevices)
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                if (devices.isEmpty()) {
                    Text(
                        strings.noSaved,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    devices.forEach { device ->
                        DeviceRow(
                            device = device,
                            onClick = { onConnectDevice(device) },
                            onForget = { onForget(device.id) },
                        )
                    }
                }
            }
        }

        // ----------------------------------------------------- manual connect
        OutlinedButton(
            onClick = {
                manualHost = ""
                manualPort = Protocol.DEFAULT_PORT.toString()
                manualCode = ""
                showManual = true
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(strings.manualConnect)
        }
        if (logLines.isNotEmpty()) {
            val clipboard = LocalClipboardManager.current
            SectionTitle(strings.connectionLog)
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            strings.connectionLog,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(logLines.joinToString("\n")))
                        }) { Text(strings.copyLog) }
                    }
                    logLines.takeLast(8).forEach { line ->
                        Text(
                            line,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    if (showManual) {
        AlertDialog(
            onDismissRequest = { showManual = false },
            title = { Text(strings.manualConnect) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        strings.manualHint,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = manualHost,
                        onValueChange = { manualHost = it.trim() },
                        label = { Text(strings.host) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = manualPort,
                        onValueChange = { manualPort = it.filter(Char::isDigit).take(5) },
                        label = { Text(strings.port) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = manualCode,
                        onValueChange = { manualCode = it.filter(Char::isDigit).take(6) },
                        label = { Text(strings.pairingCode) },
                        supportingText = { Text(strings.pairingCodeHint) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = manualHost.isNotBlank(),
                    onClick = {
                        val port = manualPort.toIntOrNull() ?: Protocol.DEFAULT_PORT
                        onManualConnect(manualHost, port, manualCode)
                        showManual = false
                    },
                ) { Text(strings.connect) }
            },
            dismissButton = {
                TextButton(onClick = { showManual = false }) { Text(strings.cancel) }
            },
        )
    }
}

@Composable
private fun StatusCard(state: ConnectionState, stats: LinkStats) {
    val strings = LocalStrings.current
    val scheme = MaterialTheme.colorScheme
    val containerColor = when (state) {
        is ConnectionState.Connected -> scheme.primaryContainer
        is ConnectionState.Connecting, is ConnectionState.Reconnecting -> scheme.surfaceContainerHigh
        else -> scheme.surfaceContainer
    }
    val contentColor = when (state) {
        is ConnectionState.Connected -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot(active = state is ConnectionState.Connected)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    when (state) {
                        is ConnectionState.Connected -> {
                            Text(
                                "${strings.connectedLabel} · ${state.serverName.ifEmpty { "${state.host}:${state.port}" }}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "${state.host}:${state.port}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                color = contentColor.copy(alpha = 0.75f),
                            )
                        }
                        is ConnectionState.Connecting -> {
                            Text(strings.connecting, style = MaterialTheme.typography.titleMedium)
                            Text(state.target, style = MaterialTheme.typography.bodyMedium, color = contentColor.copy(alpha = 0.75f))
                        }
                        is ConnectionState.Reconnecting -> {
                            Text(strings.reconnecting, style = MaterialTheme.typography.titleMedium)
                            Text("${strings.attempt} ${state.attempt}", style = MaterialTheme.typography.bodyMedium, color = contentColor.copy(alpha = 0.75f))
                        }
                        ConnectionState.Disconnected -> {
                            Text(strings.disconnectedLabel, style = MaterialTheme.typography.titleMedium)
                            Text(strings.readyHint, style = MaterialTheme.typography.bodyMedium, color = contentColor.copy(alpha = 0.75f))
                        }
                    }
                }
                if (state is ConnectionState.Connecting || state is ConnectionState.Reconnecting) {
                    CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                }
            }
            AnimatedVisibility(visible = state is ConnectionState.Connected) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("${strings.latency}: ${stats.latencyMs} ms", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun PulsingDot(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "dot")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    val color = if (active) Color(0xFF22C55E) else MaterialTheme.colorScheme.outline
    Box(
        modifier = Modifier
            .size(12.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = if (active) alpha else 0.7f))
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

@Composable
private fun ServerRow(server: DiscoveredServer, isPaired: Boolean, onClick: () -> Unit) {
    val strings = LocalStrings.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Icon(
            Icons.Rounded.Wifi,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(server.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${server.host}:${server.port}" + if (isPaired) " · ${strings.pairedBadge}" else "",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalButton(onClick = onClick, shape = RoundedCornerShape(12.dp)) {
            Text(strings.connect, fontSize = 13.sp)
        }
    }
}

@Composable
private fun DeviceRow(device: PairedDevice, onClick: () -> Unit, onForget: () -> Unit) {
    val strings = LocalStrings.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(
            Icons.Rounded.Keyboard,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                device.serverName.ifEmpty { device.name },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${device.host}:${device.port}",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalButton(
            onClick = onClick,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.filledTonalButtonColors(),
        ) { Text(strings.connect, fontSize = 13.sp) }
        IconButton(onClick = onForget) {
            Icon(
                Icons.Rounded.Delete,
                contentDescription = strings.forget,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
