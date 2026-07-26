package de.tonbruecke.app

/** Dateiformat, in dem eine Aufnahme abgelegt wird. */
enum class RecordFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
    val compressed: Boolean,
    val note: String
) {
    WAV(
        label = "WAV",
        extension = "wav",
        mimeType = "audio/wav",
        compressed = false,
        note = "unkomprimiert, volle Qualität – rund 10 MB je Minute"
    ),
    MP3(
        label = "MP3",
        extension = "mp3",
        mimeType = "audio/mpeg",
        compressed = true,
        note = "läuft auf jedem Gerät – rund 1,5 MB je Minute"
    );

    companion object {
        val extensions: Set<String> = values().map { it.extension }.toSet()

        fun forFile(name: String): RecordFormat? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return values().firstOrNull { it.extension == ext }
        }
    }
}

/** Datenrate für komprimierte Formate. */
enum class RecordQuality(val kbps: Int, val label: String, val note: String) {
    SPARSAM(128, "128 kbit/s", "sparsam – für Sprache und Mitschnitte völlig ausreichend"),
    GUT(192, "192 kbit/s", "empfohlen – guter Kompromiss aus Klang und Dateigröße"),
    HOCH(320, "320 kbit/s", "höchste Stufe – für Musik, Dateien werden entsprechend größer");

    companion object {
        val standard = GUT
    }
}
