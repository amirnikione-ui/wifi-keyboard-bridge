package ir.wkb.bridge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ir.wkb.bridge.core.ConnectionState
import ir.wkb.bridge.core.LinkStats

/** The organised hub: connection status on top, every feature in one menu. */
@Composable
fun HomeScreen(
    state: ConnectionState,
    stats: LinkStats,
    onOpenTyping: () -> Unit,
    onOpenVoice: () -> Unit,
    onOpenConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenSettings: () -> Unit,
    bubbleOn: Boolean,
    onToggleBubble: (Boolean) -> Unit,
    screenSharing: Boolean,
    onToggleScreenShare: (Boolean) -> Unit,
    notice: String,
) {
    val strings = LocalStrings.current
    val connected = state is ConnectionState.Connected
    val serverName = (state as? ConnectionState.Connected)?.serverName.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    strings.appName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    if (connected) "${strings.connectedLabel} · ${stats.latencyMs} ms"
                    else strings.homeNotConnected,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = strings.settings)
            }
        }

        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                if (connected) {
                    Text(strings.homeConnectedTo, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(serverName.ifEmpty { strings.connectedLabel }, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${stats.charsSent} ${strings.chars}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(onClick = onDisconnect, shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.disconnect)
                    }
                } else {
                    Text(strings.homeNotConnected, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(onClick = onOpenConnect, shape = RoundedCornerShape(12.dp)) {
                        Text(strings.homeConnect)
                    }
                }
            }
        }

        Text(strings.homeTools, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Keyboard,
                title = strings.cardLiveTyping,
                hint = strings.cardLiveTypingHint,
                onClick = onOpenTyping,
            )
            ToolCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Mic,
                title = strings.cardVoice,
                hint = strings.cardVoiceHint,
                onClick = onOpenVoice,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.TouchApp,
                title = strings.cardBubble,
                hint = strings.cardBubbleHint,
                checked = bubbleOn,
                onChecked = onToggleBubble,
            )
            ToolCard(
                modifier = Modifier.weight(1f),
                icon = Icons.Rounded.Cast,
                title = strings.cardScreenShare,
                hint = strings.cardScreenShareHint,
                checked = screenSharing,
                onChecked = onToggleScreenShare,
            )
        }
        if (notice.isNotEmpty()) {
            Text(
                notice,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ToolCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    hint: String,
    onClick: (() -> Unit)? = null,
    checked: Boolean? = null,
    onChecked: ((Boolean) -> Unit)? = null,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier.clickable { if (onClick != null) onClick() else onChecked?.invoke(!(checked ?: false)) },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                if (checked != null && onChecked != null) {
                    Spacer(Modifier.weight(1f))
                    Switch(checked = checked, onCheckedChange = onChecked)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
