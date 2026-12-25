package de.tonbruecke.app

import android.content.Context
import android.media.AudioDeviceInfo

/**
 * Merkt sich Ein- und Ausgabegeraete, die schon einmal angeschlossen waren.
 *
 * Damit lassen sich Geraete auch dann auswaehlen, wenn sie gerade nicht da
 * sind: die Tonbruecke nimmt sie automatisch, sobald sie wieder auftauchen.
 *
 * Die von Android vergebene Geraete-ID aendert sich bei jedem Verbinden, taugt
 * also nicht zum Wiedererkennen. Gemerkt wird deshalb Bauart plus Geraetename.
 */
object KnownDevices {

    private const val PREFS = "tonbruecke_geraete"
    private const val SEP = "\u0001"
    private const val MAX = 24

    /** Eingebaute Geraete sind immer da und brauchen keinen Eintrag. */
    private val builtIn = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        AudioDeviceInfo.TYPE_TELEPHONY
    )

    data class Stored(val key: String, val name: String, val kind: String, val type: Int)

    private fun slot(input: Boolean) = if (input) "eingaenge" else "ausgaenge"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun remember(context: Context, input: Boolean, items: List<AudioDeviceItem>) {
        val worth = items.filter { !it.isSystemDefault && it.type !in builtIn }
        if (worth.isEmpty()) return

        val p = prefs(context)
        val stored = p.getStringSet(slot(input), emptySet()).orEmpty().toMutableList()
        var changed = false

        for (d in worth) {
            val line = listOf(d.key, d.name, d.kind, d.type.toString()).joinToString(SEP)
            val existing = stored.indexOfFirst { it.substringBefore(SEP) == d.key }
            if (existing < 0) {
                stored.add(line)
                changed = true
            } else if (stored[existing] != line) {
                stored[existing] = line
                changed = true
            }
        }
        if (!changed) return
        val trimmed = if (stored.size > MAX) stored.takeLast(MAX) else stored
        p.edit().putStringSet(slot(input), trimmed.toSet()).apply()
    }

    fun all(context: Context, input: Boolean): List<Stored> =
        prefs(context).getStringSet(slot(input), emptySet()).orEmpty().mapNotNull { line ->
            val parts = line.split(SEP)
            if (parts.size < 4) return@mapNotNull null
            val type = parts[3].toIntOrNull() ?: return@mapNotNull null
            Stored(parts[0], parts[1], parts[2], type)
        }.sortedBy { it.name.lowercase() }

    fun forgetAll(context: Context) {
        prefs(context).edit()
            .remove(slot(true))
            .remove(slot(false))
            .apply()
    }
}
