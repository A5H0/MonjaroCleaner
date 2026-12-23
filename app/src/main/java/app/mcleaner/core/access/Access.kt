package app.mcleaner.core.access

import app.mcleaner.core.i18n.tr
import app.mcleaner.privileged.ShizukuState

/** MCleaner's own root, through the root manager already on the unit (SuperSU on the Monjaro). */
enum class RootState {
    /** No `su` on the unit. */
    NO_SU,

    /** There is one, but the user has not turned it on. */
    OFF,
    CONNECTING,

    /** The root manager said no, or nobody answered its question. */
    DENIED,

    /** Root was given, but the helper did not start or cannot do what MCleaner needs. */
    FAILED,
    READY,
}

/** How MCleaner gets its full mode: own root first, Shizuku otherwise. */
data class AccessState(val root: RootState, val shizuku: ShizukuState) {
    val viaRoot: Boolean get() = root == RootState.READY
    val ready: Boolean get() = viaRoot || shizuku == ShizukuState.READY

    /** Whether Shizuku's rows are worth showing. Not when root works or has not been tried, unless Shizuku is already there. */
    val offerShizuku: Boolean
        get() = when (root) {
            RootState.NO_SU, RootState.DENIED, RootState.FAILED -> true
            RootState.OFF, RootState.CONNECTING -> shizuku != ShizukuState.NOT_INSTALLED
            RootState.READY -> false
        }
}

/** Being uid 0 is not enough: a root manager may show its shell another view of the storage. */
object RootCheck {
    const val COMMAND = "id -u; ls -d /storage/emulated/0/Android/data 2>/dev/null; pm path app.mcleaner 2>/dev/null | head -n 1; " +
        "dumpsys -l >/dev/null 2>&1 && echo services-ok; true"

    /** What is missing; empty when root will do. */
    fun problems(out: String): List<String> {
        val lines = out.lines().map { it.trim() }
        val uid = lines.first().ifEmpty { "?" }
        return listOfNotNull(
            "uid $uid".takeIf { uid != "0" },
            tr("память", "storage").takeIf { "/storage/emulated/0/Android/data" !in lines },
            tr("список приложений", "package manager").takeIf { lines.none { it.startsWith("package:") } },
            tr("системные службы", "system services").takeIf { "services-ok" !in lines },
        )
    }
}

/** Right after a boot the root manager's daemon may still be starting. */
object RootRetry {
    private val PAUSES = listOf(3_000L, 10_000L, 30_000L, 60_000L)

    /** Pause before the next try after [failed] failed ones; null: give up until something asks again. */
    fun pauseMs(failed: Int): Long? = PAUSES.getOrNull(failed - 1)

    /** Every worker and every opening of the app asks; after giving up, not again for a while (the manager may show each try). */
    fun mayStart(gaveUpAtMs: Long?, nowMs: Long): Boolean = gaveUpAtMs == null || nowMs - gaveUpAtMs >= 10 * 60_000L
}

/** «Удалить Shizuku»: only once MCleaner surely manages without it, since starting it again may need a laptop. */
object ShizukuRemoval {
    /** Starts of the unit in which own root must have worked: the second one shows that it lasts. */
    const val ENOUGH_BOOTS = 2

    sealed interface Verdict {
        data object NotInstalled : Verdict
        data object NoRoot : Verdict

        /** Root has worked in one boot only: whether the permission stays after a restart is not known yet. */
        data object WaitForRestart : Verdict
        data class UsedBy(val apps: List<String>) : Verdict

        /** The apps could not be listed. */
        data object Unknown : Verdict
        data object Allowed : Verdict
    }

    /** [rootBoots]: in how many starts of the unit own root worked. [otherApps]: names of other apps made for Shizuku, null if unknown. */
    fun verdict(installed: Boolean, rootReady: Boolean, rootBoots: Int, otherApps: List<String>?): Verdict = when {
        !installed -> Verdict.NotInstalled
        !rootReady -> Verdict.NoRoot
        otherApps == null -> Verdict.Unknown
        otherApps.isNotEmpty() -> Verdict.UsedBy(otherApps)
        rootBoots < ENOUGH_BOOTS -> Verdict.WaitForRestart
        else -> Verdict.Allowed
    }

    /** Whether to ask the user about Shizuku: once, and only while it could go. [answer]: true — remove it by itself, false — keep it. */
    fun ask(verdict: Verdict?, answer: Boolean?): Boolean = answer == null && (verdict == Verdict.WaitForRestart || verdict == Verdict.Allowed)

    /** Whether MCleaner should still start Shizuku after a boot: for itself, or for others (null: unknown, so yes). */
    fun startStillNeeded(rootReady: Boolean, otherApps: List<String>?): Boolean = !rootReady || otherApps == null || otherApps.isNotEmpty()

    fun uses(permissions: List<String>, providers: List<String>): Boolean =
        permissions.any { it.startsWith("moe.shizuku.manager.permission.") } || "rikka.shizuku.ShizukuProvider" in providers
}

/** Own root was turned on but does not come back (the permission was taken away, the root manager is gone). */
object RootLoss {
    enum class Next {
        NOTHING,

        /** Shizuku is started without the user; that reports its own failure. */
        START,
        OFFER_START,
        OFFER_GRANT,
        OFFER_INSTALL,
    }

    fun next(access: AccessState, shizukuAutostart: Boolean): Next = when {
        access.ready || access.root == RootState.OFF || access.root == RootState.CONNECTING -> Next.NOTHING
        access.shizuku == ShizukuState.NOT_INSTALLED -> Next.OFFER_INSTALL
        access.shizuku == ShizukuState.NOT_RUNNING && shizukuAutostart -> Next.START
        access.shizuku == ShizukuState.NO_PERMISSION -> Next.OFFER_GRANT
        else -> Next.OFFER_START
    }
}
