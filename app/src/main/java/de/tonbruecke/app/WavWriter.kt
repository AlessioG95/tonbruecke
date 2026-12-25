package de.tonbruecke.app

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Schreibt 16-Bit-PCM in eine WAV-Datei. Der Header wird beim Start mit
 * Platzhaltern geschrieben und beim Schliessen mit den echten Laengen gepatcht.
 */
class WavWriter(
    val file: File,
    private val sampleRate: Int,
    private val channels: Int
) {
    private val bitsPerSample = 16
    private val raf = RandomAccessFile(file, "rw")

    @Volatile
    var bytesWritten: Long = 0L
        private set

    init {
        raf.setLength(0)
        raf.write(header(0))
    }

    fun write(data: ByteArray, length: Int) {
        raf.write(data, 0, length)
        bytesWritten += length
    }

    /** Aufgenommene Dauer in Millisekunden. */
    fun durationMs(): Long {
        val bytesPerSecond = sampleRate.toLong() * channels * (bitsPerSample / 8)
        if (bytesPerSecond == 0L) return 0
        return bytesWritten * 1000 / bytesPerSecond
    }

    fun close() {
        try {
            raf.seek(0)
            raf.write(header(bytesWritten))
        } finally {
            raf.close()
        }
    }

    private fun header(dataLength: Long): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt((36 + dataLength).toInt())
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)                       // Chunk-Groesse
        buf.putShort(1)                      // PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(bitsPerSample.toShort())
        buf.put("data".toByteArray())
        buf.putInt(dataLength.toInt())
        return buf.array()
    }
}
