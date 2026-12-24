package app.mcleaner.core.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class ApplyCheckTest {
    private val applied = AppliedLayout(
        files = mapOf("cdu_pa_1" to Place(1, 0, 0), "cdu_pa_2" to Place(1, 1, 0)),
        titles = mapOf("cdu_pa_1" to "A", "cdu_pa_2" to "B"),
        baseMaxId = 100,
        at = 0,
    )
    private val asWritten = mapOf("cdu_pa_1" to PaneItem("A", 1, 0, 0), "cdu_pa_2" to PaneItem("B", 1, 1, 0))
    private val rowsAsWritten = mapOf("A" to Place(1, 0, 0), "B" to Place(1, 1, 0))

    @Test
    fun `before the window is opened it waits`() {
        assertEquals(CheckState.WAITING, ApplyCheck(applied).judge(null, asWritten, emptyMap(), 0).state)
    }

    @Test
    fun `the window started and wrote the order it was given`() {
        val c = ApplyCheck(applied)
        assertEquals(CheckState.LOADING, c.judge(7, asWritten, mapOf("A" to Place(1, 0, 0)), 1_000).state)
        assertEquals(CheckState.OK, c.judge(7, asWritten, rowsAsWritten, 3_000).state)
    }

    @Test
    fun `a window that writes nothing to its base is fine once its files hold the order for a while`() {
        val c = ApplyCheck(applied, settleMs = 10_000)
        assertEquals(CheckState.LOADING, c.judge(7, asWritten, emptyMap(), 1_000).state)
        assertEquals(CheckState.OK, c.judge(7, asWritten, emptyMap(), 11_000).state)
    }

    @Test
    fun `another order twice in a row is wrong, once may be a file caught half written`() {
        val c = ApplyCheck(applied)
        val moved = asWritten + ("cdu_pa_2" to PaneItem("B", 2, 0, 0))
        assertEquals(CheckState.LOADING, c.judge(7, moved, emptyMap(), 1_000).state)
        assertEquals(Verdict(CheckState.WRONG, listOf("B")), c.judge(7, moved, emptyMap(), 3_000))
        // The base says otherwise, or a file is gone.
        val d = ApplyCheck(applied)
        d.judge(7, asWritten, rowsAsWritten + ("A" to Place(5, 0, 0)), 1_000)
        assertEquals(Verdict(CheckState.WRONG, listOf("A")), d.judge(7, asWritten, rowsAsWritten + ("A" to Place(5, 0, 0)), 2_000))
        val e = ApplyCheck(applied)
        e.judge(7, asWritten - "cdu_pa_1", emptyMap(), 1_000)
        assertEquals(Verdict(CheckState.WRONG, listOf("A")), e.judge(7, asWritten - "cdu_pa_1", emptyMap(), 2_000))
    }

    @Test
    fun `a half written file seen once does not count`() {
        val c = ApplyCheck(applied)
        assertEquals(CheckState.LOADING, c.judge(7, asWritten - "cdu_pa_1", emptyMap(), 1_000).state)
        assertEquals(CheckState.OK, c.judge(7, asWritten, rowsAsWritten, 2_000).state)
    }

    @Test
    fun `the process gone or started again after it was seen is a crash`() {
        val c = ApplyCheck(applied)
        c.judge(7, asWritten, emptyMap(), 1_000)
        assertEquals(CheckState.CRASHED, c.judge(null, asWritten, emptyMap(), 2_000).state)
        val d = ApplyCheck(applied)
        d.judge(7, asWritten, emptyMap(), 1_000)
        assertEquals(CheckState.CRASHED, d.judge(8, asWritten, rowsAsWritten, 2_000).state)
    }

    @Test
    fun `a crash logged after the apply is a crash even when the process was never caught alive`() {
        val c = ApplyCheck(applied.copy(at = 10_000))
        assertEquals(CheckState.WAITING, c.judge(null, asWritten, emptyMap(), 11_000, crashes = listOf(9_000)).state)
        assertEquals(CheckState.CRASHED, c.judge(null, asWritten, emptyMap(), 13_000, crashes = listOf(9_000, 12_500)).state)
        val d = ApplyCheck(applied.copy(at = 10_000))
        assertEquals(CheckState.CRASHED, d.judge(7, asWritten, rowsAsWritten, 13_000, crashes = listOf(12_000)).state)
    }
}
