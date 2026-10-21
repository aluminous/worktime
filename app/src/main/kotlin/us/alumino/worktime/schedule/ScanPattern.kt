package us.alumino.worktime.schedule

/**
 * Selectable scan patterns: minute offsets relative to the slot start, ascending.
 * [key] is what Prefs stores; add a preset by adding an entry.
 */
enum class ScanPattern(val key: String, val offsets: List<Int>) {
    AROUND("around", listOf(-1, 0, 1)),
    WIDE("wide", listOf(-2, 0, 2)),
    LEADING("leading", listOf(-5, -1, 0));

    /** "−1m, 0m, +1m" style label (typographic minus). */
    val label: String
        get() = offsets.joinToString(", ") { n ->
            when {
                n < 0 -> "−${-n}m"
                n > 0 -> "+${n}m"
                else -> "0m"
            }
        }

    companion object {
        val DEFAULT = AROUND

        /** Preset for a stored [key]; [DEFAULT] if null or unknown. */
        fun fromKey(key: String?): ScanPattern = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}
