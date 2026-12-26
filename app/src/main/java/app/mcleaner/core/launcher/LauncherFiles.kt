package app.mcleaner.core.launcher

/** Where the car launcher keeps the all-apps window and where MCleaner keeps its copies. */
data class LauncherPaths(
    val pkg: String = PKG,
    /** The all-apps window runs in its own process; only it is stopped, never the whole launcher. */
    val process: String = "$PKG:appsvr",
    val data: String = "/data/data/$PKG",
    /** Root may write here and no cleaning of MCleaner touches it. */
    val keep: String = "/data/local/tmp/mcleaner-launcher",
) {
    val cacheUtils: String get() = "$data/cache/cacheUtils"
    val db: String get() = "$data/databases/launcher_app.db"

    companion object {
        const val PKG = "ecarx.launcher3"
    }
}

/** MCleaner's two copies of the layout: the user's own, and the one taken before every «Применить». */
enum class LayoutCopy(val dir: String) {
    SAVED("saved"),
    BEFORE_APPLY("before-apply"),
}

/** A row of the launcher's base: its title and the intent's component, `pkg/cls` with the class spelled out. */
data class BaseApp(val title: String, val component: String?)

/**
 * A title in the base: its newest row, its rows in the newest copy of the layout ([kept]) and how many apps have it
 * there ([apps]): two apps of one title share one cdu file.
 */
data class BaseTitle(val title: String, val newestId: Long, val kept: Int, val apps: Int)

/** What [LauncherRead] found. */
data class LauncherFiles(
    /** cdu file name → its bytes; files that do not read as one icon are in [broken]. */
    val files: Map<String, ByteArray>,
    val items: Map<String, PaneItem>,
    val broken: List<String>,
    /** workspaceScreens by rank; empty without the base. */
    val screenOrder: List<Long>,
    /** The newest row of every title in the base. */
    val apps: List<BaseApp>,
    /** Rows of the all-apps window in the base, and how many of them are the newest copy; null without the base. */
    val baseRows: Int?,
    val baseKept: Int?,
    val baseMaxId: Long?,
    val appsvrPid: Int?,
    /** Every title of the all-apps window in the base; empty without the base. */
    val titles: List<BaseTitle> = emptyList(),
) {
    /** Titles of more than one app: the launcher keeps one place for them, so one of the icons lands elsewhere. */
    val sharedTitles: Set<String> get() = titles.filter { it.apps > 1 }.map { it.title }.toSet()

    /** Old copies of the layout that every cold start of the window adds and never removes (a firmware bug). */
    val oldCopies: Int? get() = if (baseRows != null && baseKept != null) baseRows - baseKept else null

    /**
     * Enough old copies to slow the window down. Every opening adds one, so right after «Применить» there is always
     * one; the editor speaks of them (and offers «Применить» for them alone) only past [MANY_COPIES] of them.
     */
    val manyOldCopies: Boolean get() {
        val old = oldCopies ?: return false
        return old > MANY_COPIES * (baseKept ?: 0).coerceAtLeast(1)
    }

    override fun equals(other: Any?) = other is LauncherFiles && other.items == items && other.broken == broken &&
        other.screenOrder == screenOrder && other.apps == apps && other.baseRows == baseRows && other.baseKept == baseKept &&
        other.baseMaxId == baseMaxId && other.appsvrPid == appsvrPid && other.titles == titles &&
        other.files.keys == files.keys && files.all { (k, v) -> other.files[k].contentEquals(v) }

    override fun hashCode() = items.hashCode()

    companion object {
        /** Copies of the layout (openings of the window) that do not matter yet: 34333 rows took 11–21 s to load. */
        const val MANY_COPIES = 20
    }
}

sealed interface LauncherRead {
    data class Ok(val files: LauncherFiles) : LauncherRead
    data object NoRoot : LauncherRead
    data object NoLauncher : LauncherRead
    data class Failed(val why: String) : LauncherRead
}

/** Parsing what the scripts of [app.mcleaner.domain.LauncherLayout] print. */
object LauncherOutput {
    private val NAME = Regex("""cdu_pa_-?\d{1,11}""")

    fun isFileName(name: String): Boolean = NAME.matches(name)

    /** `F <name> <hex>` lines: the files; the rest of the script's lines go to [read]. */
    fun files(out: String): Pair<Map<String, ByteArray>, List<String>> {
        val files = linkedMapOf<String, ByteArray>()
        val broken = mutableListOf<String>()
        for (line in out.lineSequence().map { it.trim() }.filter { it.startsWith("F ") }) {
            val parts = line.split(' ', limit = 3)
            val name = parts.getOrNull(1) ?: continue
            if (!isFileName(name)) continue
            val bytes = Cdu.fromHex(parts.getOrNull(2).orEmpty())
            if (bytes == null || Cdu.decode(bytes) == null) broken += name else files[name] = bytes
        }
        return files to broken
    }

    fun read(out: String): LauncherRead {
        val lines = out.lines().map { it.trim() }
        if ("noroot" in lines) return LauncherRead.NoRoot
        if ("nolauncher" in lines) return LauncherRead.NoLauncher
        if ("end" !in lines) return LauncherRead.Failed(out.take(300))
        val (files, broken) = files(out)
        val screens = lines.filter { it.startsWith("S|") }.mapNotNull { it.split('|').getOrNull(1)?.toLongOrNull() }
        val apps = lines.filter { it.startsWith("M|") }.mapNotNull { line ->
            val p = line.split('|')
            val title = p.getOrNull(1)?.let { hexText(it) } ?: return@mapNotNull null
            BaseApp(title, p.getOrNull(2)?.let { hexText(it) }?.let { component(it) })
        }
        val titles = lines.filter { it.startsWith("K|") }.mapNotNull { line ->
            val p = line.split('|')
            val title = p.getOrNull(1)?.let { hexText(it) } ?: return@mapNotNull null
            BaseTitle(title, p.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null, p.getOrNull(3)?.toIntOrNull() ?: 0, p.getOrNull(4)?.toIntOrNull() ?: 0)
        }
        val n = lines.firstOrNull { it.startsWith("N|") }?.split('|')
        return LauncherRead.Ok(
            LauncherFiles(
                files = files,
                items = files.mapValues { Cdu.decode(it.value)!! },
                broken = broken,
                screenOrder = screens,
                apps = apps,
                baseRows = n?.getOrNull(1)?.toIntOrNull(),
                baseKept = n?.getOrNull(3)?.toIntOrNull(),
                baseMaxId = n?.getOrNull(2)?.toLongOrNull(),
                appsvrPid = pid(lines),
                titles = titles,
            ),
        )
    }

    /** `P <pid>`, `P ` when the window's process is not running. */
    fun pid(lines: List<String>): Int? = lines.firstOrNull { it.startsWith("P") && (it.length == 1 || it[1] == ' ') }
        ?.removePrefix("P")?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    /** `C <seconds.millis>`: when the window's process crashed, from the crash log (`logcat -v epoch`). */
    fun crashes(out: String): List<Long> = out.lines().map { it.trim() }.filter { it.startsWith("C ") }.mapNotNull { line ->
        line.removePrefix("C ").trim().toBigDecimalOrNull()?.movePointRight(3)?.toLong()
    }

    /** `R|<hex title>|screen|cellX|cellY`: rows the launcher wrote after a given id. */
    fun rows(out: String): Map<String, Place> = out.lines().map { it.trim() }.filter { it.startsWith("R|") }.mapNotNull { line ->
        val p = line.split('|')
        val title = p.getOrNull(1)?.let { hexText(it) } ?: return@mapNotNull null
        val screen = p.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
        val x = p.getOrNull(3)?.toIntOrNull() ?: return@mapNotNull null
        val y = p.getOrNull(4)?.toIntOrNull() ?: return@mapNotNull null
        title to Place(screen, x, y)
    }.toMap()

    /** SQLite's hex() of UTF-8 text. */
    fun hexText(hex: String): String? = Cdu.fromHex(hex)?.toString(Charsets.UTF_8)

    /** `component=pkg/.Cls` of an `Intent.toUri` string, as `pkg/pkg.Cls`. */
    fun component(intent: String): String? {
        val raw = intent.split(';').firstOrNull { it.startsWith("component=") }?.removePrefix("component=") ?: return null
        val pkg = raw.substringBefore('/', "").takeIf { it.isNotEmpty() } ?: return null
        val cls = raw.substringAfter('/', "").takeIf { it.isNotEmpty() } ?: return null
        return "$pkg/" + if (cls.startsWith(".")) pkg + cls else cls
    }
}
