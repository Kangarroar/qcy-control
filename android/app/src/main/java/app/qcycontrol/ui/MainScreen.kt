package app.qcycontrol.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qcycontrol.UiState
import app.qcycontrol.protocol.NoiseControl
import kotlin.math.roundToInt

class Actions(
    val refresh: () -> Unit,
    val noiseMode: (Int) -> Unit,
    val scene: (Int) -> Unit,
    val level: (Int) -> Unit,
    val gameMode: (Boolean) -> Unit,
    val wear: (Boolean) -> Unit,
    val promptVolume: (Int) -> Unit,
    val multipoint: (Boolean) -> Unit,
    val ldac: (Boolean) -> Unit,
)

@Composable
fun MainScreen(ui: UiState, actions: Actions) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.Bg)
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Header(ui, actions)
            BatteryCard(ui)
            Section("Noise control")
            NoiseCard(ui, actions)
            Section("Behaviour")
            BehaviourCard(ui, actions)
            Section("Connection")
            ConnectionCard(ui, actions)
            Section("Sounds")
            SoundsCard(ui, actions)
            if (ui.message.isNotEmpty()) {
                Text(ui.message, color = Palette.Warn, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
            }
            ui.device.firmware?.let {
                Text("Firmware $it", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(6.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Header(ui: UiState, actions: Actions) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 8.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(ui.device.name, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = Palette.Fg)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (ui.connected) Palette.Accent else Palette.Muted),
                )
                Spacer(Modifier.width(8.dp))
                Text(ui.status, color = Palette.Muted, fontSize = 13.sp)
            }
        }
        TextButton(onClick = actions.refresh, enabled = ui.canControl && !ui.busy) { Text("Refresh") }
    }
}

@Composable
private fun Section(title: String) = Text(
    title,
    color = Palette.Muted,
    fontSize = 13.sp,
    fontWeight = FontWeight.SemiBold,
    modifier = Modifier.padding(start = 8.dp, top = 6.dp, bottom = 8.dp),
)

@Composable
private fun QcyCard(content: @Composable ColumnScope.() -> Unit) = Card(
    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
    shape = MaterialTheme.shapes.large,
    colors = CardDefaults.cardColors(containerColor = Palette.Card),
) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), content = content)
}

// ── Battery ────────────────────────────────────────────────────────────────

@Composable
private fun BatteryCard(ui: UiState) = QcyCard {
    val b = ui.device.battery
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BatteryItem("Left", b.left, b.leftCharging, Modifier.weight(1f))
        BatteryItem("Right", b.right, b.rightCharging, Modifier.weight(1f))
        BatteryItem("Case", b.case, b.caseCharging, Modifier.weight(1f))
    }
}

@Composable
private fun BatteryItem(label: String, level: Int?, charging: Boolean, modifier: Modifier) = Column(modifier) {
    Text(label, color = Palette.Muted, fontSize = 13.sp)
    Text(level?.let { "$it%" } ?: "—", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = Palette.Fg)
    LinearProgressIndicator(
        progress = { (level ?: 0) / 100f },
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp).height(5.dp),
        color = if (level != null && level < 20) Palette.Warn else Palette.Accent,
        trackColor = Palette.Track,
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
    Text(if (charging) "Charging" else "", color = Palette.Muted, fontSize = 12.sp)
}

// ── Noise control ──────────────────────────────────────────────────────────

private val scenes = listOf(5 to "Adaptive", 1 to "Indoor", 2 to "Commute", 3 to "Noisy", 4 to "Wind")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun NoiseCard(ui: UiState, actions: Actions) = QcyCard {
    val noise = ui.device.noise
    val modes = listOf(NoiseControl.MODE_OFF to "Off", NoiseControl.MODE_ANC to "ANC", NoiseControl.MODE_TRANSPARENCY to "Transparency")

    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, (mode, label) ->
            SegmentedButton(
                selected = noise?.mode == mode,
                onClick = { actions.noiseMode(mode) },
                enabled = ui.canControl,
                shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                icon = {},
                colors = segmentColors(),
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
                    shape = MaterialTheme.shapes.small,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Palette.Inset,
                        labelColor = Palette.Muted,
                        selectedContainerColor = Palette.Accent,
                        selectedLabelColor = Palette.OnAccent,
                    ),
                    border = null,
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
                    colors = segmentColors(),
                ) { Text("${index + 1}") }
            }
        }
    }
}

@Composable
private fun segmentColors() = SegmentedButtonDefaults.colors(
    activeContainerColor = Palette.Accent,
    activeContentColor = Palette.OnAccent,
    activeBorderColor = Palette.Track,
    inactiveContainerColor = Palette.Inset,
    inactiveContentColor = Palette.Muted,
    inactiveBorderColor = Palette.Track,
)

@Composable
private fun Label(text: String) =
    Text(text, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 2.dp, top = 16.dp, bottom = 8.dp))

// ── Behaviour ──────────────────────────────────────────────────────────────

@Composable
private fun BehaviourCard(ui: UiState, actions: Actions) = QcyCard {
    SwitchRow(
        title = "Game mode",
        subtitle = "Lower audio latency",
        checked = ui.device.gameMode == true,
        enabled = ui.canControl && ui.device.gameMode != null,
        onChange = actions.gameMode,
    )
    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Palette.Track)
    SwitchRow(
        title = "Wear detection",
        subtitle = "Pause when a bud comes out",
        checked = ui.device.wear?.enabled == true,
        enabled = ui.canControl && ui.device.wear != null,
        onChange = actions.wear,
    )
}

// Both settings restart the earbuds to apply, so the link drops for ~10 s.
@Composable
private fun ConnectionCard(ui: UiState, actions: Actions) = QcyCard {
    SwitchRow(
        title = "Multipoint",
        subtitle = "Stay connected to two devices · buds restart",
        checked = ui.device.multipoint == true,
        enabled = ui.canControl && ui.device.multipoint != null,
        onChange = actions.multipoint,
    )
    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Palette.Track)
    SwitchRow(
        title = "LDAC",
        subtitle = "Hi-res codec · buds restart",
        checked = ui.device.ldac == true,
        enabled = ui.canControl && ui.device.ldac != null,
        onChange = actions.ldac,
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.Fg, fontSize = 15.sp)
            Text(subtitle, color = Palette.Muted, fontSize = 13.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Palette.OnAccent,
                checkedTrackColor = Palette.Accent,
                uncheckedThumbColor = Palette.Muted,
                uncheckedTrackColor = Palette.Track,
                uncheckedBorderColor = Palette.Track,
            ),
        )
    }

// ── Sounds ─────────────────────────────────────────────────────────────────

@Composable
private fun SoundsCard(ui: UiState, actions: Actions) = QcyCard {
    val max = ui.device.promptVolumeMax
    val reported = ui.device.promptVolume
    // Local value while dragging; snaps back to what the earbuds report afterwards.
    var dragging by remember { mutableFloatStateOf(-1f) }
    val shown = if (dragging >= 0) dragging else (reported ?: 0).toFloat()

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Prompt volume", color = Palette.Fg, fontSize = 15.sp)
            Text("Voice prompts and tones", color = Palette.Muted, fontSize = 13.sp)
        }
        Text("${shown.roundToInt()} / $max", color = Palette.Muted, fontSize = 13.sp)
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
            inactiveTrackColor = Palette.Track,
        ),
        modifier = Modifier.padding(top = 4.dp),
    )
}
