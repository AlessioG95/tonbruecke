package de.tonbruecke.app

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Environment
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

    private fun sizeLabel(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.GERMANY, "%.1f MB", bytes / 1024.0 / 1024.0)
        else -> String.format(Locale.GERMANY, "%.0f KB", bytes / 1024.0)
    }
}

/** Einfache Wiedergabe fuer die Kontrolle direkt in der App. */
class Player {
    private var mp: MediaPlayer? = null
    var playing: String? = null
        private set

    fun toggle(file: File, onFinished: () -> Unit): String? {
        if (playing == file.name) {
            stop()
            return null
        }
        stop()
        mp = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                // this@Player, sonst traefe stop() den MediaPlayer statt uns
                // selbst und der Zustand bliebe auf "spielt gerade".
                this@Player.stop()
                onFinished()
            }
            prepare()
            start()
        }
        playing = file.name
        return playing
    }

    fun stop() {
        try {
            mp?.stop()
            mp?.release()
        } catch (_: Throwable) {
        }
        mp = null
        playing = null
    }
}
