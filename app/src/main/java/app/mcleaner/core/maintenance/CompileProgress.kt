package app.mcleaner.core.maintenance

enum class CompileStage { WAITING, RUNNING, DONE, FAILED }

/**
 * A compile run as it goes. [results]: finished apps → compiled or not. [current]: the app being compiled, since
 * [currentSinceMs] (time since boot); null while the run prepares and while it checks the result.
 */
data class CompileProgress(
    val steps: List<CompileStep>,
    val results: Map<String, Boolean> = emptyMap(),
    val current: String? = null,
    val currentSinceMs: Long = 0,
) {
    val total: Int get() = steps.size
    val done: Int get() = results.size

    /** Every app is finished; the new states are being read. */
    val checking: Boolean get() = current == null && total > 0 && done >= total

    fun stage(pkg: String): CompileStage = when {
        pkg == current -> CompileStage.RUNNING
        results[pkg] == true -> CompileStage.DONE
        results[pkg] == false -> CompileStage.FAILED
        else -> CompileStage.WAITING
    }
}
