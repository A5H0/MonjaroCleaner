package app.mcleaner.core.launcher

/**
 * «Частые первыми»: how often each icon's app was opened, from the system's usage events (UsageStatsManager, which
 * MCleaner may read: the grant comes with root). An opening is a foreground event of another app than the one in
 * front before; within one app a new launchable activity counts for that activity only (the firmware's «Система»
 * and «Автомобиль» are one package).
 */
object UsageScore {
    /** A foreground event: package and activity class. */
    data class Front(val pkg: String, val cls: String?)

    /** Openings by `pkg/cls` and by `pkg`. */
    data class Launches(val byComponent: Map<String, Int>, val byPackage: Map<String, Int>)

    fun launches(events: Sequence<Front>): Launches {
        val comp = HashMap<String, Int>()
        val pkg = HashMap<String, Int>()
        var lastPkg: String? = null
        var lastComp: String? = null
        for (e in events) {
            val c = e.cls?.let { "${e.pkg}/$it" }
            if (e.pkg != lastPkg) {
                pkg.merge(e.pkg, 1, Int::plus)
                if (c != null) comp.merge(c, 1, Int::plus)
            } else if (c != null && c != lastComp) {
                comp.merge(c, 1, Int::plus)
            }
            lastPkg = e.pkg
            lastComp = c
        }
        return Launches(comp, pkg)
    }

    /**
     * A score per icon ([components]: icon key → `pkg/cls` or null). Openings of the icon's own activity; if none were
     * seen (a launcher alias reports the real activity), the package's openings shared among its icons. Time in front
     * ([foregroundMs] by package) only breaks ties: it adds less than one.
     */
    fun scores(components: Map<String, String?>, launches: Launches, foregroundMs: Map<String, Long>): Map<String, Double> {
        val pkgOf = components.mapValues { it.value?.substringBefore('/') }
        val iconsPerPkg = pkgOf.values.filterNotNull().groupingBy { it }.eachCount()
        val maxMs = (foregroundMs.values.maxOrNull() ?: 0L).coerceAtLeast(1L)
        return components.mapValues { (key, component) ->
            val pkg = pkgOf[key] ?: return@mapValues 0.0
            val own = component?.let { launches.byComponent[it] } ?: 0
            val opened = if (own > 0) own.toDouble() else (launches.byPackage[pkg] ?: 0).toDouble() / (iconsPerPkg[pkg] ?: 1)
            opened + (foregroundMs[pkg] ?: 0L).toDouble() / (maxMs + 1)
        }
    }
}
