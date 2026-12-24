package app.mcleaner.core.parse

/**
 * Temperatures from the `temp` file of each `/sys/class/thermal/thermal_zoneN`, read through the shell when the
 * app itself may not.
 * The Monjaro head unit has no thermal zones at all (nor hwmon; checked 2026-12-24): `cat` of the glob then
 * exits 1 with no output. [COMMAND] ends with a marker, so a finished read with no numbers is told apart from
 * a shell that did not answer.
 */
object ThermalParser {
    const val COMMAND = "cat /sys/class/thermal/thermal_zone*/temp 2>/dev/null; echo end"

    /** [missing]: the shell answered and the unit has no readable zone, so asking again is pointless. */
    data class Reading(val celsius: Int?, val missing: Boolean)

    fun parse(out: String): Reading {
        val lines = out.lines().map { it.trim() }
        val finished = "end" in lines
        val values = lines.mapNotNull { it.toLongOrNull() }
        return Reading(celsius(values), missing = finished && values.isEmpty())
    }

    /** Zones report millidegrees or degrees; the hottest plausible one counts. */
    fun celsius(values: List<Long>): Int? =
        values.map { if (it > 1000) it / 1000 else it }.filter { it in 1..150 }.maxOrNull()?.toInt()
}
