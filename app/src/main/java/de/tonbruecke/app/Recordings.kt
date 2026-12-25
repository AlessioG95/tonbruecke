package de.tonbruecke.app

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Environment
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Recording(
    val file: File,
    val name: String,
    val sizeLabel: String,
    val dateLabel: String
)

object Recordings {

    private const val TAG = "Recordings"

    fun dir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun list(context: Context): List<Recording> =
        dir(context).listFiles { f ->
            f.isFile && RecordFormat.extensions.contains(f.extension.lowercase())
        }
            ?.sortedByDescending { it.lastModified() }
            ?.map {
                Recording(
                    file = it,
                    name = it.name,
                    sizeLabel = sizeLabel(it.length()),
                    dateLabel = SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.GERMANY)
                        .format(Date(it.lastModified()))
                )
            } ?: emptyList()

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = RecordFormat.forFile(file.name)?.mimeType ?: "audio/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Aufnahme teilen"))
    }

    fun delete(file: File): Boolean = file.delete()

    /** Der Teil vor der Endung - das, was sich umbenennen laesst. */
    fun baseName(file: File): String = file.nameWithoutExtension

    /**
     * Benennt eine Aufnahme um und behaelt die Endung bei.
     * Gibt eine Meldung zurueck, wenn es nicht geklappt hat, sonst null.
     */
    fun rename(file: File, newBase: String): String? {
        val clean = newBase.trim().replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), "_")
        if (clean.isEmpty()) return "Der Name darf nicht leer sein."
        if (clean.length > 80) return "Der Name ist zu lang – höchstens 80 Zeichen."
        if (clean.startsWith(".")) return "Der Name darf nicht mit einem Punkt beginnen."

        val extension = file.extension
        val target = File(file.parentFile, if (extension.isEmpty()) clean else "$clean.$extension")
        if (target.absolutePath == file.absolutePath) return null
        if (target.exists()) return "Es gibt schon eine Aufnahme mit diesem Namen."

        return try {
            if (file.renameTo(target)) null else "Das Umbenennen hat nicht geklappt."
        } catch (t: Throwable) {
            Log.e(TAG, "Umbenennen fehlgeschlagen", t)
            "Das Umbenennen hat nicht geklappt: ${t.message}"
        }
    }

    private fun sizeLabel(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.GERMANY, "%.1f MB", bytes / 1024.0 / 1024.0)
        else -> String.format(Locale.GERMANY, "%.0f KB", bytes / 1024.0)
    }
}

/**
 * Wiedergabe fuer die Kontrolle direkt in der App: starten, anhalten,
 * fortsetzen und an eine beliebige Stelle springen.
 */
class Player {

    private var mp: MediaPlayer? = null

    /** Dateiname der gerade geladenen Aufnahme, oder null. */
    var loaded: String? = null
        private set

    val isPlaying: Boolean
        get() = try { mp?.isPlaying == true } catch (_: Throwable) { false }

    val positionMs: Int
        get() = try { mp?.currentPosition ?: 0 } catch (_: Throwable) { 0 }

    val durationMs: Int
        get() = try {
            val d = mp?.duration ?: 0
            if (d > 0) d else 0
        } catch (_: Throwable) { 0 }

    /** Startet die Datei, oder haelt sie an bzw. setzt sie fort, wenn sie schon laeuft. */
    fun toggle(file: File, onFinished: () -> Unit): String? {
        val current = mp
        if (current != null && loaded == file.name) {
            try {
                if (current.isPlaying) current.pause() else current.start()
            } catch (t: Throwable) {
                Log.e("Player", "Umschalten fehlgeschlagen", t)
            }
            return loaded
        }
        stop()
        return try {
            mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    // this@Player, sonst traefe stop() den MediaPlayer selbst.
                    this@Player.stop()
                    onFinished()
                }
                prepare()
                start()
            }
            loaded = file.name
            loaded
        } catch (t: Throwable) {
            Log.e("Player", "Wiedergabe fehlgeschlagen", t)
            stop()
            null
        }
    }

    fun seekTo(ms: Int) {
        try { mp?.seekTo(ms.coerceAtLeast(0)) } catch (t: Throwable) {
            Log.w("Player", "Springen fehlgeschlagen", t)
        }
    }

    fun stop() {
        try {
            mp?.stop()
            mp?.release()
        } catch (_: Throwable) {
        }
        mp = null
        loaded = null
    }
}
