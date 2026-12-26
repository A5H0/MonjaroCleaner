package app.mcleaner.domain

import app.mcleaner.core.launcher.AppliedLayout
import app.mcleaner.core.launcher.Cdu
import app.mcleaner.core.launcher.LauncherFiles
import app.mcleaner.core.launcher.LauncherOutput
import app.mcleaner.core.launcher.LauncherPaths
import app.mcleaner.core.launcher.LauncherRead
import app.mcleaner.core.launcher.LayoutCopy
import app.mcleaner.core.launcher.PaneGrid
import app.mcleaner.core.launcher.PaneItem
import app.mcleaner.core.launcher.Place
import app.mcleaner.core.log.L
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote

/** [files]: cdu files in the copy; [why]: a word from the script when it failed. */
data class CopyResult(val ok: Boolean, val files: Int = 0, val why: String? = null)

/** The base after «Применить»: old copies removed, or why not. */
enum class BaseCleanup { REMOVED, SKIPPED, NO_BASE, FAILED }

sealed interface ApplyResult {
    /** [removedRows]: old copies of the layout taken out of the base. */
    data class Applied(val layout: AppliedLayout, val base: BaseCleanup, val removedRows: Int) : ApplyResult

    /** Nothing was changed: [why] says at which step it stopped. */
    data class NotStarted(val why: String) : ApplyResult

    /** Writing went wrong and the copy taken before was put back ([restored]) or could not be. */
    data class RolledBack(val why: String, val restored: Boolean) : ApplyResult
}

/** One look at the all-apps window after «Применить», for [app.mcleaner.core.launcher.ApplyCheck]. */
data class WindowLook(val pid: Int?, val files: Map<String, PaneItem>, val rows: Map<String, Place>, val crashes: List<Long> = emptyList())

/**
 * The order of icons in the car launcher's all-apps window (`ecarx.launcher3`, «4 квадратика»), through root: it
 * lives in the launcher's private folder. The window reads `cache/cacheUtils/cdu_pa_*` at every cold start; its base
 * `databases/launcher_app.db` only gets a copy of what it showed (seen on the car 2026-12-24, by changing two files
 * while the window's process was stopped). MCleaner never touches the launcher otherwise: «Применить» stops only the
 * window's process (`kill`, never force-stop of the package), and only after a copy of everything it changes.
 */
class LauncherLayout(private val privileged: Privileged, private val paths: LauncherPaths = LauncherPaths()) {

    suspend fun read(): LauncherRead {
        if (!privileged.isAvailable) return LauncherRead.NoRoot
        val r = privileged.exec(readCommand(paths))
        return LauncherOutput.read(r.out).also {
            if (it is LauncherRead.Failed) L.w("Launcher", "read: exit ${r.code}: ${r.out.take(300)}")
        }
    }

    /** When each copy was taken, epoch seconds; absent when there is none. */
    suspend fun copies(): Map<LayoutCopy, Long> {
        if (!privileged.isAvailable) return emptyMap()
        return parseCopies(privileged.exec(copiesCommand(paths)).out)
    }

    suspend fun save(copy: LayoutCopy): CopyResult {
        if (!privileged.isAvailable) return CopyResult(false, why = "noroot")
        val r = privileged.exec(saveCommand(paths, copy))
        return parseCopy(r.out, "save").also { L.i("Launcher", "save ${copy.dir}: $it" + if (!it.ok) " exit ${r.code}: ${r.out.take(300)}" else "") }
    }

    /** Puts the copy back, unless an icon in it is outside its page ([CopyResult.why] `bounds`): the window crashes on that at every start. */
    suspend fun restore(copy: LayoutCopy): CopyResult {
        if (!privileged.isAvailable) return CopyResult(false, why = "noroot")
        val outside = outside(copy)
        if (outside.isNotEmpty()) {
            L.w("Launcher", "restore ${copy.dir}: not put back, outside the page: $outside")
            return CopyResult(false, why = "bounds")
        }
        val r = privileged.exec(restoreCommand(paths, copy))
        return parseCopy(r.out, "restore").also { L.i("Launcher", "restore ${copy.dir}: $it" + if (!it.ok) " exit ${r.code}: ${r.out.take(300)}" else "") }
    }

    /** Icons of the copy on a cell their page does not have; files the launcher does not show do not count. */
    private suspend fun outside(copy: LayoutCopy): List<String> {
        val items = LauncherOutput.files(privileged.exec(copyFilesCommand(paths, copy)).out).first.values.map { Cdu.decode(it)!! }
        val bad = items.filter { !PaneGrid.fits(it) }.map { it.title }
        if (bad.isEmpty()) return bad
        val base = (read() as? LauncherRead.Ok)?.files?.titles.orEmpty().map { it.title }.toSet()
        return if (base.isEmpty()) bad else bad.filter { it in base }
    }

    /**
     * «Применить»: a copy of the layout, then the window's process stopped, the new places written into the files
     * that are there (title, spans and file name stay; [remove] are files of apps that are gone, [aside] places for
     * files the launcher does not show, which are not checked later), the old copies of
     * the layout taken out of the base, and a check that the files say what was written. The window reads them at
     * its next start. Any failure after the stop puts the copy back.
     */
    suspend fun apply(
        places: Map<String, Place>,
        remove: Set<String>,
        aside: Map<String, Place> = emptyMap(),
        now: Long = System.currentTimeMillis(),
    ): ApplyResult {
        val fresh = (read() as? LauncherRead.Ok)?.files ?: return ApplyResult.NotStarted("read")
        val writes = (aside.filterKeys { it in fresh.files } + places).mapNotNull { (name, p) ->
            val bytes = fresh.files[name] ?: return ApplyResult.NotStarted("changed")
            if (!LauncherOutput.isFileName(name)) return ApplyResult.NotStarted("name")
            val was = Cdu.decode(bytes)!!
            if (Place(was.screenId, was.cellX, was.cellY) == p) null else name to Cdu.withPlace(bytes, p.screenId, p.cellX, p.cellY)!!
        }.toMap()
        val gone = remove.filter { it in fresh.files || it in fresh.broken }.filter { LauncherOutput.isFileName(it) }.toSet()
        if (!save(LayoutCopy.BEFORE_APPLY).ok) return ApplyResult.NotStarted("save")
        if (!stop()) return ApplyResult.NotStarted("stop")

        var base: Pair<BaseCleanup, Int> = BaseCleanup.NO_BASE to 0
        var written: LauncherFiles? = null
        for (attempt in 1..2) {
            val w = privileged.exec(writeCommand(paths, writes, gone))
            val lines = w.out.lines().map { it.trim() }
            if (!w.ok || "write done" !in lines || lines.any { it.startsWith("write failed") || it.startsWith("write missing") }) {
                L.w("Launcher", "apply: write failed, exit ${w.code}: ${w.out.take(300)}")
                break
            }
            // The window may have come back meanwhile and put its old order back: stopped again, then checked.
            stop()
            if (attempt == 1) base = cleanBase(fresh.files.size - gone.size)
            stop()
            val back = (read() as? LauncherRead.Ok)?.files
            if (back != null && writes.all { (n, b) -> back.files[n].contentEquals(b) } && gone.none { it in back.files || it in back.broken }) {
                written = back
                break
            }
            L.w("Launcher", "apply: the files do not say what was written (attempt $attempt)")
        }
        val done = written ?: run {
            val back = restore(LayoutCopy.BEFORE_APPLY)
            return ApplyResult.RolledBack("write", back.ok)
        }
        val (cleanup, removed) = base
        val kept = places.filterKeys { it in done.items }
        val result = AppliedLayout(
            files = kept,
            titles = kept.keys.associateWith { done.items.getValue(it).title },
            baseMaxId = done.baseMaxId,
            at = now,
            shared = fresh.sharedTitles,
        )
        L.i("Launcher", "apply: ${writes.size} files moved, ${gone.size} removed, base $cleanup ($removed rows), max id ${done.baseMaxId}")
        return ApplyResult.Applied(result, cleanup, removed)
    }

    /** Old copies of the layout out of the base; the newest copy stays. */
    private suspend fun cleanBase(icons: Int): Pair<BaseCleanup, Int> {
        val r = privileged.exec(cleanBaseCommand(paths, minKeep = (icons + 1) / 2))
        val line = r.out.lines().map { it.trim() }.firstOrNull { it.startsWith("db ") } ?: return BaseCleanup.FAILED to 0
        val p = line.split(' ')
        return when (p.getOrNull(1)) {
            "removed" -> BaseCleanup.REMOVED to (p.getOrNull(2)?.toIntOrNull() ?: 0)
            "skipped" -> BaseCleanup.SKIPPED to 0
            "none" -> BaseCleanup.NO_BASE to 0
            else -> BaseCleanup.FAILED to 0
        }.also { L.i("Launcher", "base cleanup: $line") }
    }

    private suspend fun stop(): Boolean {
        val r = privileged.exec(stopCommand(paths))
        return ("stop ok" in r.out.lines().map { it.trim() }).also { if (!it) L.w("Launcher", "stop ${paths.process}: ${r.out.take(200)}") }
    }

    suspend fun look(afterId: Long?): WindowLook? {
        if (!privileged.isAvailable) return null
        val r = privileged.exec(lookCommand(paths, afterId ?: 0))
        val lines = r.out.lines().map { it.trim() }
        if ("end" !in lines) return null
        val files = LauncherOutput.files(r.out).first
        return WindowLook(LauncherOutput.pid(lines), files.mapValues { Cdu.decode(it.value)!! }, LauncherOutput.rows(r.out), LauncherOutput.crashes(r.out))
    }

    companion object {
        /**
         * The largest row id of the all-apps window that has a newer row with the same title and intent: every row
         * up to it belongs to an older copy of the layout. Rows of the newest copy, and of apps added since, are after it.
         */
        const val OLD_MAX = "select coalesce(max(f._id), 0) from favorites f join " +
            "(select title t, intent i, max(_id) m from favorites where container=-102 group by title, intent) g " +
            "on f.title is g.t and f.intent is g.i where f.container=-102 and f._id < g.m"

        /**
         * Shared by every script: [pids] of the window's process, [stop] it (`kill`, up to 5 s for it to go), and
         * [q] a query on the base, after which files SQLite made beside it (as root) go back to the base's owner.
         */
        private fun prelude(p: LauncherPaths) = listOf(
            // The copies hold the launcher's private files: for root alone (a root shell may start with umask 0).
            "umask 077",
            "c=${shellQuote(p.cacheUtils)}; db=${shellQuote(p.db)}; k=${shellQuote(p.keep)}",
            "pids() { ps -A -o PID=,NAME= 2>/dev/null | while read -r a n; do if [ \"\$n\" = ${shellQuote(p.process)} ]; then echo \"\$a\"; fi; done; }",
            "stop() { for a in \$(pids); do kill \"\$a\"; done; i=0; while [ -n \"\$(pids)\" ]; do if [ \$i -ge 50 ]; then return 1; fi; sleep 0.1; i=\$((i + 1)); done; return 0; }",
            "q() { sqlite3 -batch \"\$db\" \"\$1\"; r=\$?; o=\$(stat -c %u:%g \"\$db\"); for x in \"\$db-wal\" \"\$db-shm\" \"\$db-journal\"; do if [ -e \"\$x\" ]; then chown \"\$o\" \"\$x\"; fi; done; return \$r; }",
            "hasdb() { command -v sqlite3 >/dev/null 2>&1 && [ -f \"\$db\" ]; }",
            // The SELinux label of a file, or of its folder when it is not there: put back on a file made anew.
            "ctx() { if [ -e \"\$1\" ]; then set -- \$(ls -dZ \"\$1\" 2>/dev/null); else set -- \$(ls -dZ \"\${1%/*}\" 2>/dev/null); fi; echo \"\$1\"; }",
        ).joinToString("\n")

        private const val ROOT_ONLY = "if [ \"\$(id -u)\" != 0 ]; then echo noroot; exit 0; fi"

        private fun files(prefix: String = "F") =
            "for f in \"\$c\"/cdu_*; do [ -f \"\$f\" ] || continue; echo \"$prefix \${f##*/} \$(od -An -v -tx1 \"\$f\" | tr -d ' \\n')\"; done"

        /** The files (`F <name> <hex>`), the window's process (`P <pid>`), and from the base the pages, apps and copies. */
        fun readCommand(p: LauncherPaths): String = listOf(
            prelude(p),
            ROOT_ONLY,
            "if [ ! -d \"\$c\" ]; then echo nolauncher; exit 0; fi",
            files(),
            "echo \"P \$(pids | head -n 1)\"",
            "if hasdb; then",
            "q \"select 'S', _id, screenRank from workspaceScreens order by screenRank\"",
            "q \"select 'M', hex(title), hex(intent) from favorites where _id in (select max(_id) from favorites where container=-102 group by title)\"",
            "q \"select 'K', hex(title), max(_id), sum(_id > ($OLD_MAX)), count(distinct case when _id > ($OLD_MAX) then intent end) from favorites where container=-102 group by title\"",
            "q \"select 'N', count(*), coalesce(max(_id), 0), (select count(*) from favorites where container=-102 and _id > ($OLD_MAX)) from favorites where container=-102\"",
            "else echo nodb; fi",
            "echo end",
        ).joinToString("\n")

        /** The cdu files of a copy, as [readCommand] prints the launcher's. */
        fun copyFilesCommand(p: LauncherPaths, copy: LayoutCopy): String = listOf(
            "c=${shellQuote("${p.keep}/${copy.dir}/cacheUtils")}",
            files(),
            "echo end",
        ).joinToString("\n")

        fun copiesCommand(p: LauncherPaths): String = listOf(
            "k=${shellQuote(p.keep)}",
            LayoutCopy.entries.joinToString("\n") { "if [ -f \"\$k/${it.dir}/time\" ]; then echo \"T ${it.dir} \$(cat \"\$k/${it.dir}/time\")\"; fi" },
            "echo end",
        ).joinToString("\n")

        fun parseCopies(out: String): Map<LayoutCopy, Long> = out.lines().map { it.trim().split(' ') }
            .filter { it.size == 3 && it[0] == "T" }
            .mapNotNull { (_, dir, t) -> LayoutCopy.entries.firstOrNull { it.dir == dir }?.let { c -> t.toLongOrNull()?.let { c to it } } }
            .toMap()

        /**
         * A copy of every cdu file (owner and mode kept, `cp -p`, compared byte for byte) and of the base into
         * `<keep>/<copy>`: SQLite's own `.backup`, consistent while the window runs; without sqlite3 the base and its
         * -wal and -shm as they are. Made beside and renamed over the old copy only when whole. Prints `save ok N` or
         * `save failed <why>`.
         */
        fun saveCommand(p: LauncherPaths, copy: LayoutCopy): String = listOf(
            prelude(p),
            "if [ \"\$(id -u)\" != 0 ]; then echo 'save failed noroot'; exit 0; fi",
            "s=\"\$k/${copy.dir}\"; t=\"\$s.new\"",
            "fail() { echo \"save failed \$1\"; rm -rf \"\$t\"; exit 0; }",
            "rm -rf \"\$t\"; mkdir -p \"\$t/cacheUtils\" \"\$t/databases\" || fail mkdir",
            "n=0; for f in \"\$c\"/cdu_*; do [ -f \"\$f\" ] || continue; { cp -p \"\$f\" \"\$t/cacheUtils/\" && cmp -s \"\$f\" \"\$t/cacheUtils/\${f##*/}\"; } || fail copy; n=\$((n + 1)); done",
            "if [ \$n = 0 ]; then fail nofiles; fi",
            "if hasdb; then q \".backup '\$t/databases/launcher_app.db'\" >/dev/null || fail base",
            "elif [ -f \"\$db\" ]; then for x in \"\$db\" \"\$db-wal\" \"\$db-shm\"; do if [ -f \"\$x\" ]; then { cp -p \"\$x\" \"\$t/databases/\" && cmp -s \"\$x\" \"\$t/databases/\${x##*/}\"; } || fail base; fi; done; fi",
            "date +%s > \"\$t/time\" || fail time",
            "rm -rf \"\$s\"; mv \"\$t\" \"\$s\" || fail rename",
            "echo \"save ok \$n\"",
        ).joinToString("\n")

        /**
         * Puts `<keep>/<copy>` back with the window's process stopped: cdu files not in the copy go, the copy's come
         * back (beside, then renamed over, compared, with the SELinux label the file had, or its folder's); the base is
         * put in place with the owner of its folder, its mode and label, and the -wal and -shm beside it are replaced by the copy's (none after `.backup`), so SQLite never
         * mixes an old log into it. Stopped once more at the end, in case it came back. Prints `restore ok N` or
         * `restore failed <why>`; a failed return leaves the copy where it is.
         */
        fun restoreCommand(p: LauncherPaths, copy: LayoutCopy): String = listOf(
            prelude(p),
            "if [ \"\$(id -u)\" != 0 ]; then echo 'restore failed noroot'; exit 0; fi",
            "s=\"\$k/${copy.dir}\"",
            "if [ -z \"\$(ls \"\$s/cacheUtils\" 2>/dev/null)\" ]; then echo 'restore failed nocopy'; exit 0; fi",
            "stop || { echo 'restore failed stop'; exit 0; }",
            "x=ok; n=0",
            "for f in \"\$c\"/cdu_*; do [ -f \"\$f\" ] || continue; [ -f \"\$s/cacheUtils/\${f##*/}\" ] || rm -f \"\$f\" || x=files; done",
            "for f in \"\$s\"/cacheUtils/*; do m=\${f##*/}; l=\$(ctx \"\$c/\$m\"); { cp -p \"\$f\" \"\$c/.\$m.mcleaner\" && mv -f \"\$c/.\$m.mcleaner\" \"\$c/\$m\" && cmp -s \"\$f\" \"\$c/\$m\"; } || x=files; " +
                "if [ -n \"\$l\" ]; then chcon \"\$l\" \"\$c/\$m\" 2>/dev/null; fi; n=\$((n + 1)); done",
            "b=\"\$s/databases/launcher_app.db\"",
            "if [ \$x = ok ] && [ -f \"\$b\" ]; then",
            "o=\$(stat -c %u:%g \"\${db%/*}\"); m=660; if [ -f \"\$db\" ]; then m=\$(stat -c %a \"\$db\"); fi; l=\$(ctx \"\$db\"); d=\$(ctx \"\${db%/*}/.\")",
            "{ cp \"\$b\" \"\$db.mcleaner\" && chown \"\$o\" \"\$db.mcleaner\" && chmod \"\$m\" \"\$db.mcleaner\" && cmp -s \"\$b\" \"\$db.mcleaner\"; } || x=base",
            "if [ \$x = ok ]; then rm -f \"\$db-wal\" \"\$db-shm\" \"\$db-journal\"; " +
                "for e in wal shm; do if [ -f \"\$b-\$e\" ]; then cp -p \"\$b-\$e\" \"\$db-\$e\" || x=base; fi; done; " +
                "mv -f \"\$db.mcleaner\" \"\$db\" && cmp -s \"\$b\" \"\$db\" || x=base; " +
                "if [ -n \"\$l\" ]; then chcon \"\$l\" \"\$db\" 2>/dev/null; fi; " +
                "for e in wal shm; do if [ -f \"\$db-\$e\" ] && [ -n \"\$d\" ]; then chcon \"\$d\" \"\$db-\$e\" 2>/dev/null; fi; done; fi",
            "rm -f \"\$db.mcleaner\"",
            "fi",
            "stop",
            "if [ \$x = ok ]; then echo \"restore ok \$n\"; else echo \"restore failed \$x\"; fi",
        ).joinToString("\n")

        /** Stops the window's process alone: `stop ok` (also when it was not running) or `stop failed`. */
        fun stopCommand(p: LauncherPaths): String = listOf(
            prelude(p),
            ROOT_ONLY,
            "if stop; then echo 'stop ok'; else echo 'stop failed'; fi",
        ).joinToString("\n")

        /**
         * Writes [writes] into the files that are there, in place (`printf > file` keeps the owner, mode and SELinux
         * label), and removes [remove]. Never makes a file the launcher did not have. Prints `write failed|missing
         * <name>` per problem and `write done` at the end.
         */
        fun writeCommand(p: LauncherPaths, writes: Map<String, ByteArray>, remove: Set<String>): String = listOf(
            prelude(p),
            ROOT_ONLY,
            writes.entries.sortedBy { it.key }.joinToString("\n") { (name, bytes) ->
                val f = "\"\$c\"/${shellQuote(name)}"
                "if [ -f $f ]; then printf ${shellQuote(Cdu.printfOctal(bytes))} > $f || echo ${shellQuote("write failed $name")}; " +
                    "else echo ${shellQuote("write missing $name")}; fi"
            },
            remove.sorted().joinToString("\n") { name -> "rm -f \"\$c\"/${shellQuote(name)} || echo ${shellQuote("write failed $name")}" },
            "echo 'write done'",
        ).filter { it.isNotEmpty() }.joinToString("\n")

        /**
         * Takes the old copies of the layout out of the base (see [OLD_MAX]), with the window's process stopped, and
         * compacts it. Only when at least [minKeep] rows of the newest copy stay. Prints `db removed N kept M`,
         * `db skipped M`, `db none` (no base or no sqlite3) or `db failed`.
         */
        fun cleanBaseCommand(p: LauncherPaths, minKeep: Int): String = listOf(
            prelude(p),
            ROOT_ONLY,
            "if ! hasdb; then echo 'db none'; exit 0; fi",
            "if [ -n \"\$(pids)\" ]; then echo 'db failed running'; exit 0; fi",
            "kept=\$(q \"select count(*) from favorites where container=-102 and _id > ($OLD_MAX)\") || { echo 'db failed'; exit 0; }",
            "if [ \"\${kept:-0}\" -lt $minKeep ]; then echo \"db skipped \$kept\"; exit 0; fi",
            "gone=\$(q \"delete from favorites where container=-102 and _id <= ($OLD_MAX); select changes()\") || { echo 'db failed'; exit 0; }",
            "q 'vacuum' >/dev/null 2>&1",
            "echo \"db removed \$gone kept \$kept\"",
        ).joinToString("\n")

        /** The window's process, its files, the rows it added to the base after [afterId] and its crashes from the crash log. */
        fun lookCommand(p: LauncherPaths, afterId: Long): String = listOf(
            prelude(p),
            ROOT_ONLY,
            "echo \"P \$(pids | head -n 1)\"",
            files(),
            "if hasdb; then q \"select 'R', hex(title), screen, cellX, cellY from favorites where container=-102 and _id > $afterId\"; fi",
            "logcat -b crash -d -v epoch 2>/dev/null | grep -F -e 'Process: ${p.process},' -e '>>> ${p.process} <<<' | while read -r t r; do echo \"C \$t\"; done",
            "echo end",
        ).joinToString("\n")

        fun parseCopy(out: String, verb: String): CopyResult {
            val line = out.lines().map { it.trim() }.firstOrNull { it.startsWith("$verb ") } ?: return CopyResult(false, why = "output")
            val p = line.split(' ')
            return if (p.getOrNull(1) == "ok") CopyResult(true, files = p.getOrNull(2)?.toIntOrNull() ?: 0)
            else CopyResult(false, why = p.getOrNull(2) ?: "failed")
        }
    }
}
