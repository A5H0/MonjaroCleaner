package app.mcleaner.domain

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import app.mcleaner.core.access.ShizukuApps
import app.mcleaner.core.access.ShizukuRemoval
import app.mcleaner.core.log.L
import app.mcleaner.core.policy.BoostPolicy.SHIZUKU_PACKAGE
import app.mcleaner.privileged.Privileged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** «Удалить Shizuku» once MCleaner has its own root. MCleaner can install it again (it is bundled). */
class ShizukuRemover(
    private val root: Privileged,
    private val rootBoots: () -> Int,
    private val installed: () -> Boolean,
    /** Null when they could not be listed. */
    private val otherApps: suspend () -> ShizukuApps?,
) {
    @Volatile private var logged: ShizukuRemoval.Verdict? = null

    suspend fun isInstalled(): Boolean = withContext(Dispatchers.IO) { installed() }

    suspend fun verdict(): ShizukuRemoval.Verdict = withContext(Dispatchers.IO) {
        val there = installed()
        val ready = root.isAvailable
        ShizukuRemoval.verdict(there, ready, rootBoots(), if (there && ready) otherApps() else null).also {
            if (it != logged) L.i("Root", "may Shizuku go: $it")
            logged = it
        }
    }

    suspend fun startStillNeeded(): Boolean = withContext(Dispatchers.IO) {
        val ready = root.isAvailable
        ShizukuRemoval.startStillNeeded(ready, if (ready) otherApps() else null)
    }

    /** True when it is gone. The verdict is taken again: an app may have been installed since. [despite]: see [ShizukuRemoval.mayRemove]. */
    suspend fun remove(despite: List<String> = emptyList()): Boolean {
        val v = verdict()
        if (!ShizukuRemoval.mayRemove(v, despite)) {
            L.w("Root", "Shizuku stays: $v")
            return false
        }
        val r = root.execLong("pm uninstall $SHIZUKU_PACKAGE", 60_000)
        L.i("Root", "remove Shizuku: ${r.out.trim()}")
        return r.ok && "Success" in r.out
    }

    companion object {
        fun of(context: Context, root: Privileged, rootBoots: () -> Int) = ShizukuRemover(
            root, rootBoots,
            installed = { runCatching { context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }.isSuccess },
            // The access given by other Android users cannot be seen, and Shizuku would go for them too.
            otherApps = { if (ShizukuRemoval.onlyUser(root.exec("pm list users").out)) otherApps(context) else null },
        )

        /** By the permission or the provider Shizuku's library adds. */
        @Suppress("DEPRECATION")
        private fun otherApps(context: Context): ShizukuApps? = runCatching {
            val pm = context.packageManager
            val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS or
                PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
            val byUse = pm.getInstalledPackages(flags)
                .filter { it.packageName != SHIZUKU_PACKAGE && it.packageName != context.packageName }
                .groupBy(::use) { p -> p.packageName to (p.applicationInfo?.loadLabel(pm)?.toString() ?: p.packageName) }
            fun names(use: ShizukuRemoval.Use) = ShizukuRemoval.names(byUse[use].orEmpty())
            ShizukuApps(names(ShizukuRemoval.Use.USES), names(ShizukuRemoval.Use.SUPPORTS))
        }.onFailure { L.w("Root", "apps using Shizuku unknown", it) }.getOrNull()

        private fun use(p: PackageInfo): ShizukuRemoval.Use {
            val granted = p.requestedPermissionsFlags
            return ShizukuRemoval.use(
                permissions = p.requestedPermissions.orEmpty().withIndex().associate { (i, name) ->
                    // No flags: not known, so taken for given.
                    name to (granted == null || (granted[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0)
                },
                providers = p.providers.orEmpty().map { it.name },
                here = ((p.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_INSTALLED) != 0,
            )
        }
    }
}

/** Removing Shizuku and what goes with it, by the button or by itself after the user agreed once. */
class ShizukuFarewell(
    private val remover: ShizukuRemover,
    private val agreed: suspend () -> Boolean?,
    private val onRemoved: suspend () -> Unit,
    /** Forgets the user's answer: installed again later, Shizuku is there for a reason. */
    private val forget: suspend () -> Unit,
    private val tell: () -> Unit,
) {
    private val lock = Mutex()

    suspend fun byHand(despite: List<String> = emptyList()): Boolean = lock.withLock { remove(despite) }

    /** True when it is gone now. */
    suspend fun ifAgreed(): Boolean {
        val gone = lock.withLock {
            if (agreed() != true) return false
            if (remover.isInstalled()) remove() else { forget(); false }
        }
        if (gone) tell()
        return gone
    }

    suspend fun forgetIfGone() = lock.withLock { if (agreed() != null && !remover.isInstalled()) forget() }

    private suspend fun remove(despite: List<String> = emptyList()): Boolean = remover.remove(despite).also {
        if (it) {
            onRemoved()
            forget()
        }
    }
}
