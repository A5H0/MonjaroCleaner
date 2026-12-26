package app.mcleaner.core.access

/** The full mode through the head unit's own network ADB (127.0.0.1), the only way this fork uses. */
enum class AdbState {
    CONNECTING,

    /** «Разрешить отладку?» was not confirmed on the screen (yet). */
    NOT_AUTHORIZED,

    /** adbd does not listen on the network port. */
    OFF,

    /** Connected, but the helper did not start or cannot do what MCleaner needs. */
    FAILED,

    /** Connected with ADB rights: this unit has no `su 0`. */
    SHELL,

    /** Connected, `su 0` works. */
    ROOT,
    ;

    val ready: Boolean get() = this == SHELL || this == ROOT
}

object AdbCheck {
    /** [RootCheck] without its demand to be root: ADB rights are enough. Empty when the connection will do. */
    fun problems(out: String): List<String> = RootCheck.problems(out).filterNot { it.startsWith("uid ") }
}

/** When to look for ADB again by itself: after a boot adbd, or the app that turns network ADB on, may come up late. */
object AdbRetry {
    private const val TRIES = 12

    /** How many tries in a row may go without an answer to our key before MCleaner stops asking in the background. */
    const val UNANSWERED = 3

    /** Pause before the next try after [failed] failed ones; null: until something asks again. */
    fun pauseMs(failed: Int): Long? = when {
        failed >= TRIES -> null
        failed == 1 -> 3_000L
        failed == 2 -> 10_000L
        failed == 3 -> 30_000L
        else -> 60_000L
    }
}
