package app.mcleaner.core.maintenance

/** Where each app stands: worth compiling, prepared already, refused by Android, or rolled back by the user. */
data class CompileOverview(
    val plan: List<CompileStep>,
    val ready: Set<String>,
    val refused: Set<String>,
    val rolledBack: Set<String>,
    /** System apps the firmware did not compile well: only by hand, never weekly. */
    val system: List<CompileStep> = emptyList(),
    /** The [ready] apps with «Откатить» → the mode it returns. */
    val rollBackTo: Map<String, String> = emptyMap(),
    /** Every app with code that belongs to one of the lists; the firmware's services without an icon do not. */
    val total: Int = 0,
    val systemTotal: Int = 0,
) {
    companion object {
        /**
         * [systemApps]: those worth offering; [prebuilt]: compiled only by the firmware; [before]: the
         * modes that return the states before MCleaner compiled them.
         * [refused] and [rolledBack] apps are left out of the plan: the weekly run must not compile them again.
         */
        fun of(
            statuses: Map<String, String>,
            userApps: Set<String>,
            important: Set<String>,
            refused: Set<String>,
            rolledBack: Set<String>,
            systemApps: Set<String> = emptySet(),
            prebuilt: Set<String> = emptySet(),
            before: Map<String, String> = emptyMap(),
        ): CompileOverview {
            val out = refused + rolledBack
            val system = systemApps - important - userApps - out
            val ready = Dexopt.ready(statuses, userApps - out + system, important - out)
            return CompileOverview(
                plan = Dexopt.plan(statuses, userApps - out, important - out),
                ready = ready,
                refused = refused - rolledBack,
                rolledBack = rolledBack,
                system = system.filter { p -> statuses[p]?.let { !Dexopt.isOptimal(it) } == true }.map { CompileStep(it, Dexopt.FULL) },
                rollBackTo = (ready - prebuilt).mapNotNull { p ->
                    // Not known for a system app: the light state may be worse than it was from the factory.
                    listOfNotNull(before[p], Dexopt.LIGHT.takeIf { p in userApps })
                        .firstOrNull { Dexopt.rank(it) < Dexopt.rank(statuses[p].orEmpty()) }?.let { p to it }
                }.toMap(),
                total = (userApps + important + systemApps).count { it in statuses },
                systemTotal = (systemApps - important - userApps).count { it in statuses },
            )
        }
    }
}
