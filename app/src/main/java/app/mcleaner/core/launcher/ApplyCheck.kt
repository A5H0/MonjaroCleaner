package app.mcleaner.core.launcher

/**
 * What «Применить» wrote: [files] (cdu name → place), [titles] (cdu name → title) and the newest row id of the base
 * after its cleanup, [baseMaxId]: the launcher's next cold start adds its copy of the layout after it.
 */
data class AppliedLayout(val files: Map<String, Place>, val titles: Map<String, String>, val baseMaxId: Long?, val at: Long)

enum class CheckState {
    /** The window has not been opened since. */
    WAITING,

    /** It is starting: its copy of the layout is not all written yet. */
    LOADING,
    OK,

    /** It shows another order than the one written. */
    WRONG,

    /** Its process died or restarted. */
    CRASHED,
}

data class Verdict(val state: CheckState, val wrong: List<String> = emptyList())

/**
 * Judges the all-apps window after «Применить», one look at a time: its process, its cdu files and the rows it wrote
 * to the base. It reads the files at every cold start, rewrites them and adds a copy of what it shows to the base
 * (seen on the car 2026-12-24), so both must say what was written.
 */
class ApplyCheck(private val applied: AppliedLayout, private val settleMs: Long = SETTLE_MS) {
    private val seen = mutableSetOf<Int>()
    private var startedAt: Long? = null
    private var wrongLooks = 0

    /**
     * [crashes]: when the window's process crashed, from the crash log. A crash on start can come and go between two
     * looks, so a crash logged after the apply counts even when the process was never caught alive.
     */
    fun judge(pid: Int?, files: Map<String, PaneItem>, rows: Map<String, Place>, now: Long, crashes: List<Long> = emptyList()): Verdict {
        if (crashes.any { it >= applied.at }) return Verdict(CheckState.CRASHED)
        if (pid == null) return Verdict(if (seen.isEmpty()) CheckState.WAITING else CheckState.CRASHED)
        seen += pid
        if (seen.size > 1) return Verdict(CheckState.CRASHED)
        val started = startedAt ?: now.also { startedAt = it }
        val wrong = applied.files.mapNotNull { (name, place) ->
            val title = applied.titles[name] ?: name
            val item = files[name]
            val inFile = item?.let { Place(it.screenId, it.cellX, it.cellY) }
            val inBase = rows[title]
            title.takeIf { inFile != place || (inBase != null && inBase != place) }
        }
        // The launcher rewrites its files while it starts: a file caught half written is not yet a wrong order.
        if (wrong.isNotEmpty()) return if (++wrongLooks >= WRONG_LOOKS) Verdict(CheckState.WRONG, wrong) else Verdict(CheckState.LOADING)
        wrongLooks = 0
        val allWritten = applied.titles.values.all { it in rows }
        return Verdict(if (allWritten || now - started >= settleMs) CheckState.OK else CheckState.LOADING)
    }

    companion object {
        /** A cold start took 11–21 s with the overgrown base; without the old copies far less. */
        const val SETTLE_MS = 40_000L
        const val WRONG_LOOKS = 2
    }
}
