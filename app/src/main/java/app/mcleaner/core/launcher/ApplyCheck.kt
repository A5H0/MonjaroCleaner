package app.mcleaner.core.launcher

/**
 * What «Применить» wrote: [files] (cdu name → place), [titles] (cdu name → title) and the newest row id of the base
 * after its cleanup, [baseMaxId]: the launcher's next cold start adds its copy of the layout after it. [shared]: titles
 * of more than one app; they have one file, so one of the icons always lands elsewhere and says nothing of the order.
 */
data class AppliedLayout(
    val files: Map<String, Place>,
    val titles: Map<String, String>,
    val baseMaxId: Long?,
    val at: Long,
    val shared: Set<String> = emptySet(),
)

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
 * (seen on the car 2026-12-24), so both must say what was written. An icon both have shown in its place is right for
 * good: if it is elsewhere later, the user moved it in the window.
 */
class ApplyCheck(private val applied: AppliedLayout, private val settleMs: Long = SETTLE_MS) {
    private val seen = mutableSetOf<Int>()
    private var startedAt: Long? = null
    private var wrongLooks = 0
    private val shown = mutableSetOf<String>()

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
            if (title in applied.shared || name in shown) return@mapNotNull null
            val item = files[name]
            val inFile = item?.let { Place(it.screenId, it.cellX, it.cellY) }
            val inBase = rows[title]
            if (inFile == place && inBase == place) shown += name
            title.takeIf { inFile != place || (inBase != null && inBase != place) }
        }
        // The launcher rewrites its files while it starts: a file caught half written is not yet a wrong order.
        if (wrong.isNotEmpty()) return if (++wrongLooks >= WRONG_LOOKS) Verdict(CheckState.WRONG, wrong) else Verdict(CheckState.LOADING)
        wrongLooks = 0
        val allWritten = applied.titles.all { (name, title) -> name in shown || title in rows }
        return Verdict(if (allWritten || now - started >= settleMs) CheckState.OK else CheckState.LOADING)
    }

    companion object {
        /** A cold start took 11–21 s with the overgrown base; without the old copies far less. */
        const val SETTLE_MS = 40_000L
        const val WRONG_LOOKS = 2
    }
}
