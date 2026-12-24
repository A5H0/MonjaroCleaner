package app.mcleaner.core.parse

import org.junit.Assert.assertEquals
import org.junit.Test

class ThermalParserTest {
    @Test
    fun `no zones on the head unit - the shell answered, so stop asking`() {
        // On the car `cat thermal_zone*/temp` exits 1 with no output; the old check needed exit 0 and asked
        // every second while «Обзор» was open (867 failed root calls on 2026-12-24).
        assertEquals(ThermalParser.Reading(null, missing = true), ThermalParser.parse("end\n"))
    }

    @Test
    fun `no answer from the shell is not taken as no zones`() {
        assertEquals(ThermalParser.Reading(null, missing = false), ThermalParser.parse(""))
    }

    @Test
    fun `millidegrees and degrees, the hottest plausible zone`() {
        assertEquals(ThermalParser.Reading(48, missing = false), ThermalParser.parse("41000\n48200\n-5\n200000\nend\n"))
        assertEquals(ThermalParser.Reading(37, missing = false), ThermalParser.parse("37\nend"))
    }
}
