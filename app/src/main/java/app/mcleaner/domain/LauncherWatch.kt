package app.mcleaner.domain

import android.content.SharedPreferences
import app.mcleaner.core.launcher.AppliedLayout
import app.mcleaner.core.launcher.ApplyCheck
import app.mcleaner.core.launcher.CheckState
import app.mcleaner.core.launcher.LayoutCopy
import app.mcleaner.core.launcher.Place
import app.mcleaner.core.log.L
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

sealed interface WatchState {
    data object Idle : WatchState

    /** Applied; the all-apps window has not been opened since. [watching]: MCleaner still looks every few seconds. */
    data class Waiting(val at: Long, val watching: Boolean) : WatchState

    data object Loading : WatchState

    /** The window started and shows what was written. */
    data class Done(val at: Long) : WatchState

    /** It did not: the copy taken before «Применить» was put back ([restored]) or could not be ([failed]: why). */
    data class RolledBack(val why: CheckState, val wrong: List<String>, val restored: Boolean, val failed: String? = null) : WatchState
}

/**
 * Watches the all-apps window after «Применить» (see [ApplyCheck]) and puts the copy taken before back by itself if
 * the window shows another order or its process dies. Lives in the app's scope: the user leaves MCleaner to open the
 * window. What was applied is kept in [prefs], so a check cut short by MCleaner's end goes on at its next start.
 */
class LauncherWatch(
    private val layout: LauncherLayout,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onRolledBack: (WatchState.RolledBack) -> Unit = {},
) {
    private val _state = MutableStateFlow<WatchState>(WatchState.Idle)
    val state: StateFlow<WatchState> = _state.asStateFlow()
    private var job: Job? = null

    val pending: AppliedLayout? get() = prefs.getString(KEY, null)?.let { decode(it) }

    fun start(applied: AppliedLayout) {
        prefs.edit().putString(KEY, encode(applied)).apply()
        watch(applied)
    }

    /** Goes on watching what was applied and not yet seen, e.g. after MCleaner was restarted. */
    fun resume() {
        if (job?.isActive == true) return
        pending?.let { watch(it) }
    }

    /** «Вернуть как было»: the copy taken before «Применить». */
    suspend fun undo(): CopyResult {
        pause()
        val r = layout.restore(LayoutCopy.BEFORE_APPLY)
        if (r.ok) {
            forget()
            _state.value = WatchState.Idle
        }
        return r
    }

    /**
     * Stops watching before another layout is written, or the look at the last one would take the stopped window for a
     * crash and put its copy back in the middle. Returns when the watch is over, a return it had begun included.
     */
    suspend fun pause() {
        job?.cancelAndJoin()
    }

    /** Stops watching and forgets what was applied: another layout is being put in place by hand. */
    suspend fun stop() {
        pause()
        forget()
        _state.value = WatchState.Idle
    }

    private fun forget() = prefs.edit().remove(KEY).apply()

    private fun watch(applied: AppliedLayout) {
        job?.cancel()
        _state.value = WatchState.Waiting(applied.at, watching = true)
        job = scope.launch(Dispatchers.IO) {
            val check = ApplyCheck(applied)
            val until = clock() + WATCH_MS
            while (isActive) {
                val look = layout.look(applied.baseMaxId)
                if (look != null) {
                    val v = check.judge(look.pid, look.files, look.rows, clock(), look.crashes)
                    when (v.state) {
                        CheckState.WAITING -> if (clock() > until) {
                            _state.value = WatchState.Waiting(applied.at, watching = false)
                            L.i("Launcher", "watch: the all-apps window was not opened in ${WATCH_MS / 60_000} min, stopped looking")
                            return@launch
                        } else {
                            _state.value = WatchState.Waiting(applied.at, watching = true)
                        }
                        CheckState.LOADING -> _state.value = WatchState.Loading
                        CheckState.OK -> {
                            forget()
                            _state.value = WatchState.Done(clock())
                            L.i("Launcher", "watch: the all-apps window shows the order applied")
                            return@launch
                        }
                        CheckState.WRONG, CheckState.CRASHED -> {
                            L.w("Launcher", "watch: ${v.state} ${v.wrong.take(10)}, putting the copy back")
                            withContext(NonCancellable) {
                                val back = layout.restore(LayoutCopy.BEFORE_APPLY)
                                forget()
                                val s = WatchState.RolledBack(v.state, v.wrong, back.ok, back.why)
                                _state.value = s
                                onRolledBack(s)
                            }
                            return@launch
                        }
                    }
                }
                delay(LOOK_EVERY_MS)
            }
        }
    }

    companion object {
        private const val KEY = "launcher_applied"
        const val LOOK_EVERY_MS = 2_000L
        const val WATCH_MS = 15 * 60_000L

        fun encode(a: AppliedLayout): String = JSONObject()
            .put("at", a.at)
            .put("maxId", a.baseMaxId ?: JSONObject.NULL)
            .put("files", JSONObject().also { o -> a.files.forEach { (n, p) -> o.put(n, JSONArray(listOf(p.screenId, p.cellX, p.cellY))) } })
            .put("titles", JSONObject().also { o -> a.titles.forEach { (n, t) -> o.put(n, t) } })
            .put("shared", JSONArray(a.shared.toList()))
            .toString()

        fun decode(text: String): AppliedLayout? = runCatching {
            val o = JSONObject(text)
            val files = o.getJSONObject("files")
            val titles = o.getJSONObject("titles")
            AppliedLayout(
                files = files.keys().asSequence().associateWith { n ->
                    val p = files.getJSONArray(n)
                    Place(p.getLong(0), p.getInt(1), p.getInt(2))
                },
                titles = titles.keys().asSequence().associateWith { titles.getString(it) },
                baseMaxId = if (o.isNull("maxId")) null else o.getLong("maxId"),
                at = o.getLong("at"),
                shared = o.optJSONArray("shared")?.let { s -> (0 until s.length()).map { s.getString(it) }.toSet() }.orEmpty(),
            )
        }.getOrNull()
    }
}
