package app.mcleaner.domain

import android.content.Context
import android.content.pm.PackageManager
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
    /** Names of other apps made to work with Shizuku; null when they could not be listed. */
    private val otherApps: () -> List<String>?,
) {
    suspend fun isInstalled(): Boolean = withContext(Dispatchers.IO) { installed() }

    suspend fun verdict(): ShizukuRemoval.Verdict = withContext(Dispatchers.IO) {
        val there = installed()
        val ready = root.isAvailable
        ShizukuRemoval.verdict(there, ready, rootBoots(), if (there && ready) otherApps() else null)
    }

    suspend fun startStillNeeded(): Boolean = withContext(Dispatchers.IO) {
        val ready = root.isAvailable
        ShizukuRemoval.startStillNeeded(ready, if (ready) otherApps() else null)
    }

    /** True when it is gone. The verdict is taken again: an app may have been installed since. */
    suspend fun remove(): Boolean {
        val v = verdict()
        if (v != ShizukuRemoval.Verdict.Allowed) {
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
            otherApps = { otherApps(context) },
        )

        /** By the permission or the provider Shizuku's library adds. Apps of other users of the unit count too. */
        @Suppress("DEPRECATION")
        private fun otherApps(context: Context): List<String>? = runCatching {
            val pm = context.packageManager
            val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS or
                PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
            pm.getInstalledPackages(flags)
                .filter { it.packageName != SHIZUKU_PACKAGE && it.packageName != context.packageName }
                .filter { p -> ShizukuRemoval.uses(p.requestedPermissions.orEmpty().toList(), p.providers.orEmpty().map { it.name }) }
                .map { p -> p.applicationInfo?.loadLabel(pm)?.toString() ?: p.packageName }
                .sorted()
        }.onFailure { L.w("Root", "apps using Shizuku unknown", it) }.getOrNull()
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

    suspend fun byHand(): Boolean = lock.withLock { remove() }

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

    private suspend fun remove(): Boolean = remover.remove().also {
        if (it) {
            onRemoved()
            forget()
        }
    }
}
