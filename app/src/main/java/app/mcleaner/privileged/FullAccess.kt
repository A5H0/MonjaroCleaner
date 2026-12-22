package app.mcleaner.privileged

import app.mcleaner.core.access.AccessState
import app.mcleaner.core.model.ShellResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The first of them that is available now, chosen for each command. */
open class FirstAvailable(private val first: Privileged, private val second: Privileged) : Privileged {
    private val current: Privileged get() = if (first.isAvailable) first else second

    override val isAvailable: Boolean get() = first.isAvailable || second.isAvailable
    override suspend fun exec(command: String): ShellResult = current.exec(command)
    override suspend fun execLong(command: String, timeoutMs: Long): ShellResult = current.execLong(command, timeoutMs)
    override suspend fun deleteCache(packageName: String, userId: Int): Boolean = current.deleteCache(packageName, userId)
    override suspend fun removeTasks(packageNames: Collection<String>, userId: Int): Int = current.removeTasks(packageNames, userId)
}

/** The full mode as the rest of MCleaner sees it: own root, or else Shizuku. */
class FullAccess(val root: RootPrivileged, val shizuku: ShizukuPrivileged, scope: CoroutineScope) : FirstAvailable(root, shizuku) {
    val state: StateFlow<AccessState> = combine(root.state, shizuku.state, ::AccessState)
        .stateIn(scope, SharingStarted.Eagerly, AccessState(root.state.value, shizuku.state.value))

    fun refresh() {
        root.refresh()
        shizuku.refresh()
    }
}
