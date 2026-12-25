package de.tonbruecke.app

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Liest aus einer Aufnahme eine grobe Huellkurve: je Abschnitt den lautesten
 * Ausschlag, als Werte zwischen 0 und 1.
 *
 * WAV wird direkt gelesen, alles andere (MP3) ueber den Dekodierer von Android.
 * Beides dauert bei langen Dateien spuerbar und gehoert auf einen
 * Hintergrund-Thread.
 */
object Waveform {

    private const val TAG = "Waveform"

    /** Aufloesung der Zwischenstufe: ein Wert je 10 ms. */
    private const val SLICE_MS = 10

    /** Sicherheitsnetz gegen riesige Dateien: rund vier Stunden. */
    private const val MAX_SLICES = 4 * 60 * 60 * 1000 / SLICE_MS

    fun peaks(file: File, buckets: Int): FloatArray {
        if (buckets <= 0 || !file.isFile || file.length() < 64) return FloatArray(0)
        return try {
            val coarse =
                if (file.extension.equals("wav", ignoreCase = true)) fromWav(file)
                else fromDecoder(file)
            downsample(coarse, buckets)
        } catch (t: Throwable) {
            Log.w(TAG, "Hüllkurve für ${file.name} nicht lesbar", t)
            FloatArray(0)
        }
    }

    // ------------------------------------------------------------------ WAV

    private fun fromWav(file: File): FloatArray {
        FileInputStream(file).use { input ->
            val riff = ByteArray(12)
            if (!readFully(input, riff, 12)) return FloatArray(0)
            if (String(riff, 0, 4, Charsets.US_ASCII) != "RIFF") return FloatArray(0)

            var channels = 1
            var bits = 16
            var rate = 44100
            var dataBytes = -1L

            val head = ByteArray(8)
            while (readFully(input, head, 8)) {
                val id = String(head, 0, 4, Charsets.US_ASCII)
                val size = le32(head, 4).toLong() and 0xFFFFFFFFL
                if (id == "fmt ") {
                    val keep = size.coerceIn(0L, 4096L).toInt()
                    val fmt = ByteArray(keep)
                    if (!readFully(input, fmt, keep)) return FloatArray(0)
                    if (keep >= 16) {
                        channels = max(1, le16(fmt, 2))
                        rate = max(1, le32(fmt, 4))
                        bits = le16(fmt, 14)
                    }
                    skip(input, size - keep + (size % 2))
                } else if (id == "data") {
                    dataBytes = size
                    break
                } else {
                    skip(input, size + (size % 2))
                }
            }
            if (dataBytes < 0 || bits != 16) return FloatArray(0)

            // Ein unvollstaendig geschlossenes WAV kann 0 im Header stehen haben;
            // dann zaehlt, was tatsaechlich noch in der Datei liegt.
            val remaining = (file.length() - input.channel.position()).coerceAtLeast(0L)
            val total = if (dataBytes in 1..remaining) dataBytes else remaining

            val bytesPerFrame = 2 * channels
            val samplesPerSlice = max(1, rate * SLICE_MS / 1000) * channels
            val out = ArrayList<Float>(1024)

            val buf = ByteArray(min(bytesPerFrame * 4096, 1 shl 16))
            var consumed = 0L
            var slicePeak = 0f
            var sliceSamples = 0
            // Ein Lesevorgang kann mit einem halben Sample enden; das Byte
            // wandert nach vorn, sonst verrutscht alles Folgende.
            var pending = 0

            while (consumed < total) {
                val want = min((buf.size - pending).toLong(), total - consumed).toInt()
                if (want <= 0) break
                val got = input.read(buf, pending, want)
                if (got <= 0) break
                consumed += got

                val avail = pending + got
                var i = 0
                while (i + 1 < avail) {
                    val v = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toInt()
                    val a = abs(v) / 32768f
                    if (a > slicePeak) slicePeak = a
                    i += 2
                    sliceSamples++
                    if (sliceSamples >= samplesPerSlice) {
                        out.add(slicePeak)
                        if (out.size >= MAX_SLICES) return out.toFloatArray()
                        slicePeak = 0f
                        sliceSamples = 0
                    }
                }
                pending = avail - i
                if (pending == 1) buf[0] = buf[avail - 1] else pending = 0
            }
            if (sliceSamples > 0) out.add(slicePeak)
            return out.toFloatArray()
        }
    }

    // -------------------------------------------------------------- MP3 etc.

    private fun fromDecoder(file: File): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            val track = format ?: return FloatArray(0)
            if (trackIndex < 0) return FloatArray(0)
            extractor.selectTrack(trackIndex)

            val mime = track.getString(MediaFormat.KEY_MIME) ?: return FloatArray(0)
            // 16 Bit anfordern, sonst liefern manche Geraete Gleitkomma.
            track.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(track, null, null, 0)
            codec.start()

            var channels = max(1, track.optInt(MediaFormat.KEY_CHANNEL_COUNT, 1))
            var rate = max(1, track.optInt(MediaFormat.KEY_SAMPLE_RATE, 44100))
            var samplesPerSlice = max(1, rate * SLICE_MS / 1000) * channels

            val out = ArrayList<Float>(1024)
            var slicePeak = 0f
            var sliceSamples = 0

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleRounds = 0
            val deadline = System.nanoTime() + 60_000_000_000L   // eine Minute
            val chunk = ByteArray(16384)

            while (!outputDone) {
                // Notbremse: abgeschnittene Dateien melden manchmal nie ein Ende.
                if (System.nanoTime() > deadline || Thread.currentThread().isInterrupted) {
                    Log.w(TAG, "Dekodieren von ${file.name} abgebrochen")
                    break
                }
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val dst = codec.getInputBuffer(inIndex)
                        val size = if (dst == null) -1 else extractor.readSampleData(dst, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex < 0) {
                    // Nichts bekommen. Nach rund fünf Sekunden ohne Ausgabe
                    // ist der Dekodierer offenkundig am Ende.
                    if (++idleRounds > 500) break
                } else {
                    idleRounds = 0
                }
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    channels = max(1, of.optInt(MediaFormat.KEY_CHANNEL_COUNT, channels))
                    rate = max(1, of.optInt(MediaFormat.KEY_SAMPLE_RATE, rate))
                    samplesPerSlice = max(1, rate * SLICE_MS / 1000) * channels
                    val encoding = of.optInt(
                        MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT
                    )
                    if (encoding != AudioFormat.ENCODING_PCM_16BIT) return FloatArray(0)
                } else if (outIndex >= 0) {
                    if (info.size > 0) {
                        val src = codec.getOutputBuffer(outIndex)
                        if (src != null) {
                            src.position(info.offset)
                            var left = info.size
                            while (left > 0) {
                                val take = min(left, chunk.size)
                                src.get(chunk, 0, take)
                                left -= take
                                var i = 0
                                while (i + 1 < take) {
                                    val v = ((chunk[i + 1].toInt() shl 8) or
                                        (chunk[i].toInt() and 0xFF)).toShort().toInt()
                                    val a = abs(v) / 32768f
                                    if (a > slicePeak) slicePeak = a
                                    i += 2
                                    sliceSamples++
                                    if (sliceSamples >= samplesPerSlice) {
                                        out.add(slicePeak)
                                        if (out.size >= MAX_SLICES) {
                                            codec.releaseOutputBuffer(outIndex, false)
                                            return out.toFloatArray()
                                        }
                                        slicePeak = 0f
                                        sliceSamples = 0
                                    }
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        outputDone = true
                    }
                }
            }
            if (sliceSamples > 0) out.add(slicePeak)
            return out.toFloatArray()
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    // ------------------------------------------------------------- Hilfsmittel

    private fun MediaFormat.optInt(key: String, fallback: Int): Int =
        if (containsKey(key)) try { getInteger(key) } catch (_: Throwable) { fallback } else fallback

    /** Fasst die 10-ms-Werte auf die gewuenschte Zahl von Balken zusammen. */
    private fun downsample(src: FloatArray, buckets: Int): FloatArray {
        if (src.isEmpty()) return FloatArray(0)
        if (src.size <= buckets) return src
        val out = FloatArray(buckets)
        for (b in 0 until buckets) {
            val from = (b.toLong() * src.size / buckets).toInt()
            val to = ((b + 1).toLong() * src.size / buckets).toInt().coerceAtLeast(from + 1)
            var peak = 0f
            for (i in from until min(to, src.size)) if (src[i] > peak) peak = src[i]
            out[b] = peak
        }
        return out
    }

    private fun readFully(input: InputStream, target: ByteArray, count: Int): Boolean {
        var done = 0
        while (done < count) {
            val got = input.read(target, done, count - done)
            if (got <= 0) return false
            done += got
        }
        return true
    }

    private fun skip(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val done = input.skip(left)
            if (done <= 0) return
            left -= done
        }
    }

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or
            ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or
            ((b[at + 3].toInt() and 0xFF) shl 24)
}
