package app.mcleaner.core.maintenance

import app.mcleaner.core.policy.BoostPolicy

/**
 * The screen the launcher opens: [component] as `pkg/cls`; [processes]: every process the app's parts are declared
 * to run in, the screen's own included.
 */
data class LaunchScreen(val component: String, val processes: Set<String>)

/** Why the start-up of an app is not measured. */
enum class LaunchSkip { SELF, ACCESS, CAR, IN_USE, NO_SCREEN, SHARED_PROCESS }

/** «Замерить запуск» opens and closes an app several times: which apps that must not be done to, or makes no sense for. */
object LaunchGuard {
    /** [protected]: launchers, the keyboard and the services the car needs. Null: may be measured. */
    fun check(pkg: String, self: String, protected: Set<String>, screen: LaunchScreen?): LaunchSkip? = when {
        pkg == self -> LaunchSkip.SELF
        BoostPolicy.isAccessApp(pkg) -> LaunchSkip.ACCESS
        BoostPolicy.isCarApp(pkg) -> LaunchSkip.CAR
        pkg in protected -> LaunchSkip.IN_USE
        screen == null -> LaunchSkip.NO_SCREEN
        screen.processes.any { it != pkg && !it.startsWith("$pkg:") } -> LaunchSkip.SHARED_PROCESS
        else -> null
    }
}
