package de.tonbruecke.app

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Schreibt 16-Bit-PCM als MP3. Android bringt keinen MP3-Kodierer mit, deshalb
 * laeuft hier LAME in seiner reinen Java-Fassung (jump3r).
 *
 * Die Kodierung kostet spuerbar Rechenzeit, darum laeuft dieser Schreiber
 * grundsaetzlich auf einem eigenen Thread (siehe AudioEngine.WriterPump) und
 * niemals im Lesetakt des Mikrofons.
 */
class Mp3Writer(
    override val file: File,
    private val sampleRate: Int,
    private val channels: Int,
    bitrateKbps: Int
) : RecordingWriter {

    private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
    private val lame = Lame()
    private val gfp: LameGlobalFlags

    private var left = IntArray(0)
    private var right = IntArray(0)
    private var encoded = ByteArray(0)

    init {
        // jump3r verdrahtet seine Bausteine nicht selbst; diese Reihenfolge
        // stammt unveraendert aus LameEncoder.nInitParams() der Bibliothek.
        val ga = GainAnalysis()
        val bs = BitStream()
        val presets = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val id3 = ID3Tag()
        val rv = Reservoir()
        val tak = Takehiro()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()

        lame.setModules(ga, bs, presets, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        presets.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        gfp = lame.lame_init()
            ?: throw IllegalStateException("Der MP3-Kodierer liess sich nicht starten.")
        gfp.num_channels = channels
        gfp.in_samplerate = sampleRate
        gfp.brate = allowedBitrate(sampleRate, bitrateKbps)
        // 0 waere die beste, 9 die schnellste Stufe. 5 ist der LAME-Standard
        // und auf einem Telefon in Echtzeit sicher zu schaffen.
        gfp.quality = 5
        gfp.mode = if (channels <= 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
        id3.id3tag_init(gfp)
        gfp.write_id3tag_automatic = false
        // LAME wuerde sonst einen Platzhalter-Rahmen an den Dateianfang setzen,
        // den man nach dem Kodieren zurueckschreiben muesste. Das geht hier
        // nicht, und ohne ihn stimmt die angezeigte Spieldauer.
        gfp.bWriteVbrTag = false

        val rc = lame.lame_init_params(gfp)
        if (rc < 0) {
            try { out.close() } catch (_: Throwable) {}
            throw IllegalStateException(
                "Der MP3-Kodierer nimmt diese Einstellung nicht an " +
                    "(${sampleRate / 1000} kHz, ${if (channels == 2) "Stereo" else "Mono"}, " +
                    "${gfp.brate} kbit/s)."
            )
        }
    }

    override fun write(data: ByteArray, length: Int) {
        val bytesPerFrame = 2 * channels
        val frames = length / bytesPerFrame
        if (frames <= 0) return

        if (left.size < frames) {
            left = IntArray(frames)
            right = IntArray(frames)
        }

        // LAME erwartet die 16-Bit-Werte auf 32 Bit hochgeschoben.
        var b = 0
        for (i in 0 until frames) {
            val l = ((data[b].toInt() and 0xFF) shl 16) or ((data[b + 1].toInt() and 0xFF) shl 24)
            b += 2
            left[i] = l
            if (channels >= 2) {
                right[i] = ((data[b].toInt() and 0xFF) shl 16) or
                    ((data[b + 1].toInt() and 0xFF) shl 24)
                b += 2
            } else {
                right[i] = l
            }
        }

        // Von LAME empfohlene Groesse: 1,25 Byte je Sample plus fester Zuschlag.
        val needed = frames * 5 / 4 + 7200
        if (encoded.size < needed) encoded = ByteArray(needed)

        val n = lame.lame_encode_buffer_int(gfp, left, right, frames, encoded, 0, encoded.size)
        if (n < 0) throw IllegalStateException("MP3-Kodierung fehlgeschlagen (Code $n).")
        if (n > 0) out.write(encoded, 0, n)
    }

    override fun close() {
        try {
            val tail = ByteArray(7200)
            val n = lame.lame_encode_flush(gfp, tail, 0, tail.size)
            if (n > 0) out.write(tail, 0, n)
            out.flush()
        } finally {
            try { lame.lame_close(gfp) } catch (_: Throwable) {}
            try { out.close() } catch (_: Throwable) {}
        }
    }

    private fun allowedBitrate(rate: Int, wish: Int): Int =
        // Unter 32 kHz arbeitet MP3 im MPEG-2-Modus, dort sind hoechstens
        // 160 kbit/s zulaessig.
        if (rate < 32000) minOf(wish, 160) else wish
}
