package de.tonbruecke.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Haelt die Aufnahmekette offen: liest vom gewaehlten Eingang und schreibt den
 * Ton parallel in eine WAV-Datei und auf den gewaehlten Ausgang.
 *
 * Prozessweiter Singleton, damit UI und Vordergrund-Dienst denselben Zustand sehen.
 */
object AudioEngine {

    private const val TAG = "AudioEngine"

    data class Status(
        val chainOpen: Boolean = false,
        val recording: Boolean = false,
        val monitoring: Boolean = false,
        val sampleRate: Int = 0,
        val channelCount: Int = 0,
        val elapsedMs: Long = 0,
        val peakLeft: Float = 0f,
        val peakRight: Float = 0f,
        val clipped: Boolean = false,
        val droppedChunks: Long = 0,
        val currentFile: String? = null,
        /** Das gewaehlte Mikrofon ist gerade nicht angeschlossen. */
        val inputWaiting: Boolean = false,
        /** Der gewaehlte Lautsprecher ist gerade nicht erreichbar. */
        val outputWaiting: Boolean = false,
        val message: String? = null
    )

    /**
     * Nimmt die Bloecke vom Mikrofon entgegen und schreibt sie auf einem eigenen
     * Thread weg. Damit kostet eine rechenintensive Kodierung wie MP3 keine Zeit
     * im Lesetakt des Mikrofons.
     */
    private class WriterPump(
        private val target: RecordingWriter,
        private val sampleRate: Int,
        private val channels: Int
    ) {
        // rund vier Sekunden Vorlauf bei 20-ms-Bloecken
        private val queue = ArrayBlockingQueue<ByteArray>(200)
        private val bytesPerFrame = 2 * maxOf(1, channels)

        @Volatile private var accepting = true
        @Volatile private var submittedFrames = 0L
        @Volatile private var closedCleanly = false
        @Volatile var failure: String? = null
            private set

        // Muss nach allen Feldern stehen: der Thread laeuft sofort los und
        // wuerde sonst auf noch nicht gesetzte Werte treffen.
        private val thread = Thread({ drain() }, "tonbruecke-writer").apply {
            priority = Thread.NORM_PRIORITY + 1
            start()
        }

        fun durationMs(): Long =
            if (sampleRate <= 0) 0 else submittedFrames * 1000 / sampleRate

        fun submit(data: ByteArray, length: Int) {
            if (!accepting) return
            if (queue.offer(data.copyOf(length))) {
                submittedFrames += length / bytesPerFrame
            } else if (failure == null) {
                failure = "Die Kodierung kommt nicht hinterher. Versuch es mit " +
                    "einer niedrigeren Datenrate oder nimm als WAV auf."
            }
        }

        /**
         * Beendet den Thread und gibt die fertige Datei zurueck. Geschlossen
         * wird die Datei im Schreib-Thread selbst - haetten wir das hier
         * gemacht, koennte gleichzeitig noch geschrieben werden.
         *
         * Laeuft ggf. mehrere Sekunden (MP3 muss den Rest ausspielen), gehoert
         * also nicht auf den Oberflaechen-Thread.
         */
        fun finish(): File? {
            accepting = false
            thread.join()
            return if (closedCleanly) target.file else null
        }

        private fun drain() {
            try {
                while (true) {
                    val chunk = try {
                        queue.poll(100, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        null
                    }
                    if (chunk == null) {
                        if (!accepting) break
                        continue
                    }
                    try {
                        target.write(chunk, chunk.size)
                    } catch (t: Throwable) {
                        Log.e(TAG, "Schreiben fehlgeschlagen", t)
                        failure = "Schreiben fehlgeschlagen: ${t.message}"
                        accepting = false
                        queue.clear()
                        break
                    }
                }
            } finally {
                try {
                    target.close()
                    closedCleanly = true
                } catch (t: Throwable) {
                    Log.e(TAG, "Datei schliessen fehlgeschlagen", t)
                    if (failure == null) {
                        failure = "Die Datei konnte nicht sauber abgeschlossen " +
                            "werden: ${t.message}"
                    }
                }
            }
        }
    }

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Eingangsverstaerkung, 1.0 = unveraendert. */
    @Volatile var inputGain: Float = 1.0f

    /**
     * Sprachaufbereitung. Wirkt auf das, was aufgenommen UND live ausgegeben
     * wird. Aenderungen greifen beim naechsten Block.
     */
    @Volatile var voiceSettings: VoiceSettings = VoiceSettings()

    /** Lautstaerke der Live-Ausgabe, 0.0 bis 1.0. */
    @Volatile var monitorVolume: Float = 0.8f
        set(value) {
            field = value.coerceIn(0f, 1f)
            synchronized(trackLock) {
                try { track?.setVolume(field) } catch (_: Throwable) {}
            }
        }

    /** Schuetzt das Austauschen der Live-Ausgabe gegen Oeffnen und Schliessen. */
    private val trackLock = Any()

    /** Verhindert, dass zwei Threads gleichzeitig oeffnen oder schliessen. */
    private val lifecycleLock = Any()

    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var track: AudioTrack? = null
    private var worker: Thread? = null
    private var watchdog: Thread? = null
    private val pump = AtomicReference<WriterPump?>(null)

    /** Der Track, in den der Lese-Thread gerade schreibt - nie freigeben. */
    private val trackInUse = AtomicReference<AudioTrack?>(null)

    @Volatile private var active = false
    @Volatile private var monitorOn = false
    @Volatile private var scoRequested = false
    @Volatile private var savedAudioMode: Int? = null

    // Was der Nutzer gewaehlt hat - auch wenn das Geraet gerade fehlt.
    @Volatile private var appContext: Context? = null
    @Volatile private var desiredInput: AudioDeviceItem = AudioDevices.systemDefaultInput
    @Volatile private var desiredOutput: AudioDeviceItem = AudioDevices.systemDefaultOutput
    @Volatile private var appliedInputId: Int? = null
    @Volatile private var appliedOutputId: Int? = null
    @Volatile private var inputRetries = 0
    @Volatile private var outputReady = false
    @Volatile private var currentRate = 0
    @Volatile private var currentChannels = 0

    private val candidateRates = intArrayOf(48000, 44100, 32000, 16000)

    // ---------------------------------------------------------------- Kette

    /**
     * Oeffnet Eingang und Ausgang. Gibt eine Fehlermeldung zurueck oder null bei Erfolg.
     */
    fun openChain(
        context: Context,
        input: AudioDeviceItem,
        output: AudioDeviceItem,
        monitor: Boolean
    ): String? = synchronized(lifecycleLock) {
        openChainLocked(context, input, output, monitor)
    }

    @SuppressLint("MissingPermission")
    private fun openChainLocked(
        context: Context,
        input: AudioDeviceItem,
        output: AudioDeviceItem,
        monitor: Boolean
    ): String? {
        if (active) return null
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        prepareScoIfNeeded(context, am, input)?.let { problem ->
            releaseSco(am)
            return problem
        }

        val setup = negotiate(input) ?: run {
            releaseSco(am)
            return "Der Eingang lässt sich mit keiner gängigen Abtastrate öffnen. " +
                "Ist das Gerät noch angesteckt und von keiner anderen App belegt?"
        }

        val rec = setup.record
        if (input.info != null) {
            val ok = rec.setPreferredDevice(input.info)
            if (!ok) Log.w(TAG, "Eingang ${input.name} konnte nicht fest zugewiesen werden")
        }

        // Scheitert die Live-Ausgabe, laeuft die Aufnahme trotzdem. Sie darf
        // niemals an einem Problem des Lautsprechers haengen.
        val outTrack = try {
            buildTrack(setup.sampleRate, setup.channelCount, output)
        } catch (t: Throwable) {
            Log.w(TAG, "Live-Ausgabe liess sich nicht öffnen", t)
            null
        }

        recorder = rec
        track = outTrack
        monitorOn = monitor
        appContext = context.applicationContext
        desiredInput = input
        desiredOutput = output
        appliedInputId = input.info?.id
        appliedOutputId = output.info?.id
        inputRetries = 0
        currentRate = setup.sampleRate
        currentChannels = setup.channelCount
        // Ein gemerktes, aber gerade nicht angeschlossenes Ausgabegeraet darf
        // nicht dazu fuehren, dass der Ton ersatzweise aus dem Telefon kommt.
        outputReady = outTrack != null && (output.isSystemDefault || output.online)
        active = true

        try {
            rec.startRecording()
        } catch (t: Throwable) {
            closeChainInternal(context)
            return "Aufnahme konnte nicht gestartet werden: ${t.message}"
        }
        if (monitor && outputReady) {
            try { outTrack?.play() } catch (t: Throwable) {
                Log.w(TAG, "Live-Ausgabe startet nicht", t)
            }
        }

        _status.update { it.copy(
            chainOpen = true,
            monitoring = monitor,
            sampleRate = setup.sampleRate,
            channelCount = setup.channelCount,
            droppedChunks = 0,
            inputWaiting = !input.isSystemDefault && !input.online,
            outputWaiting = !output.isSystemDefault && (!output.online || outTrack == null),
            message = null
        ) }

        worker = Thread({ loop(setup.chunkBytes) }, "tonbruecke-io").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        // Das Nachfuehren der Geraete laeuft bewusst NICHT im Lese-Thread:
        // ein neuer AudioTrack kostet leicht ein paar hundert Millisekunden,
        // und die wuerden als Luecke in der Aufnahme landen.
        watchdog = Thread({ watchLoop() }, "tonbruecke-watchdog").apply { start() }
        return null
    }

    fun closeChain(context: Context) {
        synchronized(lifecycleLock) {
            closeChainInternal(context)
        }
    }

    private fun closeChainInternal(context: Context) {
        active = false
        // Erst stoppen, dann warten: sonst haengt der Lese-Thread womoeglich
        // noch in read() fest, waehrend wir das Geraet schon freigeben.
        try { recorder?.stop() } catch (_: Throwable) {}
        watchdog?.interrupt()
        watchdog?.join(2000)
        watchdog = null
        worker?.join(2000)
        worker = null

        stopRecordingInternal()

        recorder?.release()
        recorder = null

        synchronized(trackLock) {
            try { track?.stop() } catch (_: Throwable) {}
            try { track?.release() } catch (_: Throwable) {}
            track = null
        }
        trackInUse.set(null)

        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        releaseSco(am)

        appliedInputId = null
        appliedOutputId = null
        inputRetries = 0
        outputReady = false
        currentRate = 0
        currentChannels = 0

        _status.update { Status(message = it.message) }
    }

    // ------------------------------------------------------------ Aufnahme

    fun startRecording(dir: File, format: RecordFormat, quality: RecordQuality): String? {
        val s = _status.value
        if (!s.chainOpen) return "Die Aufnahmekette ist nicht offen."
        if (pump.get() != null) return null
        if (!dir.exists()) dir.mkdirs()
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.GERMANY).format(Date())
        val file = File(dir, "Aufnahme_$stamp.${format.extension}")
        return try {
            val target: RecordingWriter = when (format) {
                RecordFormat.WAV -> WavWriter(file, s.sampleRate, s.channelCount)
                RecordFormat.MP3 -> Mp3Writer(file, s.sampleRate, s.channelCount, quality.kbps)
            }
            pump.set(WriterPump(target, s.sampleRate, s.channelCount))
            _status.update { it.copy(recording = true, currentFile = file.name, elapsedMs = 0) }
            null
        } catch (t: Throwable) {
            Log.e(TAG, "Aufnahme konnte nicht gestartet werden", t)
            file.delete()
            "Aufnahme konnte nicht gestartet werden: ${t.message}"
        }
    }

    fun stopRecording(): File? {
        val f = stopRecordingInternal()
        _status.update { it.copy(recording = false, currentFile = null, elapsedMs = 0) }
        return f
    }

    private fun stopRecordingInternal(): File? {
        // getAndSet, damit zwei Threads nicht dieselbe Aufnahme beenden.
        val p = pump.getAndSet(null) ?: return null
        val file = p.finish()
        p.failure?.let { msg -> _status.update { it.copy(message = msg) } }
        return file
    }

    fun setMonitoring(on: Boolean) {
        monitorOn = on
        synchronized(trackLock) {
            val t = track
            if (t != null) {
                try {
                    if (on && outputReady) t.play() else { t.pause(); t.flush() }
                } catch (_: Throwable) {}
            }
        }
        _status.update { it.copy(monitoring = on) }
    }

    /** Eigener Thread, damit das Nachfuehren den Lesetakt nicht stoert. */
    private fun watchLoop() {
        while (active) {
            try {
                retarget()
            } catch (t: Throwable) {
                Log.w(TAG, "Nachführen der Geräte fehlgeschlagen", t)
            }
            try {
                Thread.sleep(700)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /**
     * Haelt Ein- und Ausgang auf dem, was der Nutzer gewaehlt hat.
     *
     * Verschwindet der gewaehlte Lautsprecher, wird die Live-Ausgabe stumm
     * gestellt statt auf ein anderes Geraet auszuweichen; kommt er zurueck,
     * geht es dort weiter. Die Aufnahme laeuft die ganze Zeit ungestoert
     * weiter - sie haengt an keiner dieser Entscheidungen.
     */
    private fun retarget() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return

        val wantedIn = desiredInput
        if (!wantedIn.isSystemDefault) {
            val info = AudioDevices.find(am, wantedIn.key, true)
            if (info == null) {
                appliedInputId = null
                inputRetries = 0
            } else if (info.id != appliedInputId) {
                // Nicht endlos versuchen: jeder Versuch kann das Routing
                // umschalten und waere in der Aufnahme hoerbar.
                if (inputRetries < 3) {
                    val ok = try {
                        recorder?.setPreferredDevice(info) == true
                    } catch (_: Throwable) {
                        false
                    }
                    if (ok) {
                        appliedInputId = info.id
                        inputRetries = 0
                        Log.i(TAG, "Eingang ${wantedIn.name} übernommen")
                    } else {
                        inputRetries++
                    }
                }
            }
            val waiting = info == null
            _status.update { if (it.inputWaiting == waiting) it else it.copy(inputWaiting = waiting) }
        }

        val wantedOut = desiredOutput
        if (wantedOut.isSystemDefault) {
            if (!outputReady) rebuildTrack(null)
            return
        }
        val info = AudioDevices.find(am, wantedOut.key, false)
        if (info == null) {
            if (outputReady) {
                outputReady = false
                synchronized(trackLock) {
                    try { track?.pause(); track?.flush() } catch (_: Throwable) {}
                }
                Log.i(TAG, "Ausgang ${wantedOut.name} weg – Live-Ausgabe wartet")
            }
            appliedOutputId = null
            _status.update { if (it.outputWaiting) it else it.copy(outputWaiting = true) }
            return
        }
        if (!outputReady || info.id != appliedOutputId) rebuildTrack(info)
    }

    /**
     * Legt die Live-Ausgabe neu an, wahlweise fest auf ein Geraet.
     * Laeuft im Wachthread; der Lese-Thread wird dabei nicht angehalten.
     */
    private fun rebuildTrack(info: AudioDeviceInfo?) {
        val rate = currentRate
        val channels = currentChannels
        if (rate <= 0 || channels <= 0 || !active) return

        val fresh = try {
            buildTrackRaw(rate, channels).also { t ->
                if (info != null) t.setPreferredDevice(info)
                t.setVolume(monitorVolume)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Live-Ausgabe liess sich nicht neu öffnen", t)
            return
        }

        val old: AudioTrack?
        synchronized(trackLock) {
            if (!active) {
                try { fresh.release() } catch (_: Throwable) {}
                return
            }
            old = track
            track = fresh
            if (monitorOn) {
                try { fresh.play() } catch (t: Throwable) {
                    Log.w(TAG, "Live-Ausgabe startet nicht", t)
                }
            }
        }
        appliedOutputId = info?.id
        outputReady = true
        _status.update { if (it.outputWaiting) it.copy(outputWaiting = false) else it }

        if (old != null) {
            // Warten, bis der Lese-Thread den alten Track sicher losgelassen hat.
            var waited = 0
            while (trackInUse.get() === old && waited < 400) {
                try { Thread.sleep(5) } catch (_: InterruptedException) { break }
                waited += 5
            }
            try { old.stop() } catch (_: Throwable) {}
            try { old.release() } catch (_: Throwable) {}
        }
        if (info != null) Log.i(TAG, "Ausgang wieder da – Live-Ausgabe läuft weiter")
    }

    // ------------------------------------------------------------- Interna

    private class Setup(
        val record: AudioRecord,
        val sampleRate: Int,
        val channelCount: Int,
        val chunkBytes: Int
    )

    /**
     * Abtastraten in der Reihenfolge, in der sie probiert werden. Meldet das
     * Geraet selbst, was es kann - USB-Interfaces tun das meist -, kommt das
     * zuerst dran. Sonst die uebliche Leiter von oben nach unten.
     */
    private fun ratesFor(input: AudioDeviceItem): IntArray {
        val reported = input.info?.sampleRates
            ?.filter { it in 8000..48000 }
            ?.distinct()
            ?.sortedDescending()
            .orEmpty()
        // Bluetooth-Mikrofone laufen ueber das Freisprechprofil und koennen
        // nicht mehr als 16 kHz. Oben anzufangen kostet dort nur Zeit.
        val fallback = if (input.isBluetoothSco) {
            listOf(16000, 8000, 48000, 44100, 32000)
        } else {
            candidateRates.toList()
        }
        return (reported + fallback).distinct().toIntArray()
    }

    /** Kanalbelegungen, ebenfalls nach dem, was das Geraet meldet. */
    private fun masksFor(input: AudioDeviceItem): IntArray {
        val counts = input.info?.channelCounts?.toList().orEmpty()
        return when {
            counts.isNotEmpty() && !counts.contains(2) ->
                intArrayOf(AudioFormat.CHANNEL_IN_MONO)
            input.isBluetoothSco ->
                intArrayOf(AudioFormat.CHANNEL_IN_MONO, AudioFormat.CHANNEL_IN_STEREO)
            // Sonst stereo zuerst, damit USB-Interfaces beide Kanaele liefern.
            else ->
                intArrayOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)
        }
    }

    @SuppressLint("MissingPermission")
    private fun negotiate(input: AudioDeviceItem): Setup? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        )
        val rates = ratesFor(input)
        val masks = masksFor(input)

        // Wenn keine Kombination das gewaehlte Geraet annimmt, nehmen wir die
        // erste, die ueberhaupt aufgeht - besser als gar keine Aufnahme.
        var fallback: Setup? = null

        for (rate in rates) {
            for (mask in masks) {
                val minBuf = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuf <= 0) continue
                val channelCount = if (mask == AudioFormat.CHANNEL_IN_STEREO) 2 else 1
                // rund 20 ms pro Lesevorgang, mindestens der Systemwert
                val chunk = max(minBuf, rate * channelCount * 2 / 50)
                val bufferSize = chunk * 4

                for (source in sources) {
                    val rec = try {
                        AudioRecord(source, rate, mask, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
                    } catch (t: Throwable) {
                        null
                    }
                    if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                        rec?.release()
                        continue
                    }

                    val setup = Setup(rec, rate, channelCount, chunk)
                    // Das Geraet festlegen, BEVOR die Aufnahme laeuft. Nur so
                    // gilt die ausgehandelte Rate wirklich fuer das gewaehlte
                    // Mikrofon und nicht fuer das eingebaute.
                    if (input.info == null || rec.setPreferredDevice(input.info)) {
                        fallback?.record?.release()
                        return setup
                    }
                    if (fallback == null) {
                        fallback = setup
                    } else {
                        rec.release()
                    }
                }
            }
        }
        if (fallback != null) {
            Log.w(TAG, "Eingang ${input.name} liess sich nicht fest zuweisen")
        }
        return fallback
    }

    private fun buildTrack(rate: Int, channelCount: Int, output: AudioDeviceItem): AudioTrack {
        val t = buildTrackRaw(rate, channelCount)
        if (output.info != null) t.setPreferredDevice(output.info)
        t.setVolume(monitorVolume)
        return t
    }

    private fun buildTrackRaw(rate: Int, channelCount: Int): AudioTrack {
        val outMask = if (channelCount == 2) AudioFormat.CHANNEL_OUT_STEREO
        else AudioFormat.CHANNEL_OUT_MONO
        val minOut = AudioTrack.getMinBufferSize(rate, outMask, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = max(minOut, rate * channelCount * 2 / 25) * 2

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(outMask)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSize)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
    }

    private fun loop(chunkBytes: Int) {
        val buf = ByteArray(chunkBytes)
        var dropped = 0L
        var lastUi = 0L
        var reportedFailure: String? = null
        var chain: VoiceChain? = null
        var chainFor: VoiceSettings? = null
        var lastReported: WriterPump? = null

        while (active) {
            val rec = recorder ?: break
            val read = try {
                rec.read(buf, 0, buf.size)
            } catch (t: Throwable) {
                -1
            }
            if (read < 0) {
                // Jeder negative Rueckgabewert ist ein Fehler: Geraet weg,
                // ungueltiger Zustand oder eine Ausnahme oben. Weiterdrehen
                // wuerde nur einen Kern auf Anschlag laufen lassen.
                Log.w(TAG, "Lesen vom Eingang fehlgeschlagen (Code $read)")
                stopRecordingInternal()
                active = false
                _status.update {
                    it.copy(
                        recording = false,
                        currentFile = null,
                        message = "Der Eingang wurde getrennt. Eine laufende " +
                            "Aufnahme wurde gespeichert und beendet."
                    )
                }
                break
            }
            if (read == 0) continue

            val gain = inputGain
            if (gain != 1.0f) applyGain(buf, read, gain)

            // Sprachaufbereitung vor allem anderen: Pegelanzeige, Live-Ausgabe
            // und Datei sollen dasselbe zeigen und hoeren.
            val wanted = voiceSettings
            if (wanted !== chainFor) {
                chainFor = wanted
                chain = if (wanted.enabled && currentRate > 0) {
                    try {
                        VoiceChain(currentRate, currentChannels, wanted)
                    } catch (t: Throwable) {
                        Log.w(TAG, "Sprachaufbereitung liess sich nicht aufbauen", t)
                        null
                    }
                } else {
                    null
                }
            }
            if (chain != null) {
                try {
                    chain.process(buf, read)
                } catch (t: Throwable) {
                    Log.e(TAG, "Sprachaufbereitung fehlgeschlagen", t)
                    chain = null
                    chainFor = null
                    _status.update {
                        it.copy(message = "Die Sprachaufbereitung musste abgeschaltet werden: ${t.message}")
                    }
                }
            }

            var peakL = 0f
            var peakR = 0f
            var clip = false
            var i = 0
            val stereo = _status.value.channelCount == 2
            while (i + 1 < read) {
                val v = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
                val a = abs(v) / 32768f
                if (a >= 0.999f) clip = true
                if (!stereo || (i / 2) % 2 == 0) { if (a > peakL) peakL = a }
                else { if (a > peakR) peakR = a }
                i += 2
            }

            // Live-Ausgabe: nicht blockierend, damit ein langsamer Bluetooth-Puffer
            // niemals die Aufnahme ausbremst. Im Zweifel gehen Monitor-Samples verloren,
            // die Datei bleibt vollstaendig.
            if (monitorOn && outputReady) {
                val t = track
                // Anmelden und noch einmal nachsehen: so gibt der Wachthread
                // einen Track nie frei, in den hier gerade geschrieben wird.
                if (t != null) {
                    trackInUse.set(t)
                    if (track === t) {
                        val written = try {
                            t.write(buf, 0, read, AudioTrack.WRITE_NON_BLOCKING)
                        } catch (_: Throwable) {
                            AudioTrack.ERROR
                        }
                        if (written < 0) {
                            // Strecke ist weggebrochen. Nicht auf ein anderes
                            // Geraet ausweichen - der Wachthread baut neu auf.
                            outputReady = false
                            appliedOutputId = null
                        } else if (written < read) {
                            dropped++
                        }
                    }
                    trackInUse.set(null)
                }
            }

            val p = pump.get()
            p?.submit(buf, read)

            val now = System.currentTimeMillis()
            if (now - lastUi > 60) {
                lastUi = now
                // Eine Stoerung nur einmal melden, sonst kaeme der Hinweis nach
                // jedem Wegtippen sofort wieder. Bei einer neuen Aufnahme faengt
                // die Zaehlung von vorn an.
                if (p !== lastReported) {
                    lastReported = p
                    reportedFailure = null
                }
                val fresh = p?.failure
                val newNote = if (fresh != null && fresh != reportedFailure) {
                    reportedFailure = fresh
                    fresh
                } else {
                    null
                }
                _status.update {
                    it.copy(
                        peakLeft = peakL,
                        peakRight = if (stereo) peakR else peakL,
                        clipped = clip,
                        droppedChunks = dropped,
                        elapsedMs = p?.durationMs() ?: it.elapsedMs,
                        recording = p != null,
                        message = newNote ?: it.message
                    )
                }
            }
        }
    }

    private fun applyGain(buf: ByteArray, length: Int, gain: Float) {
        var i = 0
        while (i + 1 < length) {
            val v = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
            val scaled = (v * gain).roundToInt().coerceIn(-32768, 32767)
            buf[i] = (scaled and 0xFF).toByte()
            buf[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    /**
     * Bluetooth-Mikrofone laufen nicht ueber A2DP, sondern ueber das
     * Freisprechprofil SCO. Das Umschalten dauert einen Moment, und wer nicht
     * abwartet, landet still auf dem eingebauten Mikrofon. Deshalb wird hier
     * gewartet, bis die Strecke wirklich steht.
     *
     * Blockiert bis zu fuenf Sekunden - gehoert also nicht auf den
     * Oberflaechen-Thread.
     */
    private fun prepareScoIfNeeded(
        context: Context,
        am: AudioManager,
        input: AudioDeviceItem
    ): String? {
        if (!input.isBluetoothSco) return null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Achtung: setCommunicationDevice() will das AUSGABE-Gerät des
            // Headsets, nicht das Mikrofon. Das passende Mikrofon sucht das
            // System dann selbst. Ein Eingangsgerät wird hier abgelehnt.
            val target = am.availableCommunicationDevices
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: return "Es ist kein Bluetooth-Headset als Sprechverbindung " +
                    "angemeldet. Ist es eingeschaltet und verbunden?"
            scoRequested = true
            val accepted = try {
                am.setCommunicationDevice(target)
            } catch (t: Throwable) {
                Log.e(TAG, "setCommunicationDevice fehlgeschlagen", t)
                false
            }
            if (!accepted) {
                return "Das Bluetooth-Headset liess sich nicht als Sprechverbindung " +
                    "setzen. Belegt es gerade eine andere App?"
            }
            val deadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < deadline) {
                if (am.communicationDevice?.id == target.id) return null
                try { Thread.sleep(50) } catch (_: InterruptedException) { return null }
            }
            Log.w(TAG, "Umschalten auf ${input.name} nicht bestaetigt, versuche es trotzdem")
            return null
        }

        scoRequested = true

        // Android 8 bis 11: erst den Kommunikationsmodus setzen, dann SCO
        // starten und auf die Bestaetigung des Systems warten.
        val connected = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                @Suppress("DEPRECATION")
                val state = intent?.getIntExtra(
                    AudioManager.EXTRA_SCO_AUDIO_STATE,
                    AudioManager.SCO_AUDIO_STATE_ERROR
                ) ?: AudioManager.SCO_AUDIO_STATE_ERROR
                if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) connected.countDown()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        return try {
            savedAudioMode = am.mode
            @Suppress("DEPRECATION")
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            am.startBluetoothSco()
            if (connected.await(5, TimeUnit.SECONDS)) {
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = true
                null
            } else {
                "Das Bluetooth-Mikrofon hat sich nicht gemeldet. Ist das Headset " +
                    "eingeschaltet, gekoppelt und in Reichweite?"
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Bluetooth-Eingang fehlgeschlagen", t)
            "Der Bluetooth-Eingang liess sich nicht oeffnen: ${t.message}"
        } finally {
            try { context.unregisterReceiver(receiver) } catch (_: Throwable) {}
        }
    }

    private fun releaseSco(am: AudioManager) {
        if (!scoRequested) return
        scoRequested = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                am.stopBluetoothSco()
            }
        } catch (_: Throwable) {}
        savedAudioMode?.let {
            try {
                @Suppress("DEPRECATION")
                am.mode = it
            } catch (_: Throwable) {}
        }
        savedAudioMode = null
    }

    fun clearMessage() {
        _status.update { it.copy(message = null) }
    }

    /** Nur fuer Geraete-Typen relevant: A2DP hat eine spuerbare Verzoegerung. */
    fun latencyHint(output: AudioDeviceItem): String? = when {
        output.isBluetoothA2dp -> "Bluetooth überträgt gepuffert – rechne mit etwa 150–250 ms Verzögerung."
        output.isBluetoothSco -> "Bluetooth-Freisprechprofil: geringere Verzögerung, aber nur Telefonqualität."
        else -> null
    }
}
