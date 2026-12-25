package de.tonbruecke.app.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.tonbruecke.app.AudioDeviceItem
import de.tonbruecke.app.AudioDevices
import de.tonbruecke.app.AudioEngine
import de.tonbruecke.app.AudioService
import de.tonbruecke.app.KnownDevices
import de.tonbruecke.app.Player
import de.tonbruecke.app.RecordFormat
import de.tonbruecke.app.RecordQuality
import de.tonbruecke.app.Recording
import de.tonbruecke.app.Recordings
import de.tonbruecke.app.VoiceSettings
import de.tonbruecke.app.VoiceStrength
import de.tonbruecke.app.Waveform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val WAVE_BUCKETS = 320

@Composable
fun AppScreen(hasMicPermission: Boolean, onRequestPermission: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val am = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val status by AudioEngine.status.collectAsStateWithLifecycle()

    var inputs by remember { mutableStateOf(AudioDevices.inputs(ctx, am)) }
    var outputs by remember { mutableStateOf(AudioDevices.outputs(ctx, am)) }
    var selectedIn by remember { mutableStateOf(AudioDevices.systemDefaultInput) }
    var selectedOut by remember { mutableStateOf(AudioDevices.systemDefaultOutput) }
    var gain by remember { mutableStateOf(1f) }
    var volume by remember { mutableStateOf(0.8f) }
    var format by remember { mutableStateOf(RecordFormat.WAV) }
    var quality by remember { mutableStateOf(RecordQuality.standard) }
    var voice by remember { mutableStateOf(AudioEngine.voiceSettings) }
    var recordings by remember { mutableStateOf(Recordings.list(ctx)) }

    val player = remember { Player() }
    var openRecording by remember { mutableStateOf<String?>(null) }
    var playingName by remember { mutableStateOf<String?>(null) }
    var playPos by remember { mutableStateOf(0) }
    var playDur by remember { mutableStateOf(0) }
    var waveform by remember { mutableStateOf(FloatArray(0)) }
    var waveLoading by remember { mutableStateOf(false) }

    var pendingDelete by remember { mutableStateOf<Recording?>(null) }
    var renaming by remember { mutableStateOf<Recording?>(null) }
    var renameText by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }

    var notice by remember { mutableStateOf<String?>(null) }
    var busyCount by remember { mutableStateOf(0) }
    val busy = busyCount > 0
    var resumed by remember { mutableStateOf(false) }

    val hasRemembered = inputs.any { !it.online } || outputs.any { !it.online }

    fun refreshDevices() {
        val ins = AudioDevices.inputs(ctx, am)
        val outs = AudioDevices.outputs(ctx, am)
        inputs = ins
        outputs = outs
        // Auswahl behalten, auch wenn das Gerät gerade offline ist – genau
        // dafür merkt die App sich Geräte.
        selectedIn = ins.firstOrNull { it.key == selectedIn.key } ?: AudioDevices.systemDefaultInput
        selectedOut = outs.firstOrNull { it.key == selectedOut.key } ?: AudioDevices.systemDefaultOutput
    }

    DisposableEffect(Unit) {
        val appCtx = ctx.applicationContext
        val cb = AudioDevices.observe(am) { refreshDevices() }
        onDispose {
            am.unregisterAudioDeviceCallback(cb)
            player.stop()
            // Mikrofon nicht offen lassen, wenn der Bildschirm verschwindet
            // und weder Aufnahme noch Live-Ausgabe laufen.
            val live = AudioEngine.status.value
            if (live.chainOpen && !live.recording && !live.monitoring) {
                Thread({ AudioEngine.closeChain(appCtx) }, "tonbruecke-close").start()
            }
        }
    }

    LaunchedEffect(status.message) {
        status.message?.let { notice = it; AudioEngine.clearMessage() }
    }

    LifecycleResumeEffect(Unit) {
        resumed = true
        onPauseOrDispose {
            resumed = false
            // Direkt hier schliessen, nicht über einen Umweg: bei
            // ausgeschaltetem Bildschirm läuft die Darstellung nicht mehr,
            // und das Mikrofon bliebe sonst offen.
            val live = AudioEngine.status.value
            if (live.chainOpen && !live.recording && !live.monitoring) {
                val appCtx = ctx.applicationContext
                AudioService.stop(appCtx)
                Thread({ AudioEngine.closeChain(appCtx) }, "tonbruecke-pause").start()
            }
        }
    }

    // Wichtig: in Ereignisbehandlungen immer AudioEngine.status.value lesen.
    // `status` ist der Stand der letzten Darstellung und noch nicht nachgezogen,
    // wenn hier gerade eben etwas umgeschaltet wurde.
    //
    // Öffnen, Schließen und Abschließen der Datei können mehrere Sekunden
    // dauern – bei Bluetooth das Warten auf die Freisprechstrecke, bei MP3 das
    // Ausspielen des Rests. Deshalb läuft all das auf einem Hintergrund-Thread.
    suspend fun ensureChain(monitor: Boolean, background: Boolean): Boolean {
        if (!hasMicPermission) {
            onRequestPermission()
            return false
        }
        if (!AudioEngine.status.value.chainOpen) {
            busyCount++
            val err = try {
                withContext(Dispatchers.IO) {
                    AudioEngine.openChain(ctx, selectedIn, selectedOut, monitor)
                }
            } catch (t: Throwable) {
                "Der Eingang ließ sich nicht öffnen: ${t.message}"
            } finally {
                busyCount--
            }
            if (err != null) {
                notice = err
                return false
            }
        }
        if (background) {
            try {
                AudioService.start(ctx)
            } catch (t: Throwable) {
                notice = "Der Hintergrunddienst ließ sich nicht starten: ${t.message}"
                return false
            }
        }
        return true
    }

    /**
     * Schließt die Kette nur, wenn sie wirklich niemand mehr braucht. Solange
     * die App offen ist, bleibt sie für die Pegelanzeige stehen.
     */
    suspend fun closeIfIdle() {
        val live = AudioEngine.status.value
        if (live.recording || live.monitoring) return
        AudioService.stop(ctx)
        if (resumed && hasMicPermission) return
        withContext(Dispatchers.IO) { AudioEngine.closeChain(ctx) }
    }

    // Pegelanzeige, solange die App im Vordergrund ist. Beim Verlassen gibt die
    // App das Mikrofon wieder frei, sofern nichts läuft.
    LaunchedEffect(resumed, hasMicPermission, status.chainOpen) {
        if (resumed && hasMicPermission && !status.chainOpen && !busy) {
            delay(250)
            if (!AudioEngine.status.value.chainOpen) {
                busyCount++
                try {
                    withContext(Dispatchers.IO) {
                        AudioEngine.openChain(ctx, selectedIn, selectedOut, false)
                    }
                } catch (_: Throwable) {
                    // Pegelanzeige ist Beiwerk – hier nicht mit Meldungen stören.
                } finally {
                    busyCount--
                }
            }
        } else if (!resumed) {
            val live = AudioEngine.status.value
            if (live.chainOpen && !live.recording && !live.monitoring) {
                AudioService.stop(ctx)
                withContext(Dispatchers.IO) { AudioEngine.closeChain(ctx) }
            }
        }
    }

    /** Nach einem Gerätewechsel die Kette neu aufbauen, falls sie offen ist. */
    fun applyDeviceChange() {
        scope.launch {
            val live = AudioEngine.status.value
            if (!live.chainOpen || live.recording) return@launch
            val wasMonitoring = live.monitoring
            busyCount++
            try {
                withContext(Dispatchers.IO) { AudioEngine.closeChain(ctx) }
            } finally {
                busyCount--
            }
            ensureChain(monitor = wasMonitoring, background = wasMonitoring)
            if (wasMonitoring) AudioEngine.setMonitoring(true)
        }
    }

    fun stopAndCollect() {
        scope.launch {
            busyCount++
            try {
                withContext(Dispatchers.IO) { AudioEngine.stopRecording() }
                recordings = withContext(Dispatchers.IO) { Recordings.list(ctx) }
                closeIfIdle()
            } catch (t: Throwable) {
                notice = "Die Aufnahme ließ sich nicht sauber beenden: ${t.message}"
            } finally {
                busyCount--
            }
        }
    }

    // Hüllkurve der geöffneten Aufnahme laden.
    LaunchedEffect(openRecording) {
        waveform = FloatArray(0)
        val name = openRecording ?: return@LaunchedEffect
        val rec = recordings.firstOrNull { it.name == name } ?: return@LaunchedEffect
        waveLoading = true
        val peaks = try {
            withContext(Dispatchers.IO) { Waveform.peaks(rec.file, WAVE_BUCKETS) }
        } catch (_: Throwable) {
            FloatArray(0)
        }
        if (openRecording == name) waveform = peaks
        waveLoading = false
    }

    // Abspielposition mitführen, solange eine Aufnahme geöffnet ist.
    LaunchedEffect(openRecording) {
        if (openRecording == null) return@LaunchedEffect
        while (true) {
            playPos = player.positionMs
            playDur = player.durationMs
            if (playingName != null && !player.isPlaying && player.loaded == null) {
                playingName = null
            }
            delay(60)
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
                        enabled = !status.recording && !busy,
                        onSelect = { selectedIn = it; applyDeviceChange() }
                    )
                    Spacer(Modifier.height(12.dp))
                    DevicePicker(
                        label = "Ausgang für die Live-Wiedergabe",
                        items = outputs,
                        selected = selectedOut,
                        enabled = !status.recording && !busy,
                        onSelect = { selectedOut = it; applyDeviceChange() }
                    )

                    val hint = AudioEngine.latencyHint(selectedOut)
                    if (hint != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(hint, color = Ton.Lamp, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                    if (status.inputWaiting) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "„${selectedIn.name}“ ist noch nicht da. Die Tonbrücke nimmt es " +
                                "automatisch, sobald es sich verbindet.",
                            color = Ton.Lamp,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                    if (status.outputWaiting) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "„${selectedOut.name}“ ist gerade nicht erreichbar. Die Live-Ausgabe " +
                                "wartet darauf – es wird kein anderer Lautsprecher genommen. " +
                                "Die Aufnahme läuft unverändert weiter.",
                            color = Ton.Lamp,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                    if (status.recording) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Während der Aufnahme lässt sich das Gerät nicht wechseln.",
                            color = Ton.InkMuted,
                            fontSize = 12.sp
                        )
                    }
                    if (hasRemembered) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Gemerkte Geräte vergessen",
                            color = Ton.InkMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable {
                                KnownDevices.forgetAll(ctx)
                                refreshDevices()
                            }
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
                    } else if (format == RecordFormat.MP3 && status.chainOpen &&
                        status.sampleRate in 1..31999
                    ) {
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
                Panel(label = "Stimme") {
                    val setVoice: (VoiceSettings) -> Unit = {
                        voice = it
                        AudioEngine.voiceSettings = it
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Stimme aufbereiten", color = Ton.Ink)
                            Text(
                                "Trittschall weg, Klang geformt, Zischlaute gezähmt, " +
                                    "Lautstärke ausgeglichen",
                                color = Ton.InkMuted,
                                fontSize = 12.sp,
                                lineHeight = 15.sp
                            )
                        }
                        Switch(
                            checked = voice.enabled,
                            onCheckedChange = { setVoice(voice.copy(enabled = it)) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Ton.Chassis,
                                checkedTrackColor = Ton.Lamp
                            )
                        )
                    }

                    if (voice.enabled) {
                        Spacer(Modifier.height(14.dp))
                        Picker(
                            label = "Stärke",
                            items = VoiceStrength.values().toList(),
                            selected = voice.strength,
                            enabled = true,
                            title = { it.label },
                            subtitle = { it.note },
                            onSelect = { setVoice(voice.copy(strength = it)) }
                        )
                        Spacer(Modifier.height(12.dp))
                        Picker(
                            label = "Trittschallfilter",
                            items = listOf(75, 85, 100, 110),
                            selected = voice.highPassHz,
                            enabled = true,
                            title = { "$it Hz" },
                            subtitle = { highPassNote(it) },
                            onSelect = { setVoice(voice.copy(highPassHz = it)) }
                        )
                        Spacer(Modifier.height(6.dp))
                        ToggleLine("Zischlaute zähmen", voice.deEsser) {
                            setVoice(voice.copy(deEsser = it))
                        }
                        ToggleLine("Dynamik ausgleichen", voice.compressor) {
                            setVoice(voice.copy(compressor = it))
                        }
                        ToggleLine("Pausen beruhigen", voice.expander) {
                            setVoice(voice.copy(expander = it))
                        }
                        ToggleLine("Lautheit angleichen", voice.targetLufs != null) {
                            setVoice(voice.copy(targetLufs = if (it) -16.0 else null))
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Die Aufbereitung wirkt auf die Aufnahme und auf die Live-Ausgabe. " +
                                "Das unbearbeitete Original wird nicht zusätzlich gespeichert — " +
                                "für einen Vergleich einmal mit und einmal ohne aufnehmen.",
                            color = Ton.InkMuted,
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
                        when {
                            status.chainOpen ->
                                "${status.sampleRate / 1000} kHz · " +
                                    (if (status.channelCount == 2) "Stereo" else "Mono") +
                                    " · 16 Bit"
                            !hasMicPermission -> "Mikrofon nicht erlaubt"
                            else -> "bereit"
                        },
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
                                    val monitoring = AudioEngine.status.value.monitoring
                                    if (ensureChain(monitor = monitoring, background = true)) {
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
                                        if (ensureChain(monitor = true, background = true)) {
                                            AudioEngine.setMonitoring(true)
                                        }
                                    } else {
                                        AudioEngine.setMonitoring(false)
                                        busyCount++
                                        try { closeIfIdle() } finally { busyCount-- }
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
                    expanded = openRecording == rec.name,
                    isPlaying = playingName == rec.name && player.isPlaying,
                    peaks = if (openRecording == rec.name) waveform else FloatArray(0),
                    loadingPeaks = openRecording == rec.name && waveLoading,
                    positionMs = if (playingName == rec.name) playPos else 0,
                    durationMs = if (playingName == rec.name) playDur else 0,
                    onOpen = {
                        openRecording = if (openRecording == rec.name) null else rec.name
                    },
                    onPlayPause = {
                        playingName = player.toggle(rec.file) { playingName = null }
                        if (playingName == null) notice = "Diese Aufnahme lässt sich nicht abspielen."
                        openRecording = rec.name
                    },
                    onSeek = { fraction ->
                        if (playingName == rec.name && playDur > 0) {
                            player.seekTo((fraction * playDur).toInt())
                            playPos = player.positionMs
                        }
                    },
                    onShare = { Recordings.share(ctx, rec.file) },
                    onRename = {
                        renaming = rec
                        renameText = Recordings.baseName(rec.file)
                        renameError = null
                    },
                    onDelete = { pendingDelete = rec }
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

    // ------------------------------------------------------------- Rückfragen

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Ton.Panel,
            titleContentColor = Ton.Ink,
            textContentColor = Ton.InkMuted,
            title = { Text("Aufnahme löschen?") },
            text = {
                Text(
                    "„${target.name}“ wird endgültig gelöscht. " +
                        "Das lässt sich nicht rückgängig machen."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (playingName == target.name) {
                        player.stop()
                        playingName = null
                    }
                    if (openRecording == target.name) openRecording = null
                    val ok = Recordings.delete(target.file)
                    if (!ok) notice = "„${target.name}“ ließ sich nicht löschen."
                    recordings = Recordings.list(ctx)
                    pendingDelete = null
                }) {
                    Text("Löschen", color = Ton.Signal)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Abbrechen", color = Ton.InkMuted)
                }
            }
        )
    }

    renaming?.let { target ->
        AlertDialog(
            onDismissRequest = { renaming = null; renameError = null },
            containerColor = Ton.Panel,
            titleContentColor = Ton.Ink,
            textContentColor = Ton.InkMuted,
            title = { Text("Aufnahme umbenennen") },
            text = {
                Column {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it; renameError = null },
                        singleLine = true,
                        isError = renameError != null,
                        label = { Text("Name") }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        renameError ?: "Die Endung .${target.file.extension} bleibt erhalten.",
                        color = if (renameError != null) Ton.Signal else Ton.InkMuted,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val wasOpen = openRecording == target.name
                    if (playingName == target.name) {
                        player.stop()
                        playingName = null
                    }
                    val problem = Recordings.rename(target.file, renameText)
                    if (problem != null) {
                        renameError = problem
                    } else {
                        if (wasOpen) openRecording = null
                        recordings = Recordings.list(ctx)
                        renameError = null
                        renaming = null
                    }
                }) {
                    Text("Umbenennen", color = Ton.Lamp)
                }
            },
            dismissButton = {
                TextButton(onClick = { renaming = null; renameError = null }) {
                    Text("Abbrechen", color = Ton.InkMuted)
                }
            }
        )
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
        title = { if (it.online || it.isSystemDefault) it.name else "${it.name} (offline)" },
        subtitle = {
            when {
                it.isSystemDefault -> null
                !it.online -> "${it.kind} · wird genutzt, sobald es sich verbindet"
                else -> it.kind
            }
        },
        onSelect = onSelect
    )
}

/** Ein Auswahlfeld im Stil der Geräteliste: Titel groß, Erläuterung klein darunter. */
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

/** Hüllkurve einer Aufnahme mit Abspielmarke; Tippen und Ziehen springt. */
@Composable
private fun WaveView(peaks: FloatArray, progress: Float, onSeek: (Float) -> Unit) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .pointerInput(peaks.size) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat()
                    if (w > 0f) onSeek((offset.x / w).coerceIn(0f, 1f))
                }
            }
            .pointerInput(peaks.size) {
                detectHorizontalDragGestures { change, _ ->
                    val w = size.width.toFloat()
                    if (w > 0f) onSeek((change.position.x / w).coerceIn(0f, 1f))
                }
            }
    ) {
        if (peaks.isEmpty()) return@Canvas
        val mid = size.height / 2f
        val barGap = 1.5f
        val barWidth = ((size.width - barGap * (peaks.size - 1)) / peaks.size).coerceAtLeast(0.6f)
        val played = (progress.coerceIn(0f, 1f) * peaks.size).toInt()
        for (i in peaks.indices) {
            val h = (peaks[i].coerceIn(0f, 1f) * (size.height - 6f)).coerceAtLeast(2f)
            val x = i * (barWidth + barGap)
            if (x > size.width) break
            drawRect(
                color = if (i <= played) Ton.Lamp else lerp(Ton.Ink, Ton.Chassis, 0.62f),
                topLeft = Offset(x, mid - h / 2f),
                size = Size(barWidth, h)
            )
        }
        val headX = progress.coerceIn(0f, 1f) * size.width
        drawRect(
            color = Ton.Signal,
            topLeft = Offset(headX - 1f, 0f),
            size = Size(2f, size.height)
        )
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
    expanded: Boolean,
    isPlaying: Boolean,
    peaks: FloatArray,
    loadingPeaks: Boolean,
    positionMs: Int,
    durationMs: Int,
    onOpen: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Float) -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ton.Panel)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPlayPause) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Anhalten" else "Abspielen",
                    tint = Ton.Lamp
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onOpen() }
            ) {
                Text(rec.name, color = Ton.Ink, fontSize = 13.sp, maxLines = 1)
                Text(
                    "${rec.dateLabel} · ${rec.sizeLabel}",
                    color = Ton.InkMuted,
                    fontSize = 11.sp
                )
            }
            IconButton(onClick = onRename) {
                Icon(Icons.Filled.Edit, contentDescription = "Umbenennen", tint = Ton.InkMuted)
            }
            IconButton(onClick = onShare) {
                Icon(Icons.Filled.Share, contentDescription = "Teilen", tint = Ton.InkMuted)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = "Löschen", tint = Ton.InkMuted)
            }
        }

        if (expanded) {
            Spacer(Modifier.height(8.dp))
            when {
                peaks.isNotEmpty() -> {
                    val progress = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f
                    WaveView(peaks = peaks, progress = progress, onSeek = onSeek)
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            formatClock(positionMs.toLong()),
                            color = Ton.InkMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            formatClock(durationMs.toLong()),
                            color = Ton.InkMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                loadingPeaks -> Text(
                    "Wellenform wird gelesen …",
                    color = Ton.InkMuted,
                    fontSize = 12.sp
                )
                else -> Text(
                    "Für diese Datei lässt sich keine Wellenform anzeigen.",
                    color = Ton.InkMuted,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ToggleLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Ton.Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ton.Chassis,
                checkedTrackColor = Ton.Lamp
            )
        )
    }
}

private fun highPassNote(hz: Int): String = when (hz) {
    75 -> "tiefe Männerstimmen"
    85 -> "Standard, passt fast immer"
    100 -> "höhere Stimmen"
    else -> "viel Rumpeln im Raum"
}

private fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val tenths = (ms % 1000) / 100
    return String.format(Locale.GERMANY, "%02d:%02d.%d", minutes, seconds, tenths)
}

private fun formatClock(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.GERMANY, "%02d:%02d", totalSeconds / 60, totalSeconds % 60)
}
