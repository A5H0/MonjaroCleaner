package app.mcleaner.ui.maintenance

import app.mcleaner.core.i18n.tr
import app.mcleaner.core.maintenance.CompileProgress
import app.mcleaner.core.maintenance.CompileStage
import app.mcleaner.core.maintenance.Dexopt
import app.mcleaner.core.maintenance.LaunchTime
import kotlin.math.abs

/** A compile result in plain words: what changed and what to expect from it. */
object CompileText {
    /** Changes within this many percent are measurement noise. */
    private const val NOISE_PERCENT = 5

    fun status(s: String?): String = when {
        s == null -> "—"
        s == "speed" || s == "everything" -> tr("полностью", "fully")
        s == "speed-profile" -> tr("по профилю", "by profile")
        Dexopt.rank(s) >= Dexopt.rank("quicken") -> tr("облегчённо", "light")
        else -> tr("не скомпилировано", "not compiled")
    }

    /** What the run is doing now; [name]: an app's label. */
    fun headline(p: CompileProgress, name: (String) -> String): String = when {
        p.current != null -> tr("Компилирую: ", "Compiling: ") + name(p.current)
        p.checking -> tr("Проверяю результат…", "Checking the result…")
        else -> tr("Готовлюсь к компиляции…", "Getting ready to compile…")
    }

    /** One app of the run: [before] is its state when the run began, [mode] is what it is compiled to. */
    fun stage(stage: CompileStage, before: String?, mode: String): String = when (stage) {
        CompileStage.WAITING -> tr("ждёт", "waiting")
        CompileStage.RUNNING -> status(before) + " → " + status(mode)
        CompileStage.DONE -> tr("готово: ", "done: ") + status(mode)
        CompileStage.FAILED -> tr("не удалось", "failed")
    }

    /** The folded block: how many apps are worth compiling and how many are prepared. */
    fun summary(plan: Int, ready: Int): String = when {
        plan > 0 -> tr("Стоит скомпилировать: $plan · готово: $ready", "Worth compiling: $plan · done: $ready")
        ready > 0 -> tr("Всё скомпилировано: $ready", "All compiled: $ready")
        else -> tr("Компилировать нечего", "Nothing to compile")
    }

    /** "2:05". */
    fun elapsed(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return "${s / 60}:" + (s % 60).toString().padStart(2, '0')
    }

    fun outcome(before: String?, after: String?, ok: Boolean, refused: Boolean = false): String {
        if (!ok && refused) return tr("Android отказался компилировать — пропущу, пока приложение не обновится", "Android refused to compile it — skipped until the app updates")
        if (!ok) return tr("не удалось скомпилировать — попробую в следующий раз", "could not compile — will try next time")
        if (before == null || after == null || Dexopt.rank(after) <= Dexopt.rank(before)) {
            return status(after ?: before) + tr(": без изменений", ": no change")
        }
        val gain = when {
            Dexopt.rank(before) >= Dexopt.rank(Dexopt.PROFILE) ->
                tr("разница будет небольшой", "expect a small difference")
            Dexopt.rank(before) >= Dexopt.rank("verify") ->
                tr("должно открываться быстрее", "should open faster")
            else ->
                tr("должно открываться заметно быстрее", "should open noticeably faster")
        }
        return status(before) + " → " + status(after) + ": " + gain
    }

    fun launch(beforeMs: Int?, afterMs: Int?): String {
        if (beforeMs == null || afterMs == null) {
            val b = beforeMs?.let { tr("$it мс", "$it ms") } ?: tr("не замерен", "not measured")
            val a = afterMs?.let { tr("$it мс", "$it ms") } ?: tr("не замерен", "not measured")
            return tr("запуск до: $b, после: $a", "start-up before: $b, after: $a")
        }
        val head = tr("запуск $beforeMs → $afterMs мс, ", "start-up $beforeMs → $afterMs ms, ")
        val p = LaunchTime.changePercent(beforeMs, afterMs) ?: return head.trimEnd(',', ' ')
        return head + when {
            abs(p) <= NOISE_PERCENT -> tr("без заметной разницы", "no noticeable difference")
            p < 0 -> tr("быстрее на ${-p} %", "${-p} % faster")
            else -> tr("медленнее на $p % (разброс замера)", "$p % slower (measurement spread)")
        }
    }
}
