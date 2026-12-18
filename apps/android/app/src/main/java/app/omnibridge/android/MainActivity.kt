package app.omnibridge.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

private val light = lightColorScheme(
    primary = Color(0xFF5946DB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEBE8FF),
    secondaryContainer = Color(0xFFE6F1FF),
    secondary = Color(0xFF3567BA),
    background = Color(0xFFF7F8FC),
    surface = Color.White,
    surfaceContainerHigh = Color.White,
    onSurface = Color(0xFF171B31),
    onSurfaceVariant = Color(0xFF626981),
    outlineVariant = Color(0xFFE3E6F0),
)

private val dark = darkColorScheme(
    primary = Color(0xFFB8AEFF),
    onPrimary = Color(0xFF201453),
    primaryContainer = Color(0xFF312D56),
    secondaryContainer = Color(0xFF233451),
    secondary = Color(0xFF94BEFF),
    background = Color(0xFF11121B),
    surface = Color(0xFF1B1D29),
    surfaceContainerHigh = Color(0xFF232534),
    onSurface = Color(0xFFF1F2FD),
    onSurfaceVariant = Color(0xFFACB1CA),
    outlineVariant = Color(0xFF303343),
)

internal enum class Panel { Name, Settings, Privacy, Pairing }

private enum class Appearance(val label: Int) {
    System(R.string.theme_system), Light(R.string.theme_light), Dark(R.string.theme_dark)
}

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        val store = PairingStore(this)
        if (store.paired && !store.paused && hasLocalAccess() && !SyncService.state.value.active) {
            SyncService.start(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = getSharedPreferences("display", MODE_PRIVATE)
        val store = PairingStore(this)
        setContent {
            var name by rememberSaveable { mutableStateOf(preferences.getString("name", "").orEmpty()) }
            var appearance by rememberSaveable {
                mutableStateOf(Appearance.entries.find {
                    it.name == preferences.getString("theme", null)
                } ?: Appearance.System)
            }
            var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
            val useDark = when (appearance) {
                Appearance.System -> isSystemInDarkTheme()
                Appearance.Light -> false
                Appearance.Dark -> true
            }
            LaunchedEffect(useDark) {
                val style = SystemBarStyle.auto(0, 0) { useDark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            MaterialTheme(colorScheme = if (useDark) dark else light) {
                val battery = rememberBattery()
                val current by SyncService.state.collectAsState()
                val paired = store.paired
                val link = if (paired && !current.active && current.message == R.string.unpaired) {
                    LinkState(message = if (hasLocalAccess()) R.string.paused else R.string.lan_required)
                } else current
                DeviceScreen(name, useDark, battery, link, paired) { panel = it }
                val close = { panel = null }
                when (panel) {
                    Panel.Name -> NameDialog(name, close) {
                        preferences.edit { putString("name", it) }
                        name = it
                        close()
                    }
                    Panel.Settings -> AppearanceDialog(appearance, close) {
                        preferences.edit { putString("theme", it.name) }
                        appearance = it
                    }
                    Panel.Privacy -> InfoDialog(R.string.privacy, R.string.privacy_content, close)
                    Panel.Pairing -> PairingDialog(link, paired, close)
                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun NameDialog(name: String, close: () -> Unit, save: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf(name) }
    val clean = displayName(draft)
    val invalid = draft.isNotEmpty() && clean == null
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (name.isEmpty()) R.string.name_phone else R.string.rename_phone)) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                label = { Text(stringResource(R.string.name_label)) },
                isError = invalid,
                supportingText = { Text(stringResource(if (invalid) R.string.name_error else R.string.name_help)) },
            )
        },
        confirmButton = {
            TextButton(enabled = clean != null, onClick = { clean?.let(save) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun AppearanceDialog(current: Appearance, close: () -> Unit, select: (Appearance) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.appearance)) },
        text = {
            Column(Modifier.selectableGroup()) {
                Appearance.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().selectable(
                            selected = option == current,
                            role = Role.RadioButton,
                            onClick = { select(option) },
                        ).padding(vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        RadioButton(selected = option == current, onClick = null)
                        Text(stringResource(option.label))
                    }
                }
            }
        },
        confirmButton = { DoneButton(close) },
    )
}

@Composable
private fun InfoDialog(title: Int, message: Int, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(message)) },
        confirmButton = { DoneButton(close) },
    )
}

@Composable
private fun DoneButton(close: () -> Unit) {
    TextButton(onClick = close) { Text(stringResource(R.string.done)) }
}
