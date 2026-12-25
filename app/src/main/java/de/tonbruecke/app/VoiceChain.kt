package de.tonbruecke.app

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Einstellungen der Sprachaufbereitung.
 *
 * Alles ist bewusst abschaltbar: die Aufbereitung veraendert den Klang, und
 * fuer manche Aufnahmen will man genau das nicht.
 */
data class VoiceSettings(
    val enabled: Boolean = false,
    /** Trittschallfilter: alles darunter wird abgeschnitten. */
    val highPassHz: Int = 85,
    val strength: VoiceStrength = VoiceStrength.NORMAL,
    val deEsser: Boolean = true,
    val compressor: Boolean = true,
    val expander: Boolean = true,
    /** Ziel-Lautheit in LUFS, oder null wenn die Lautheit bleiben soll. */
    val targetLufs: Double? = -16.0
)

enum class VoiceStrength(val label: String, val note: String, val factor: Double) {
    SANFT("Sanft", "kaum hörbar, nur aufräumen", 0.5),
    NORMAL("Normal", "empfohlen für Sprache", 1.0),
    KRAEFTIG("Kräftig", "deutlich vorne, für schwierige Aufnahmen", 1.6)
}

/**
 * Sprachaufbereitung in Echtzeit: Trittschallfilter, Klangentzerrung,
 * De-Esser, Kompressor, sanftes Gate, Lautheitsangleichung und
 * Spitzenbegrenzer - in dieser Reihenfolge.
 *
 * Arbeitet an Ort und Stelle auf 16-Bit-PCM, little endian, verzahnt.
 * Reines Kotlin ohne Android-Bezug, damit es sich getrennt pruefen laesst.
 */
class VoiceChain(
    private val sampleRate: Int,
    channels: Int,
    private val settings: VoiceSettings
) {
    private val channelCount = channels.coerceIn(1, 2)
    private val f = settings.strength.factor

    // --- Filter je Kanal -----------------------------------------------
    // Trittschall vierter Ordnung: zwei Stufen, zusammen 24 dB je Oktave.
    // Eine Stufe allein liesse bei 40 Hz noch gut ein Viertel durch.
    private val highPassA = Array(channelCount) {
        Biquad.highPass(sampleRate, settings.highPassHz.toDouble(), 0.54119610)
    }
    private val highPassB = Array(channelCount) {
        Biquad.highPass(sampleRate, settings.highPassHz.toDouble(), 1.30656296)
    }
    private val mud = Array(channelCount) { Biquad.peaking(sampleRate, 300.0, 1.0, -3.0 * f) }
    private val presence = Array(channelCount) { Biquad.peaking(sampleRate, 3500.0, 0.9, 2.5 * f) }
    private val air = Array(channelCount) { Biquad.highShelf(sampleRate, 11000.0, 0.7071, 1.5 * f) }
    private val sibilance = Array(channelCount) { Biquad.bandPass(sampleRate, 6500.0, 1.2) }

    // --- K-Bewertung fuer die Lautheitsmessung ---------------------------
    private val kShelf = Array(channelCount) { Biquad.highShelf(sampleRate, 1681.97, 0.7071, 3.999) }
    private val kHighPass = Array(channelCount) { Biquad.highPass(sampleRate, 38.13, 0.5) }

    // --- Huellkurven ------------------------------------------------------
    private var sibEnvelope = 0.0
    private val sibAttack = coefficient(2.0)
    private val sibRelease = coefficient(60.0)

    private var detectorEnvelope = 0.0
    private val detAttack = coefficient(15.0)
    private val detRelease = coefficient(120.0)

    private var compressorGainDb = 0.0
    private var expanderGainDb = 0.0

    /** Gleitender quadratischer Mittelwert ueber rund drei Sekunden. */
    private var loudnessMeanSquare = 0.0
    private val loudnessCoefficient = coefficient(3000.0)
    private var loudnessGainDb = 0.0

    private var limiterGain = 1.0

    // Schwellen und Verhaeltnisse
    private val compressorThresholdDb = -18.0
    private val compressorRatio = 2.5 + 1.5 * f
    private val makeUpDb = 2.0 * f
    private val expanderThresholdDb = -45.0
    private val expanderDepthDb = 9.0 * f
    private val sibThreshold = db(-32.0)
    private val sibAmount = min(0.85, 0.55 * f)
    private val limiterCeiling = db(-1.0)

    /** Hoechste Anhebung bzw. Absenkung der Lautheitsangleichung. */
    private val loudnessRangeDb = 12.0

    /**
     * Mono wird lauter wahrgenommen als Stereo: dort liegt das uebliche Ziel
     * drei Dezibel tiefer, also -19 statt -16 LUFS.
     */
    private val effectiveTarget =
        (settings.targetLufs ?: -16.0) - if (channelCount == 1) 3.0 else 0.0

    /**
     * Verarbeitet die ersten [length] Bytes an Ort und Stelle.
     * Gibt die Zahl der verarbeiteten Rahmen zurueck.
     */
    fun process(buf: ByteArray, length: Int): Int {
        val bytesPerFrame = 2 * channelCount
        val frames = length / bytesPerFrame
        if (frames <= 0) return 0

        val sample = DoubleArray(channelCount)
        var position = 0

        for (frame in 0 until frames) {
            // Lesen
            for (c in 0 until channelCount) {
                val lo = buf[position].toInt() and 0xFF
                val hi = buf[position + 1].toInt()
                sample[c] = ((hi shl 8) or lo).toShort().toInt() / 32768.0
                position += 2
            }

            // 2. Trittschall abschneiden
            for (c in 0 until channelCount) {
                sample[c] = highPassB[c].process(highPassA[c].process(sample[c]))
            }

            // 3./4. Klang formen
            for (c in 0 until channelCount) {
                var v = mud[c].process(sample[c])
                v = presence[c].process(v)
                v = air[c].process(v)
                sample[c] = v
            }

            // 5. Zischlaute zaehmen
            if (settings.deEsser) {
                var bandPeak = 0.0
                val band = DoubleArray(channelCount)
                for (c in 0 until channelCount) {
                    band[c] = sibilance[c].process(sample[c])
                    val a = abs(band[c])
                    if (a > bandPeak) bandPeak = a
                }
                sibEnvelope = follow(sibEnvelope, bandPeak, sibAttack, sibRelease)
                if (sibEnvelope > sibThreshold) {
                    val over = (sibEnvelope - sibThreshold) / sibThreshold
                    val reduce = min(sibAmount, over * sibAmount)
                    for (c in 0 until channelCount) sample[c] -= band[c] * reduce
                }
            }

            // Pegel fuer Kompressor und Gate: lauterer Kanal entscheidet,
            // damit das Stereobild nicht wandert.
            var peak = 0.0
            for (c in 0 until channelCount) {
                val a = abs(sample[c])
                if (a > peak) peak = a
            }
            detectorEnvelope = follow(detectorEnvelope, peak, detAttack, detRelease)
            val levelDb = dbOf(detectorEnvelope)

            // 6. Dynamik ausgleichen
            if (settings.compressor) {
                val targetDb = if (levelDb > compressorThresholdDb) {
                    -(levelDb - compressorThresholdDb) * (1.0 - 1.0 / compressorRatio)
                } else {
                    0.0
                }
                compressorGainDb = smoothDb(compressorGainDb, targetDb, detAttack, detRelease)
            } else {
                compressorGainDb = 0.0
            }

            // 7. Pausen beruhigen
            if (settings.expander) {
                val targetDb = if (levelDb < expanderThresholdDb) {
                    max(-expanderDepthDb, (levelDb - expanderThresholdDb) * 0.5)
                } else {
                    0.0
                }
                // Langsam oeffnen und schliessen, sonst klingt es abgehackt.
                expanderGainDb = smoothDb(expanderGainDb, targetDb, detRelease, detAttack)
            } else {
                expanderGainDb = 0.0
            }

            var gainDb = compressorGainDb + expanderGainDb
            if (settings.compressor) gainDb += makeUpDb

            // 8. Lautheit angleichen - gemessen nach K-Bewertung, bewusst
            // traege, damit nichts pumpt. Echte Normalisierung auf einen
            // festen Wert braucht die ganze Datei und geht live nicht.
            val target = settings.targetLufs
            if (target != null) {
                var weighted = 0.0
                for (c in 0 until channelCount) {
                    val k = kHighPass[c].process(kShelf[c].process(sample[c]))
                    weighted += k * k
                }
                loudnessMeanSquare += (weighted - loudnessMeanSquare) * loudnessCoefficient
                if (loudnessMeanSquare > 1e-10) {
                    val lufs = -0.691 + 10.0 * log10(loudnessMeanSquare)
                    // Unterhalb von -50 LUFS ist Stille; dort nichts anheben.
                    if (lufs > -50.0) {
                        val wanted = (effectiveTarget - lufs)
                            .coerceIn(-loudnessRangeDb, loudnessRangeDb)
                        // hoechstens rund 1 dB je Sekunde nachfuehren
                        val step = 1.0 / sampleRate
                        loudnessGainDb += (wanted - loudnessGainDb).coerceIn(-step, step)
                    }
                }
                gainDb += loudnessGainDb
            }

            val gain = db(gainDb)
            for (c in 0 until channelCount) sample[c] *= gain

            // Spitzenbegrenzer: verhindert Uebersteuerung beim Zurueckschreiben.
            var loudest = 0.0
            for (c in 0 until channelCount) {
                val a = abs(sample[c])
                if (a > loudest) loudest = a
            }
            val needed = if (loudest * limiterGain > limiterCeiling) limiterCeiling / loudest else 1.0
            limiterGain = if (needed < limiterGain) needed else limiterGain + (1.0 - limiterGain) * 0.0005
            if (limiterGain > 1.0) limiterGain = 1.0
            for (c in 0 until channelCount) sample[c] *= limiterGain

            // Zurueckschreiben
            position -= bytesPerFrame
            for (c in 0 until channelCount) {
                val clipped = (sample[c] * 32767.0).coerceIn(-32768.0, 32767.0)
                val v = if (clipped.isNaN()) 0 else clipped.toInt()
                buf[position] = (v and 0xFF).toByte()
                buf[position + 1] = ((v shr 8) and 0xFF).toByte()
                position += 2
            }
        }
        return frames
    }

    /** Aktuelle Anhebung der Lautheitsangleichung, fuer die Anzeige. */
    fun loudnessOffsetDb(): Double = loudnessGainDb

    // ------------------------------------------------------------ Hilfsmittel

    private fun coefficient(milliseconds: Double): Double {
        if (milliseconds <= 0.0) return 1.0
        return 1.0 - exp(-1.0 / (sampleRate * milliseconds / 1000.0))
    }

    private fun follow(current: Double, value: Double, attack: Double, release: Double): Double {
        val c = if (value > current) attack else release
        return current + (value - current) * c
    }

    private fun smoothDb(current: Double, target: Double, attack: Double, release: Double): Double {
        // Mehr Absenkung = schneller reagieren.
        val c = if (target < current) attack else release
        return current + (target - current) * c
    }

    private fun dbOf(linear: Double): Double =
        if (linear < 1e-9) -180.0 else 20.0 * log10(linear)

    private fun db(decibels: Double): Double = exp(decibels * LN10_OVER_20)

    private companion object {
        val LN10_OVER_20 = ln(10.0) / 20.0
    }

    /**
     * Zweipoliger Filter nach den ueblichen Entwurfsformeln (RBJ).
     * Transponierte Direktform II: wenige Rechenschritte, stabil.
     */
    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            private fun normalise(
                b0: Double, b1: Double, b2: Double,
                a0: Double, a1: Double, a2: Double
            ) = Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

            fun highPass(rate: Int, frequency: Double, q: Double): Biquad {
                val w = 2.0 * Math.PI * frequency.coerceIn(10.0, rate / 2.2) / rate
                val cw = cos(w)
                val alpha = sin(w) / (2.0 * q)
                return normalise(
                    (1 + cw) / 2, -(1 + cw), (1 + cw) / 2,
                    1 + alpha, -2 * cw, 1 - alpha
                )
            }

            fun bandPass(rate: Int, frequency: Double, q: Double): Biquad {
                val w = 2.0 * Math.PI * frequency.coerceIn(10.0, rate / 2.2) / rate
                val cw = cos(w)
                val alpha = sin(w) / (2.0 * q)
                return normalise(
                    alpha, 0.0, -alpha,
                    1 + alpha, -2 * cw, 1 - alpha
                )
            }

            fun peaking(rate: Int, frequency: Double, q: Double, gainDb: Double): Biquad {
                val a = exp(gainDb * ln(10.0) / 40.0)
                val w = 2.0 * Math.PI * frequency.coerceIn(10.0, rate / 2.2) / rate
                val cw = cos(w)
                val alpha = sin(w) / (2.0 * q)
                return normalise(
                    1 + alpha * a, -2 * cw, 1 - alpha * a,
                    1 + alpha / a, -2 * cw, 1 - alpha / a
                )
            }

            fun highShelf(rate: Int, frequency: Double, q: Double, gainDb: Double): Biquad {
                val a = exp(gainDb * ln(10.0) / 40.0)
                val w = 2.0 * Math.PI * frequency.coerceIn(10.0, rate / 2.2) / rate
                val cw = cos(w)
                val alpha = sin(w) / (2.0 * q)
                val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                return normalise(
                    a * ((a + 1) + (a - 1) * cw + twoSqrtAAlpha),
                    -2 * a * ((a - 1) + (a + 1) * cw),
                    a * ((a + 1) + (a - 1) * cw - twoSqrtAAlpha),
                    (a + 1) - (a - 1) * cw + twoSqrtAAlpha,
                    2 * ((a - 1) - (a + 1) * cw),
                    (a + 1) - (a - 1) * cw - twoSqrtAAlpha
                )
            }
        }
    }
}
