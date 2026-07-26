package de.tonbruecke.app

import java.io.File

/**
 * Ein Ziel, in das die Aufnahme geschrieben wird. Die Umsetzungen bestimmen
 * das Dateiformat; die Aufnahmekette kennt nur diese drei Vorgänge.
 *
 * Aufgerufen wird ausschliesslich vom Schreib-Thread, nie vom Audio-Thread.
 */
interface RecordingWriter {
    val file: File

    /** Schreibt die ersten [length] Bytes 16-Bit-PCM, little endian, verzahnt. */
    fun write(data: ByteArray, length: Int)

    fun close()
}
