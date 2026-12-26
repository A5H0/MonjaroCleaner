package app.mcleaner.core.policy

/**
 * Apps whose code runs inside other apps. Force-stopping such an app makes Android kill every process that loaded it:
 * on the car (2026-12-26) stopping MicroG closed Google Maps, YouTube and YT Music, all of them whitelisted.
 */
object AppDependencies {
    const val COMMAND = "dumpsys activity processes | grep -E 'packageList=|packageDependencies='"

    /** Package → the running packages that need it, from the pairs of lines each process has in the dump. */
    fun parse(out: String): Map<String, Set<String>> {
        val result = LinkedHashMap<String, MutableSet<String>>()
        var users = emptyList<String>()
        for (line in out.lineSequence()) {
            names(line, "packageList=")?.let { users = it }
            names(line, "packageDependencies=")?.forEach { needed ->
                users.filter { it != needed }.forEach { result.getOrPut(needed) { linkedSetOf() } += it }
            }
        }
        return result
    }

    private fun names(line: String, key: String): List<String>? {
        if (key !in line) return null
        return line.substringAfter(key).trim().removeSurrounding("{", "}").split(',').map { it.trim() }.filter { PackageNames.isValid(it) }
    }
}
