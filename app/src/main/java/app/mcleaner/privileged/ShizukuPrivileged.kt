package app.mcleaner.privileged

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

/**
 * Not used in this fork: the full mode goes through ADB ([AdbPrivileged]). The Shizuku library and app are not in the
 * APK any more; this stand-in («not installed») only lets upstream's unused code around it compile and merge.
 */
class ShizukuPrivileged : Privileged by NoPrivileged {
    private val _state = MutableStateFlow(ShizukuState.NOT_INSTALLED)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    fun refresh() {}
    fun requestPermission() {}
}
