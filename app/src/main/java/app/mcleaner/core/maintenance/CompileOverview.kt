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
    /** The user picked them in [system], but Android refused; [refused] has only the others. */
    val refusedSystem: Set<String> = emptySet(),
    /** The apps of [plan], [ready] and [system] → what «Авто» gives them: the mode, or the state now when it is good enough. */
    val auto: Map<String, String> = emptyMap(),
    /** The same apps → the mode the user picked instead. */
    val chosen: Map<String, String> = emptyMap(),
) {
    companion object {
        /**
         * [systemApps]: those worth offering; [prebuilt]: compiled only by the firmware; [before]: the
         * modes that return the states before MCleaner compiled them.
         * [modes]: the user's choice of the mode, also for the weekly run.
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
            modes: Map<String, String> = emptyMap(),
        ): CompileOverview {
            val out = refused + rolledBack
            val system = systemApps - important - userApps - out
            val ready = Dexopt.ready(statuses, userApps - out + system, important - out, modes)
            val listed = (userApps + important - out + system).filter { it in statuses }
            return CompileOverview(
                plan = Dexopt.plan(statuses, userApps - out, important - out, modes),
                ready = ready,
                refused = refused - rolledBack - (systemApps - important - userApps),
                refusedSystem = (refused - rolledBack) intersect (systemApps - important - userApps),
                rolledBack = rolledBack,
                system = system.filter { it in statuses && it !in ready }.map { CompileStep(it, modes[it] ?: Dexopt.FULL) },
                rollBackTo = (ready - prebuilt).mapNotNull { p ->
                    // Not known for a system app: the light state may be worse than it was from the factory.
                    listOfNotNull(before[p], Dexopt.LIGHT.takeIf { p in userApps })
                        .firstOrNull { Dexopt.rank(it) < Dexopt.rank(statuses[p].orEmpty()) }?.let { p to it }
                }.toMap(),
                total = (userApps + important + systemApps).count { it in statuses },
                systemTotal = (systemApps - important - userApps).count { it in statuses },
                auto = listed.associateWith { p ->
                    val target = if (p in important) Dexopt.FULL else Dexopt.PROFILE
                    val now = statuses.getValue(p)
                    when {
                        Dexopt.rank(now) >= Dexopt.rank(target) -> now
                        p in system -> Dexopt.FULL
                        else -> target
                    }
                },
                chosen = modes.filterKeys { it in listed },
            )
        }
    }
}
