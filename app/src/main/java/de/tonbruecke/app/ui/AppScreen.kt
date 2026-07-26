package de.tonbruecke.app.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.tonbruecke.app.AudioDeviceItem
import de.tonbruecke.app.AudioDevices
import de.tonbruecke.app.AudioEngine
import de.tonbruecke.app.AudioService
import de.tonbruecke.app.Player
import de.tonbruecke.app.RecordFormat
import de.tonbruecke.app.RecordQuality
import de.tonbruecke.app.Recording
import de.tonbruecke.app.Recordings
import androidx.compose.foundation.Canvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun AppScreen(hasMicPermission: Boolean, onRequestPermission: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val am = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val status by AudioEngine.status.collectAsStateWithLifecycle()

    var inputs by remember { mutableStateOf(AudioDevices.inputs(am)) }
    var outputs by remember { mutableStateOf(AudioDevices.outputs(am)) }
    var selectedIn by remember { mutableStateOf(AudioDevices.systemDefaultInput) }
    var selectedOut by remember { mutableStateOf(AudioDevices.systemDefaultOutput) }
    var gain by remember { mutableStateOf(1f) }
    var volume by remember { mutableStateOf(0.8f) }
    var format by remember { mutableStateOf(RecordFormat.WAV) }
    var quality by remember { mutableStateOf(RecordQuality.standard) }
    var recordings by remember { mutableStateOf(Recordings.list(ctx)) }
    val player = remember { Player() }
    var nowPlaying by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Geraeteliste aktuell halten, wenn USB oder Bluetooth dazukommt oder verschwindet.
    DisposableEffect(Unit) {
        val cb = AudioDevices.observe(am) {
            inputs = AudioDevices.inputs(am)
            outputs = AudioDevices.outputs(am)
            if (inputs.none { it.id == selectedIn.id }) selectedIn = AudioDevices.systemDefaultInput
            if (outputs.none { it.id == selectedOut.id }) selectedOut = AudioDevices.systemDefaultOutput
        }
        onDispose {
            am.unregisterAudioDeviceCallback(cb)
            player.stop()
        }
    }

    LaunchedEffect(status.message) {
        status.message?.let { notice = it; AudioEngine.clearMessage() }
    }

    // Wichtig: in Ereignisbehandlungen immer AudioEngine.status.value lesen.
    // `status` ist der Stand der letzten Darstellung und noch nicht
    // nachgezogen, wenn hier gerade eben etwas umgeschaltet wurde.
    //
    // Oeffnen, Schliessen und Abschliessen der Datei koennen mehrere Sekunden
    // dauern - bei Bluetooth das Warten auf die Freisprechstrecke, bei MP3 das
    // Ausspielen des Rests. Deshalb laeuft all das auf einem Hintergrund-Thread.
    suspend fun ensureChain(monitor: Boolean): Boolean {
        if (!hasMicPermission) {
            onRequestPermission()
            return false
        }
        if (AudioEngine.status.value.chainOpen) return true
        busy = true
        val err = try {
            withContext(Dispatchers.IO) {
                AudioEngine.openChain(ctx, selectedIn, selectedOut, monitor)
            }
        } catch (t: Throwable) {
            "Der Eingang liess sich nicht öffnen: ${t.message}"
        } finally {
            busy = false
        }
        if (err != null) {
            notice = err
            return false
        }
        return try {
            AudioService.start(ctx)
            true
        } catch (t: Throwable) {
            withContext(Dispatchers.IO) { AudioEngine.closeChain(ctx) }
            notice = "Der Hintergrunddienst liess sich nicht starten: ${t.message}"
            false
        }
    }

    suspend fun closeIfIdle() {
        val live = AudioEngine.status.value
        if (!live.recording && !live.monitoring) {
            AudioService.stop(ctx)
            withContext(Dispatchers.IO) { AudioEngine.closeChain(ctx) }
        }
    }

    fun stopAndCollect() {
        scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { AudioEngine.stopRecording() }
                recordings = withContext(Dispatchers.IO) { Recordings.list(ctx) }
                closeIfIdle()
            } catch (t: Throwable) {
                notice = "Die Aufnahme liess sich nicht sauber beenden: ${t.message}"
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Ton.Chassis)
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item { Header(running = status.chainOpen, recording = status.recording) }

            item {
                Panel(label = "Signalweg") {
                    DevicePicker(
                        label = "Eingang",
                        items = inputs,
                        selected = selectedIn,
                        enabled = !status.chainOpen,
                        onSelect = { selectedIn = it }
                    )
                    Spacer(Modifier.height(12.dp))
                    DevicePicker(
                        label = "Ausgang für die Live-Wiedergabe",
                        items = outputs,
                        selected = selectedOut,
                        enabled = !status.chainOpen,
                        onSelect = { selectedOut = it }
                    )
                    val hint = AudioEngine.latencyHint(selectedOut)
                    if (hint != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            hint,
                            color = Ton.Lamp,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                    if (status.chainOpen) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Geräte lassen sich erst wieder wechseln, wenn die Kette geschlossen ist.",
                            color = Ton.InkMuted,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            item {
                Panel(label = "Aufnahme") {
                    Picker(
                        label = "Dateiformat",
                        items = RecordFormat.values().toList(),
                        selected = format,
                        enabled = !status.recording,
                        title = { it.label },
                        subtitle = { it.note },
                        onSelect = { format = it }
                    )
                    if (format.compressed) {
                        Spacer(Modifier.height(12.dp))
                        Picker(
                            label = "Datenrate",
                            items = RecordQuality.values().toList(),
                            selected = quality,
                            enabled = !status.recording,
                            title = { it.label },
                            subtitle = { it.note },
                            onSelect = { quality = it }
                        )
                    }
                    if (status.recording) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Das Format lässt sich erst wieder wechseln, wenn die Aufnahme beendet ist.",
                            color = Ton.InkMuted,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    } else if (format == RecordFormat.MP3 && status.chainOpen && status.sampleRate in 1..31999) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Bei ${status.sampleRate / 1000} kHz begrenzt das MP3-Verfahren die " +
                                "Datenrate auf höchstens 160 kbit/s.",
                            color = Ton.Lamp,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }

            item {
                Panel(label = "Pegel") {
                    SegmentMeter(status.peakLeft)
                    Spacer(Modifier.height(6.dp))
                    SegmentMeter(if (status.channelCount == 2) status.peakRight else status.peakLeft)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        if (status.chainOpen)
                            "${status.sampleRate / 1000} kHz · " +
                                (if (status.channelCount == 2) "Stereo" else "Mono") + " · 16 Bit"
                        else "bereit",
                        color = Ton.InkMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        formatTime(status.elapsedMs),
                        style = Numerals,
                        maxLines = 1,
                        color = if (status.recording) Ton.Signal else Ton.Ink
                    )
                    if (status.droppedChunks > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Live-Ausgabe hinkt nach (${status.droppedChunks} Blöcke verworfen). " +
                                "Die Aufnahmedatei bleibt davon unberührt.",
                            color = Ton.InkMuted,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }

            item {
                Panel(label = "Steuerung") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RecordButton(recording = status.recording, enabled = !busy) {
                            if (AudioEngine.status.value.recording) {
                                stopAndCollect()
                            } else {
                                scope.launch {
                                    if (ensureChain(monitor = AudioEngine.status.value.monitoring)) {
                                        withContext(Dispatchers.IO) {
                                            AudioEngine.startRecording(
                                                Recordings.dir(ctx), format, quality
                                            )
                                        }?.let { notice = it }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.width(18.dp))
                        val running = status.currentFile
                        Column {
                            Text(
                                when {
                                    busy -> "Einen Moment"
                                    status.recording -> "Nimmt auf"
                                    else -> "Aufnahme starten"
                                },
                                color = Ton.Ink,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                when {
                                    busy && selectedIn.isBluetoothSco ->
                                        "verbindet das Bluetooth-Mikrofon"
                                    busy -> "Eingang wird geöffnet"
                                    running != null -> running
                                    else -> buildString {
                                        append("speichert als ")
                                        append(format.label)
                                        if (format.compressed) append(", ${quality.label}")
                                    }
                                },
                                color = Ton.InkMuted,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Live auf den Lautsprecher", color = Ton.Ink)
                            Text(
                                "gibt den Eingang sofort auf dem gewählten Ausgang aus",
                                color = Ton.InkMuted,
                                fontSize = 12.sp,
                                lineHeight = 15.sp
                            )
                        }
                        Switch(
                            checked = status.monitoring,
                            enabled = !busy,
                            onCheckedChange = { on ->
                                scope.launch {
                                    if (on) {
                                        if (ensureChain(monitor = true)) {
                                            AudioEngine.setMonitoring(true)
                                        }
                                    } else {
                                        AudioEngine.setMonitoring(false)
                                        busy = true
                                        try { closeIfIdle() } finally { busy = false }
                                    }
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Ton.Chassis,
                                checkedTrackColor = Ton.Lamp
                            )
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    Knob(
                        label = "Eingangsverstärkung",
                        value = gain,
                        range = 0.25f..4f,
                        readout = String.format(Locale.GERMANY, "%.2f×", gain)
                    ) { gain = it; AudioEngine.inputGain = it }

                    Knob(
                        label = "Wiedergabelautstärke",
                        value = volume,
                        range = 0f..1f,
                        readout = "${(volume * 100).toInt()} %"
                    ) { volume = it; AudioEngine.monitorVolume = it }
                }
            }

            item {
                Text(
                    "Aufnahmen",
                    style = Eyebrow,
                    color = Ton.InkMuted,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (recordings.isEmpty()) {
                item {
                    Text(
                        "Noch nichts aufgenommen. Wähle einen Eingang und tippe auf den roten Knopf.",
                        color = Ton.InkMuted,
                        fontSize = 13.sp
                    )
                }
            }

            items(recordings, key = { it.name }) { rec ->
                RecordingRow(
                    rec = rec,
                    isPlaying = nowPlaying == rec.name,
                    onPlay = {
                        nowPlaying = player.toggle(rec.file) { nowPlaying = null }
                    },
                    onShare = { Recordings.share(ctx, rec.file) },
                    onDelete = {
                        if (nowPlaying == rec.name) { player.stop(); nowPlaying = null }
                        Recordings.delete(rec.file)
                        recordings = Recordings.list(ctx)
                    }
                )
            }
        }

        notice?.let {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Ton.PanelEdge)
                    .clickable { notice = null }
                    .padding(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(it, color = Ton.Ink, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
    }
}

// ------------------------------------------------------------------ Bausteine

@Composable
private fun Header(running: Boolean, recording: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(
                    when {
                        recording -> Ton.Signal
                        running -> Ton.MeterLow
                        else -> Ton.PanelEdge
                    }
                )
        )
        Spacer(Modifier.width(10.dp))
        Text("TONBRÜCKE", style = Eyebrow, color = Ton.Ink)
        Spacer(Modifier.weight(1f))
        Text(
            when {
                recording -> "AUFNAHME"
                running -> "OFFEN"
                else -> "GESTOPPT"
            },
            style = Eyebrow,
            color = if (recording) Ton.Signal else Ton.InkMuted
        )
    }
}

@Composable
private fun Panel(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Ton.Panel)
            .border(1.dp, Ton.PanelEdge, RoundedCornerShape(14.dp))
            .padding(16.dp)
    ) {
        Text(label.uppercase(), style = Eyebrow, color = Ton.InkMuted)
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun DevicePicker(
    label: String,
    items: List<AudioDeviceItem>,
    selected: AudioDeviceItem,
    enabled: Boolean,
    onSelect: (AudioDeviceItem) -> Unit
) {
    Picker(
        label = label,
        items = items,
        selected = selected,
        enabled = enabled,
        title = { it.name },
        subtitle = { if (it.isSystemDefault) null else it.kind },
        onSelect = onSelect
    )
}

/** Ein Auswahlfeld im Stil der Geräteliste: Titel gross, Erläuterung klein darunter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Picker(
    label: String,
    items: List<T>,
    selected: T,
    enabled: Boolean,
    title: (T) -> String,
    subtitle: (T) -> String?,
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, color = Ton.InkMuted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        ExposedDropdownMenuBox(
            expanded = expanded && enabled,
            onExpandedChange = { if (enabled) expanded = !expanded }
        ) {
            OutlinedTextField(
                value = title(selected),
                onValueChange = {},
                readOnly = true,
                enabled = enabled,
                singleLine = true,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
            )
            ExposedDropdownMenu(
                expanded = expanded && enabled,
                onDismissRequest = { expanded = false }
            ) {
                items.forEach { item ->
                    val sub = subtitle(item)
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(title(item), color = Ton.Ink)
                                if (sub != null) {
                                    Text(sub, color = Ton.InkMuted, fontSize = 11.sp)
                                }
                            }
                        },
                        onClick = {
                            onSelect(item)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

/**
 * Signaturelement: eine segmentierte Pegelkette wie an einem Hardware-Rekorder.
 * Diskrete Segmente statt weichem Balken, damit sich Übersteuerung sofort ablesen lässt.
 */
@Composable
private fun SegmentMeter(peak: Float) {
    val segments = 28
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp)
    ) {
        val gap = 3f
        val w = (size.width - gap * (segments - 1)) / segments
        val lit = (peak.coerceIn(0f, 1f) * segments).toInt()
        for (i in 0 until segments) {
            val t = i / (segments - 1f)
            val base = when {
                t < 0.7f -> Ton.MeterLow
                t < 0.88f -> Ton.MeterMid
                else -> Ton.MeterHigh
            }
            val color = if (i < lit) base else lerp(base, Ton.Chassis, 0.88f)
            drawRect(
                color = color,
                topLeft = Offset(i * (w + gap), 0f),
                size = Size(w, size.height)
            )
        }
    }
}

@Composable
private fun RecordButton(recording: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(Ton.PanelEdge)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(if (recording) 26.dp else 44.dp)
                .clip(if (recording) RoundedCornerShape(5.dp) else CircleShape)
                .background(if (enabled) Ton.Signal else lerp(Ton.Signal, Ton.Chassis, 0.55f))
        )
    }
}

@Composable
private fun Knob(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    readout: String,
    onChange: (Float) -> Unit
) {
    Column(Modifier.padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = Ton.InkMuted, fontSize = 12.sp)
            Text(readout, color = Ton.Ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun RecordingRow(
    rec: Recording,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ton.Panel)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onPlay) {
            Icon(
                if (isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Wiedergabe stoppen" else "Abspielen",
                tint = Ton.Lamp
            )
        }
        Column(Modifier.weight(1f)) {
            Text(rec.name, color = Ton.Ink, fontSize = 13.sp, maxLines = 1)
            Text(
                "${rec.dateLabel} · ${rec.sizeLabel}",
                color = Ton.InkMuted,
                fontSize = 11.sp
            )
        }
        IconButton(onClick = onShare) {
            Icon(Icons.Filled.Share, contentDescription = "Teilen", tint = Ton.InkMuted)
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, contentDescription = "Löschen", tint = Ton.InkMuted)
        }
    }
}

private fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val tenths = (ms % 1000) / 100
    return String.format(Locale.GERMANY, "%02d:%02d.%d", minutes, seconds, tenths)
}
