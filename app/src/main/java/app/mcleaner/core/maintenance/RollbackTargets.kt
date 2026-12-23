package app.mcleaner.core.maintenance

/** The state an app had before MCleaner compiled it, as a compile mode; [install]: which install of it that was. */
data class RollbackTarget(val mode: String, val install: String)

object RollbackTargets {
    /** States `cmd package compile -m` can make again. */
    private val modes = setOf("extract", "verify", "quicken", "space-profile", "space", Dexopt.PROFILE)

    /** The mode that returns [status]; an app that was not compiled at all (run-from-apk) gets the light one. */
    fun mode(status: String): String = if (status in modes) status else Dexopt.LIGHT

    fun encode(targets: Map<String, RollbackTarget>): Set<String> =
        targets.mapTo(HashSet()) { (pkg, t) -> "$pkg|${t.install}|${t.mode}" }

    fun decode(saved: Set<String>): Map<String, RollbackTarget> = saved.mapNotNull { s ->
        val parts = s.split('|')
        if (parts.size != 3 || parts[2] !in modes) null else parts[0] to RollbackTarget(parts[2], parts[1])
    }.toMap()
}
