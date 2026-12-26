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

/** How MCleaner gets its full mode: through [adb]; null: own root first, Shizuku otherwise (not used in this fork). */
data class AccessState(val root: RootState, val shizuku: ShizukuState, val adb: AdbState? = null) {
    val viaRoot: Boolean get() = root == RootState.READY
    val ready: Boolean get() = if (adb != null) adb.ready else viaRoot || shizuku == ShizukuState.READY

    val connecting: Boolean get() = if (adb != null) adb == AdbState.CONNECTING else root == RootState.CONNECTING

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
        data class WaitForRestart(val supporting: List<String> = emptyList()) : Verdict

        /** [rootLasts]: only these [apps] keep it, so the user may still remove it by hand. */
        data class UsedBy(val apps: List<String>, val rootLasts: Boolean) : Verdict

        /** The apps could not be listed. */
        data object Unknown : Verdict

        /** [supporting]: apps that could work with Shizuku but have no access to it, to be named to the user. */
        data class Allowed(val supporting: List<String> = emptyList()) : Verdict
    }

    /** [rootBoots]: in how many starts of the unit own root worked. [otherApps]: null if unknown. */
    fun verdict(installed: Boolean, rootReady: Boolean, rootBoots: Int, otherApps: ShizukuApps?): Verdict = when {
        !installed -> Verdict.NotInstalled
        !rootReady -> Verdict.NoRoot
        otherApps == null -> Verdict.Unknown
        otherApps.using.isNotEmpty() -> Verdict.UsedBy(otherApps.using, rootBoots >= ENOUGH_BOOTS)
        rootBoots < ENOUGH_BOOTS -> Verdict.WaitForRestart(otherApps.supporting)
        else -> Verdict.Allowed(otherApps.supporting)
    }

    /** [despite]: the apps using it that the user was told about and agreed to leave without it. */
    fun mayRemove(verdict: Verdict, despite: List<String> = emptyList()): Boolean =
        verdict is Verdict.Allowed || (verdict is Verdict.UsedBy && verdict.rootLasts && despite.containsAll(verdict.apps))

    /** Whether to ask the user about Shizuku: once, and only while it could go. [answer]: true — remove it by itself, false — keep it. */
    fun ask(verdict: Verdict?, answer: Boolean?): Boolean = answer == null && (verdict is Verdict.WaitForRestart || verdict is Verdict.Allowed)

    /** Whether to say on «Обзор» which apps hold it: once it could go by hand and until the user chose to keep it. */
    fun explain(verdict: Verdict?, answer: Boolean?): Boolean = answer != false && verdict is Verdict.UsedBy && verdict.rootLasts

    /** Whether MCleaner should still start Shizuku after a boot: for itself, or for others (null: unknown, so yes). */
    fun startStillNeeded(rootReady: Boolean, otherApps: ShizukuApps?): Boolean = !rootReady || otherApps == null || otherApps != ShizukuApps()

    /** From `pm list users`. */
    fun onlyUser(users: String): Boolean = users.lines().count { "UserInfo{" in it } == 1

    /** [apps]: package and label. Labels can be the same, and a consent holds only for the apps the user was told about. */
    fun names(apps: List<Pair<String, String>>): List<String> {
        val same = apps.groupingBy { it.second }.eachCount()
        return apps.map { (pkg, label) -> if (same.getValue(label) > 1) "$label ($pkg)" else label }.sorted()
    }

    enum class Use { NONE, SUPPORTS, USES }

    /**
     * Shizuku writes an access given for good down as an ordinary Android permission of the app. [permissions]: requested
     * ones and whether they are granted. [here]: installed for this user; the grants of others cannot be seen.
     */
    fun use(permissions: Map<String, Boolean>, providers: List<String>, here: Boolean): Use {
        val access = permissions.filterKeys { it.startsWith("moe.shizuku.manager.permission.") }
        return when {
            access.isEmpty() -> if ("rikka.shizuku.ShizukuProvider" in providers) Use.USES else Use.NONE
            !here || access.values.any { it } -> Use.USES
            else -> Use.SUPPORTS
        }
    }
}

/** Names of other apps made for Shizuku: [using] were given access to it, [supporting] were not. */
data class ShizukuApps(val using: List<String> = emptyList(), val supporting: List<String> = emptyList())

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
