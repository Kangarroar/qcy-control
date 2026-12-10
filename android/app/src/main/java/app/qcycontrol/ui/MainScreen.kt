package app.qcycontrol.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.qcycontrol.UiState
import app.qcycontrol.protocol.NoiseControl
import app.qcycontrol.protocol.Touch
import kotlin.math.roundToInt

class Actions(
    val refresh: () -> Unit,
    val noiseMode: (Int) -> Unit,
    val scene: (Int) -> Unit,
    val level: (Int) -> Unit,
    val gameMode: (Boolean) -> Unit,
    val wear: (Boolean) -> Unit,
    val promptVolume: (Int) -> Unit,
    val sleepMode: (Boolean) -> Unit,
    val touch: (key: Int, action: Int) -> Unit,
    val multipoint: (Boolean) -> Unit,
    val ldac: (Boolean) -> Unit,
    val messageShown: () -> Unit,
    val controlAnywhere: (Boolean) -> Unit,
)

/** Material 3 layout: large collapsing app bar, pull to refresh, cards of list items, snackbars for errors. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(ui: UiState, actions: Actions) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(ui.message) {
        if (ui.message.isNotEmpty()) {
            snackbar.showSnackbar(ui.message)
            actions.messageShown()
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(ui.device.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = ui.busy && ui.connected,
            onRefresh = { if (ui.canControl) actions.refresh() },
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Status(ui)
                // Unless control-anywhere is on, nothing is shown until the buds play through this phone.
                if (ui.connected || ui.controlAnywhere) {
                    BatteryCard(ui)
                    Section("Noise control")
                    NoiseCard(ui, actions)
                    Section("Behaviour")
                    BehaviourCard(ui, actions)
                    Section("Touch controls")
                    TouchCard(ui, actions)
                    Section("Connection")
                    ConnectionCard(ui, actions)
                    Section("Sounds")
                    SoundsCard(ui, actions)
                }
                Section("App")
                SectionCard(PaddingValues(vertical = 4.dp)) {
                    SwitchItem(
                        "Control from any device",
                        ui.controlAnywhere,
                        enabled = true,
                        onChange = actions.controlAnywhere,
                        supporting = "Even while the buds play on another device",
                    )
                }
                ui.device.firmware?.let {
                    Text(
                        "Firmware $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Status(ui: UiState) = Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.padding(start = 4.dp, bottom = 16.dp),
) {
    Box(
        Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(if (ui.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
    )
    Spacer(Modifier.width(8.dp))
    Text(ui.status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Section(title: String) = Text(
    title,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp),
)

@Composable
private fun SectionCard(contentPadding: PaddingValues = PaddingValues(16.dp), content: @Composable ColumnScope.() -> Unit) = Card(
    modifier = Modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.large,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
) {
    Column(Modifier.padding(contentPadding), content = content)
}

// ── Battery ────────────────────────────────────────────────────────────────

@Composable
private fun BatteryCard(ui: UiState) = SectionCard {
    val b = ui.device.battery
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryItem("Left", b.left, b.leftCharging, Modifier.weight(1f))
        BatteryItem("Right", b.right, b.rightCharging, Modifier.weight(1f))
        BatteryItem("Case", b.case, b.caseCharging, Modifier.weight(1f))
    }
}

@Composable
private fun BatteryItem(label: String, level: Int?, charging: Boolean, modifier: Modifier) = Column(modifier) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(level?.let { "$it%" } ?: "—", style = MaterialTheme.typography.headlineMedium)
    LinearProgressIndicator(
        progress = { (level ?: 0) / 100f },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
        color = if (level != null && level < 20) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        strokeCap = StrokeCap.Round,
    )
    Text(
        if (charging) "Charging" else "",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ── Noise control ──────────────────────────────────────────────────────────

private val scenes = listOf(5 to "Adaptive", 1 to "Indoor", 2 to "Commute", 3 to "Noisy", 4 to "Wind")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoiseCard(ui: UiState, actions: Actions) = SectionCard {
    val noise = ui.device.noise
    val modes = listOf(NoiseControl.MODE_OFF to "Off", NoiseControl.MODE_ANC to "ANC", NoiseControl.MODE_TRANSPARENCY to "Transparency")

    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, (mode, label) ->
            SegmentedButton(
                selected = noise?.mode == mode,
                onClick = { actions.noiseMode(mode) },
                enabled = ui.canControl,
                shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                icon = {}, // "Transparency" needs the room
            ) { Text(label, maxLines = 1) }
        }
    }

    if (noise?.isAnc == true) {
        Label("Scene")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            scenes.forEach { (scene, label) ->
                FilterChip(
                    selected = noise.scene == scene,
                    onClick = { actions.scene(scene) },
                    enabled = ui.canControl,
                    label = { Text(label) },
                )
            }
        }
    }

    val steps = noise?.levelCount ?: 0
    if (steps > 0) {
        Label("Strength")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            repeat(steps) { index ->
                SegmentedButton(
                    selected = noise?.level == index,
                    onClick = { actions.level(index) },
                    enabled = ui.canControl,
                    shape = SegmentedButtonDefaults.itemShape(index, steps),
                    icon = {},
                ) { Text("${index + 1}") }
            }
        }
    }
}

@Composable
private fun Label(text: String) = Text(
    text,
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
)

// ── Switch rows ────────────────────────────────────────────────────────────

@Composable
private fun SwitchItem(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    supporting: String? = null,
) = ListItem(
    headlineContent = { Text(title) },
    supportingContent = supporting?.let { { Text(it) } },
    trailingContent = { Switch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
)

@Composable
private fun ItemDivider() = HorizontalDivider(Modifier.padding(horizontal = 16.dp))

@Composable
private fun BehaviourCard(ui: UiState, actions: Actions) = SectionCard(PaddingValues(vertical = 4.dp)) {
    SwitchItem("Game mode", ui.device.gameMode == true, ui.canControl && ui.device.gameMode != null, actions.gameMode)
    ItemDivider()
    SwitchItem("Wear detection", ui.device.wear?.enabled == true, ui.canControl && ui.device.wear != null, actions.wear)
    ItemDivider()
    SwitchItem(
        "Sleep mode",
        ui.device.sleepMode == true,
        ui.canControl && ui.device.sleepMode != null,
        actions.sleepMode,
        supporting = "Disables touch controls",
    )
}

@Composable
private fun ConnectionCard(ui: UiState, actions: Actions) = SectionCard(PaddingValues(vertical = 4.dp)) {
    // Both restart the earbuds to apply, so the link drops for ~10 s.
    SwitchItem(
        "Multipoint",
        ui.device.multipoint == true,
        ui.canControl && ui.device.multipoint != null,
        actions.multipoint,
        supporting = "Restarts the buds",
    )
    ItemDivider()
    SwitchItem(
        "LDAC",
        ui.device.ldac == true,
        ui.canControl && ui.device.ldac != null,
        actions.ldac,
        supporting = "Restarts the buds",
    )
}

// ── Touch controls ─────────────────────────────────────────────────────────

@Composable
private fun TouchCard(ui: UiState, actions: Actions) = SectionCard {
    val map = ui.device.touchMap
    val enabled = ui.canControl && map != null
    Touch.GESTURES.forEachIndexed { index, gesture ->
        if (index > 0) Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TouchPicker("Left ${gesture.label.lowercase()}", map, gesture.left, enabled, actions, Modifier.weight(1f))
            TouchPicker("Right ${gesture.label.lowercase()}", map, gesture.right, enabled, actions, Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TouchPicker(label: String, map: ByteArray?, key: Int, enabled: Boolean, actions: Actions, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val current = map?.let { Touch.actionOf(it, key) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = Touch.label(current),
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label, maxLines = 1) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for ((action, name) in Touch.ACTIONS) {
                DropdownMenuItem(
                    text = {
                        Text(name, color = if (action == current) MaterialTheme.colorScheme.primary else Color.Unspecified)
                    },
                    onClick = {
                        expanded = false
                        if (action != current) actions.touch(key, action)
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}

// ── Sounds ─────────────────────────────────────────────────────────────────

@Composable
private fun SoundsCard(ui: UiState, actions: Actions) = SectionCard {
    val max = ui.device.promptVolumeMax
    val reported = ui.device.promptVolume
    // Local value while dragging; snaps back to what the earbuds report afterwards.
    var dragging by remember { mutableFloatStateOf(-1f) }
    val shown = if (dragging >= 0) dragging else (reported ?: 0).toFloat()

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Prompt volume", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            "${shown.roundToInt()} / $max",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Slider(
        value = shown,
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            val value = dragging.roundToInt()
            dragging = -1f
            if (value != reported) actions.promptVolume(value)
        },
        valueRange = 0f..max.toFloat(),
        steps = (max - 1).coerceAtLeast(0),
        enabled = ui.canControl && reported != null,
        colors = SliderDefaults.colors(
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
            disabledActiveTickColor = Color.Transparent,
            disabledInactiveTickColor = Color.Transparent,
        ),
        modifier = Modifier.padding(top = 4.dp),
    )
}
