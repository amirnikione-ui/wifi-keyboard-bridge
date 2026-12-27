package ir.wkb.bridge.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    langCode: String,
    themeCode: String,
    inputMode: String,
    mouseSpeed: Float,
    onSelectLang: (String) -> Unit,
    onSelectTheme: (String) -> Unit,
    onSelectInputMode: (String) -> Unit,
    onSelectMouseSpeed: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(strings.settings, style = MaterialTheme.typography.titleLarge)

            Text(strings.theme, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = themeCode == "system", onClick = { onSelectTheme("system") }, label = { Text(strings.themeSystem) })
                FilterChip(selected = themeCode == "light", onClick = { onSelectTheme("light") }, label = { Text(strings.themeLight) })
                FilterChip(selected = themeCode == "dark", onClick = { onSelectTheme("dark") }, label = { Text(strings.themeDark) })
            }

            Text(strings.language, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = langCode == "fa", onClick = { onSelectLang("fa") }, label = { Text("فارسی") })
                FilterChip(selected = langCode == "en", onClick = { onSelectLang("en") }, label = { Text("English") })
            }

            Text(strings.mouseSpeed, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "0.4×",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = mouseSpeed,
                    onValueChange = onSelectMouseSpeed,
                    valueRange = 0.4f..2.5f,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text(
                    "2.5×",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    String.format(java.util.Locale.US, "%.1f×", mouseSpeed),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            Text(strings.pasteMode, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column {
                val options = listOf(
                    "auto" to strings.pasteAuto,
                    "ctrl+v" to strings.pasteCtrlV,
                    "ctrl+shift+v" to strings.pasteTerminal,
                    "keystrokes" to strings.pasteKeystrokes,
                )
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectInputMode(value) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = inputMode == value, onClick = { onSelectInputMode(value) })
                        Spacer(Modifier.width(4.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                Text(
                    strings.pasteModeHint + " · " + strings.inputModeServerHint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
