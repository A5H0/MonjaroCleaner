package app.mcleaner.core.maintenance

/** Where each app stands: worth compiling, prepared already, refused by Android, or rolled back by the user. */
data class CompileOverview(
    val plan: List<CompileStep>,
    val ready: Set<String>,
    val refused: Set<String>,
    val rolledBack: Set<String>,
) {
    companion object {
        /** [refused] and [rolledBack] apps are left out of the plan: the weekly run must not compile them again. */
        fun of(
            statuses: Map<String, String>,
            userApps: Set<String>,
            important: Set<String>,
            refused: Set<String>,
            rolledBack: Set<String>,
        ): CompileOverview {
            val out = refused + rolledBack
            return CompileOverview(
                plan = Dexopt.plan(statuses, userApps - out, important - out),
                ready = Dexopt.ready(statuses, userApps - out, important - out),
                refused = refused - rolledBack,
                rolledBack = rolledBack,
            )
        }
    }
}
