package app.mcleaner.core.parse

import app.mcleaner.core.model.CpuTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CpuStatParserTest {
    @Test
    fun parsesAggregateLine() {
        // user..steal = 10000+200+3000+50000+500+0+100+0; idle+iowait = 50500
        assertEquals(CpuTimes(idle = 50_500, total = 63_800), CpuStatParser.parse(Fixtures.read("proc_stat_1.txt")))
    }

    @Test
    fun usageBetweenTwoSnapshots() {
        val a = CpuStatParser.parse(Fixtures.read("proc_stat_1.txt"))!!
        val b = CpuStatParser.parse(Fixtures.read("proc_stat_2.txt"))!!
        // total delta 1800, idle delta 900 -> 50 %
        assertEquals(50, CpuStatParser.usagePercent(a, b))
    }

    @Test
    fun zeroDelta_isZero() {
        val a = CpuTimes(10, 100)
        assertEquals(0, CpuStatParser.usagePercent(a, a))
    }

    @Test
    fun garbage_null() {
        assertNull(CpuStatParser.parse("Permission denied"))
    }

    @Test
    fun `per core lines in order`() = assertEquals(
        listOf(CpuTimes(idle = 297911, total = 302695), CpuTimes(idle = 298306, total = 303035)),
        CpuStatParser.perCore("cpu  4199 440 4704 596113 104 0 170 0 0 0\ncpu0 2102 216 2371 297876 35 0 95 0 0 0\ncpu1 2097 224 2333 298237 69 0 75 0 0 0\nintr 1\n"),
    )

    @Test
    fun `offline core keeps numbering`() = assertEquals(
        listOf(CpuTimes(idle = 4, total = 10), CpuTimes(0, 0), CpuTimes(idle = 5, total = 10)),
        CpuStatParser.perCore("cpu0 1 1 4 4 0 0 0 0\ncpu2 1 1 3 5 0 0 0 0\n"),
    )

    @Test
    fun `load of each core, null for one that is off`() {
        val prev = listOf(CpuTimes(100, 200), CpuTimes(100, 200), CpuTimes(100, 200), CpuTimes(0, 0))
        val cur = listOf(CpuTimes(125, 300), CpuTimes(200, 300), CpuTimes(0, 0), CpuTimes(50, 100))
        // Off now; just switched on, so there is nothing to compare with.
        assertEquals(listOf(75, 0, null, null), CpuStatParser.coreUsage(prev, cur))
        assertEquals(emptyList<Int?>(), CpuStatParser.coreUsage(emptyList(), emptyList()))
        // The kernel lists only cores that are on: the last ones going off must not shorten the list.
        assertEquals(listOf(75, null, null, null), CpuStatParser.coreUsage(prev, cur.take(1)))
        // More cores than before: the new one has no earlier reading.
        assertEquals(listOf(75, null), CpuStatParser.coreUsage(prev.take(1), cur.take(2)))
    }
}
