package app.mcleaner.core.maintenance

/** The state an app had before MCleaner compiled it, as a compile mode, and its `lastUpdateTime` then. */
data class RollbackTarget(val mode: String, val updatedAt: Long)

object RollbackTargets {
    /** States `cmd package compile -m` can make again. */
    private val modes = setOf("extract", "verify", "quicken", "space-profile", "space", Dexopt.PROFILE)

    /** The mode that returns [status]; an app without any code of its own (run-from-apk) can only get the light one. */
    fun mode(status: String): String = if (status in modes) status else Dexopt.LIGHT

    fun encode(targets: Map<String, RollbackTarget>): Set<String> =
        targets.mapTo(HashSet()) { (pkg, t) -> "$pkg|${t.updatedAt}|${t.mode}" }

    fun decode(saved: Set<String>): Map<String, RollbackTarget> = saved.mapNotNull { s ->
        val parts = s.split('|')
        val time = parts.getOrNull(1)?.toLongOrNull()
        if (parts.size != 3 || time == null || parts[2] !in modes) null else parts[0] to RollbackTarget(parts[2], time)
    }.toMap()
}
