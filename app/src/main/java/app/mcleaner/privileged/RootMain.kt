package app.mcleaner.privileged

import kotlin.system.exitProcess

/** Entry point of the root helper (see [RootLink.startCommand]). */
object RootMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val answers = System.out
        // Whatever else prints in this process must not get between the answers.
        System.setOut(System.err)
        val shell = ShellUserService()
        RootHost.serve(
            System.`in`, answers, android.os.Process.myUid(),
            object : RootOps {
                override fun exec(command: String, timeoutMs: Long) = shell.execTimeout(command, timeoutMs)
                override fun deleteCache(packageName: String, userId: Int) = shell.deleteCache(packageName, userId)
                override fun removeTasks(packageNames: List<String>, userId: Int) = shell.removeTasks(packageNames.toTypedArray(), userId)
            },
        )
        exitProcess(0)
    }
}
