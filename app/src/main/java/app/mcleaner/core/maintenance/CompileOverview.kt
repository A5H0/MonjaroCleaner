package app.mcleaner.core.maintenance

/** Where each app stands: worth compiling, prepared already, refused by Android, or rolled back by the user. */
data class CompileOverview(
    val plan: List<CompileStep>,
    val ready: Set<String>,
    val refused: Set<String>,
    val rolledBack: Set<String>,
    /** System apps the firmware did not compile well: only by hand, never weekly. */
    val system: List<CompileStep> = emptyList(),
    /** The [ready] apps the light state is a way back for; not system apps that came better than that. */
    val canRollBack: Set<String> = emptySet(),
    /** Every app with code that belongs to one of the lists; the firmware's services without an icon do not. */
    val total: Int = 0,
    val systemTotal: Int = 0,
) {
    companion object {
        /**
         * [systemApps]: those worth offering; [prebuilt]: compiled only by the firmware; [wasLight]: MCleaner
         * compiled them from the light state.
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
            wasLight: Set<String> = emptySet(),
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
                canRollBack = (ready - prebuilt).filterTo(LinkedHashSet()) { it in userApps || it in wasLight },
                total = (userApps + important + systemApps).count { it in statuses },
                systemTotal = (systemApps - important - userApps).count { it in statuses },
            )
        }
    }
}
