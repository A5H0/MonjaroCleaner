package app.mcleaner.data

import android.app.AppOpsManager
import android.app.WallpaperManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.Settings
import app.mcleaner.core.model.AppInfo
import app.mcleaner.core.log.L
import app.mcleaner.core.parse.DumpsysMeminfoParser
import app.mcleaner.core.parse.CpuInfoParser
import app.mcleaner.core.parse.DumpsysStateParsers
import app.mcleaner.core.parse.ExternalCacheParser
import app.mcleaner.core.parse.RunningParser
import kotlinx.coroutines.sync.withLock
import app.mcleaner.core.policy.InstalledApp
import app.mcleaner.core.policy.ProtectedPackages
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CpuPicture(val top: List<app.mcleaner.core.parse.ProcessCpu>, val total: app.mcleaner.core.parse.CpuTotal?)

class AppsRepository(private val context: Context, private val privileged: Privileged) {

    private val pm: PackageManager = context.packageManager

    /** Lightweight list (labels only, no memory/cache stats) for pickers. */
    suspend fun installedApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        @Suppress("DEPRECATION")
        pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS).map { ai ->
            InstalledApp(
                packageName = ai.packageName,
                label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName),
                isSystem = ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
            )
        }
    }

    /** Names only (no labels: loading a label opens each app's resources). For the CPU list. */
    suspend fun installedPackageNames(): Set<String> = withContext(Dispatchers.IO) {
        @Suppress("DEPRECATION")
        pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS).mapTo(HashSet()) { it.packageName }
    }

    /**
     * Every package Android knows for this user, fresh on each call: installed (frozen ones too) and removed with
     * their data kept, told apart, so neither is taken for a plain leftover. For the leftovers search.
     */
    suspend fun knownPackages(): app.mcleaner.core.junk.KnownPackages = withContext(Dispatchers.IO) {
        @Suppress("DEPRECATION")
        val all = pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        // FLAG_INSTALLED is cleared for a package removed from this user with its data kept.
        val (installed, kept) = all.partition { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
        app.mcleaner.core.junk.KnownPackages(installed.mapTo(HashSet()) { it.packageName }, kept.mapTo(HashSet()) { it.packageName })
    }

    /** Last `dumpsys meminfo` result: it takes 4–11 s on the head unit, so it is reused for [PSS_TTL_MS]. Only whole dumps are kept. */
    private var pssCache: Pair<Long, Map<String, Long>>? = null
    private val pssLock = kotlinx.coroutines.sync.Mutex()

    /** After Boost or Close the memory picture changed: the next load measures again. */
    fun invalidateMemory() {
        pssCache = null
    }

    /** Cores present in the unit, including those the kernel has switched off for now. */
    private val cores: Int by lazy {
        CpuInfoParser.coreCount(runCatching { java.io.File("/sys/devices/system/cpu/present").readText() }.getOrNull(), Runtime.getRuntime().availableProcessors())
    }

    private suspend fun pssByPackage(packages: Set<String>): Map<String, Long>? = pssLock.withLock {
        val now = android.os.SystemClock.elapsedRealtime()
        pssCache?.let { (at, map) -> if (now - at < PSS_TTL_MS) return@withLock map }
        val r = privileged.exec(DumpsysMeminfoParser.COMMAND)
        if (!r.ok || !DumpsysMeminfoParser.complete(r.out)) {
            L.w("Apps", "dumpsys meminfo gave no usable data (${r.out.length} chars): memory figures left blank")
            return@withLock null
        }
        DumpsysMeminfoParser.parse(r.out, packages).associate { it.packageName to it.pssKb }.also { pssCache = now to it }
    }

    /** Who loads the processor now (all processes, not only apps) and the system total; null without Shizuku. */
    suspend fun cpuPicture(limit: Int): CpuPicture? = withContext(Dispatchers.IO) {
        if (!privileged.isAvailable) return@withContext null
        val r = privileged.exec("dumpsys cpuinfo")
        if (!r.ok) return@withContext null
        @Suppress("DEPRECATION")
        val installed = pm.getInstalledApplications(0).map { it.packageName }.toSet() + "android"
        CpuPicture(CpuInfoParser.topProcesses(r.out, installed, cores, limit, pidNames(r.out)), CpuInfoParser.total(r.out))
    }

    /** pid → process name for pids cpuinfo lists as zygote; misses are cached too (the real zygote daemon). */
    private val pidNameCache = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val pidMisses = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /**
     * An app that never renamed its process shows up as «zygote64»; the activity manager knows whose pid it is.
     * Asked only for pids not seen before — the CPU list polls every few seconds and that dump takes the AMS lock.
     * A pid reused by another app between the two dumps would be misattributed; rare and short-lived.
     */
    private suspend fun pidNames(cpuinfo: String): Map<Int, String> {
        val pids = CpuInfoParser.unnamedPids(cpuinfo)
        pidNameCache.keys.retainAll(pids)
        pidMisses.retainAll(pids)
        if (pids.any { !pidNameCache.containsKey(it) && it !in pidMisses }) {
            val r = privileged.exec(CpuInfoParser.PIDS_COMMAND)
            val map = if (r.ok) CpuInfoParser.pidMappings(r.out) else emptyMap()
            for (pid in pids) map[pid]?.let { pidNameCache[pid] = it } ?: pidMisses.add(pid)
        }
        return pidNameCache.toMap()
    }

    /** Packages with a process right now, from `ps` (fast). Null without Shizuku or if ps failed. */
    suspend fun runningPackages(packages: Set<String>): Set<String>? {
        if (!privileged.isAvailable) return null
        val r = privileged.exec("ps -A -o NAME")
        return if (r.ok) RunningParser.packages(r.out, packages).takeIf { it.isNotEmpty() } else null
    }

    /**
     * [light]: only what Boost and cleanup need (installed apps and which are running) — no memory, cache
     * or CPU figures, so it takes a fraction of a second instead of many seconds on the head unit.
     */
    suspend fun loadApps(light: Boolean = false): List<AppInfo> = withContext(Dispatchers.IO) {
        @Suppress("DEPRECATION")
        val installed = pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
        val packages = installed.map { it.packageName }.toSet()
        val running = runningPackages(packages)
        val pss: Map<String, Long>? = if (privileged.isAvailable && !light) pssByPackage(packages) else null
        if (light) {
            return@withContext installed.map { ai ->
                AppInfo(
                    packageName = ai.packageName,
                    label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName),
                    isSystem = ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                    isRunning = running?.contains(ai.packageName) ?: false,
                    pssKb = null,
                    cacheBytes = null,
                    isFrozen = !ai.enabled,
                )
            }
        }
        val external: Map<String, Long> = if (privileged.isAvailable) {
            val root = Environment.getExternalStorageDirectory().path
            ExternalCacheParser.parse(privileged.exec("du -sk ${shellQuote(root)}/Android/data/*/cache 2>/dev/null").out)
        } else {
            emptyMap()
        }
        val cpu: Map<String, Double>? = if (privileged.isAvailable) {
            val r = privileged.exec("dumpsys cpuinfo")
            if (r.ok) CpuInfoParser.perPackage(r.out, packages, cores, pidNames(r.out)) else null
        } else {
            null
        }
        val stats = context.getSystemService(StorageStatsManager::class.java)
        val user = Process.myUserHandle()
        val canStats = hasUsageAccess()
        installed.map { ai ->
            val cache = if (canStats) {
                runCatching { stats.queryStatsForPackage(ai.storageUuid, ai.packageName, user).cacheBytes }.getOrNull()
            } else {
                null
            }
            AppInfo(
                packageName = ai.packageName,
                label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName),
                isSystem = ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                // Running from ps (fresh); memory from the possibly cached meminfo, only for apps still running.
                isRunning = running?.contains(ai.packageName) ?: (pss?.containsKey(ai.packageName) ?: false),
                pssKb = pss?.get(ai.packageName)?.takeIf { running == null || ai.packageName in running },
                cacheBytes = ExternalCacheParser.combine(cache, external[ai.packageName]),
                isFrozen = !ai.enabled,
                cpuPercent = cpu?.let { it[ai.packageName] ?: 0.0 },
            )
        }
    }

    /** Every app's cache, data and code size for the journal export; sizes are null without usage access. */
    suspend fun storageRows(): List<app.mcleaner.core.junk.AppStorageRow> = withContext(Dispatchers.IO) {
        @Suppress("DEPRECATION")
        val installed = pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
        val external: Map<String, Long> = if (privileged.isAvailable) {
            val root = Environment.getExternalStorageDirectory().path
            ExternalCacheParser.parse(privileged.exec("du -sk ${shellQuote(root)}/Android/data/*/cache 2>/dev/null").out)
        } else {
            emptyMap()
        }
        val stats = context.getSystemService(StorageStatsManager::class.java)
        val user = Process.myUserHandle()
        val canStats = hasUsageAccess()
        installed.map { ai ->
            val s = if (canStats) runCatching { stats.queryStatsForPackage(ai.storageUuid, ai.packageName, user) }.getOrNull() else null
            app.mcleaner.core.junk.AppStorageRow(
                packageName = ai.packageName,
                label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName),
                isSystem = ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                cacheBytes = s?.cacheBytes,
                externalCacheBytes = external[ai.packageName],
                dataBytes = s?.dataBytes,
                appBytes = s?.appBytes,
            )
        }
    }

    /** Sum of all apps' cache, without the expensive dumpsys. Zero without usage access. */
    suspend fun totalCacheBytes(): Long = withContext(Dispatchers.IO) {
        if (!hasUsageAccess()) return@withContext 0L
        val stats = context.getSystemService(StorageStatsManager::class.java)
        val user = Process.myUserHandle()
        @Suppress("DEPRECATION")
        pm.getInstalledApplications(0).sumOf { ai ->
            runCatching { stats.queryStatsForPackage(ai.storageUuid, ai.packageName, user).cacheBytes }.getOrDefault(0L)
        }
    }

    data class BusyProbe(val packages: Set<String>, val known: Boolean)

    /**
     * Apps that must not be stopped right now: foreground services, playing media, resumed on any display.
     * Output is filtered on the shell side to stay far below the binder limit. If any probe fails or
     * doesn't look like real dumpsys output, [BusyProbe.known] is false and nothing gets force-stopped.
     */
    suspend fun busyPackages(): BusyProbe {
        if (!privileged.isAvailable) return BusyProbe(emptySet(), known = false)
        val services = privileged.exec(
            "dumpsys activity services | grep -E '^[[:space:]]*(\\* ServiceRecord|packageName=|isForeground=)'",
        )
        val media = privileged.exec("dumpsys media_session")
        val activities = privileged.exec(
            "dumpsys activity activities | grep -E '${DumpsysStateParsers.ACTIVITIES_FILTER}'",
        )
        val known = services.ok && DumpsysStateParsers.looksLikeServices(services.out) &&
            media.ok && DumpsysStateParsers.looksLikeMediaSessions(media.out) &&
            activities.ok && DumpsysStateParsers.looksLikeActivities(activities.out)
        val packages = buildSet {
            addAll(DumpsysStateParsers.foregroundServicePackages(services.out))
            // Every session, not only playing: a paused player keeps its queue and position.
            addAll(ProtectedPackages.mediaSessionPackages(media.out))
            addAll(DumpsysStateParsers.resumedPackages(activities.out))
            // Visible next to the focused app (split screen, second display) is in use too.
            addAll(DumpsysStateParsers.visiblePackages(activities.out))
        }
        return BusyProbe(packages, known)
    }

    /** Package → running apps that Android would kill with it; empty when the system does not tell. */
    suspend fun neededBy(): Map<String, Set<String>> {
        if (!privileged.isAvailable) return emptyMap()
        val r = privileged.exec(app.mcleaner.core.policy.AppDependencies.COMMAND)
        return if (r.ok) app.mcleaner.core.policy.AppDependencies.parse(r.out) else emptyMap()
    }

    /** [carUsabilityPackages] plus the keyboard, each with the reason shown in «Автозапуск». */
    suspend fun carProtection(): Map<String, app.mcleaner.core.policy.ProtectReason> = withContext(Dispatchers.IO) {
        ProtectedPackages.reasons(
            accessibility = ProtectedPackages.fromComponentList(secureSetting(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)),
            notifications = ProtectedPackages.fromComponentList(secureSetting(ENABLED_NOTIFICATION_LISTENERS)),
            wallpaper = runCatching { WallpaperManager.getInstance(context).wallpaperInfo?.packageName }.getOrNull(),
            launchers = homePackages(),
            keyboard = imePackage(),
        )
    }

    /**
     * Apps the car needs to stay usable, in any mode: enabled accessibility services and notification
     * listeners, the live wallpaper, and every launcher (HOME handler).
     */
    suspend fun carUsabilityPackages(): Set<String> = withContext(Dispatchers.IO) {
        buildSet {
            addAll(ProtectedPackages.fromComponentList(secureSetting(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)))
            addAll(ProtectedPackages.fromComponentList(secureSetting(ENABLED_NOTIFICATION_LISTENERS)))
            runCatching { WallpaperManager.getInstance(context).wallpaperInfo?.packageName }.getOrNull()?.let(::add)
            addAll(homePackages())
        }
    }

    /** Must never be frozen: every launcher and the current keyboard. */
    suspend fun freezeProtectedPackages(): Set<String> = withContext(Dispatchers.IO) {
        homePackages() + setOfNotNull(imePackage())
    }

    /** Every app that handles HOME, not only the default: the resolved default may be the "android" chooser. */
    fun homePackages(): Set<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val all = runCatching {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(home, PackageManager.MATCH_DISABLED_COMPONENTS).mapNotNull { it.activityInfo?.packageName }
        }.getOrDefault(emptyList())
        return (all + listOfNotNull(launcherPackage())).toSet()
    }

    /** Secure settings via the resolver; via shell when the resolver hides them from apps. */
    private suspend fun secureSetting(key: String): String? {
        val direct = runCatching { Settings.Secure.getString(context.contentResolver, key) }.getOrNull()
        if (direct != null || !privileged.isAvailable) return direct
        val r = privileged.exec("settings get secure ${shellQuote(key)}")
        return if (r.ok) r.out.trim() else null
    }

    /** Still installed for this user (a removed-with-data-kept package counts as gone). */
    fun isInstalled(packageName: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS).flags and ApplicationInfo.FLAG_INSTALLED != 0
    }.getOrDefault(false)

    /**
     * A system app or an update of one, also when removed for this user only (`pm uninstall --user`, a common
     * debloat): installing its saved APK would bring it back as an update of the system package.
     */
    fun installedIsSystem(packageName: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES).flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }.getOrDefault(false)

    /** Full mode: `pm uninstall` (see [app.mcleaner.core.apk.PmCommands.uninstall]); [ApkOutcome.detail] = the failure reason. */
    suspend fun uninstall(packageName: String): ApkOutcome {
        // Removing an app with gigabytes of data (offline maps) can outlast the usual 60 s.
        val r = privileged.execLong(app.mcleaner.core.apk.PmCommands.uninstall(packageName), UNINSTALL_TIMEOUT_MS)
        val ok = app.mcleaner.core.apk.PmOutput.succeeded(r.code, r.out)
        return ApkOutcome(ok, if (ok) "" else app.mcleaner.core.apk.PmOutput.failure(r.out) ?: "exit ${r.code}")
    }

    suspend fun currentUser(): Int {
        if (!privileged.isAvailable) return Process.myUid() / PER_USER_RANGE
        val r = privileged.exec("am get-current-user")
        return if (r.ok) DumpsysStateParsers.currentUser(r.out) else 0
    }

    /** Apps with an icon: what the user can open. */
    suspend fun openablePackages(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .mapNotNullTo(HashSet()) { it.activityInfo?.packageName }
        }.getOrDefault(emptySet())
    }

    fun launcherPackage(): String? = runCatching {
        pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }.getOrNull()

    fun imePackage(): String? =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')

    @Suppress("DEPRECATION")
    fun hasUsageAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    private companion object {
        const val PER_USER_RANGE = 100_000
        const val PSS_TTL_MS = 20_000L
        const val UNINSTALL_TIMEOUT_MS = 300_000L

        /** Settings.Secure.ENABLED_NOTIFICATION_LISTENERS is @hide. */
        const val ENABLED_NOTIFICATION_LISTENERS = "enabled_notification_listeners"
    }

    /** In full mode grant ourselves usage stats and all-files access, so the user doesn't have to. */
    suspend fun ensureGrants() {
        if (!privileged.isAvailable) return
        val me = shellQuote(context.packageName)
        if (!hasUsageAccess()) privileged.exec("appops set $me GET_USAGE_STATS allow")
        if (!hasAllFilesAccess()) {
            if (Build.VERSION.SDK_INT >= 30) {
                privileged.exec("appops set $me MANAGE_EXTERNAL_STORAGE allow")
            } else {
                // Android 9/10: shared storage opens up only with READ_EXTERNAL_STORAGE, WRITE alone is not enough.
                privileged.exec("pm grant $me android.permission.READ_EXTERNAL_STORAGE")
                privileged.exec("pm grant $me android.permission.WRITE_EXTERNAL_STORAGE")
            }
        }
    }

    fun canInstallApps(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun ignoresBatteryOptimizations(): Boolean =
        context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** «Выдать все» with Shizuku: everything [ensureGrants] does plus app installs (updates) and no battery limits. */
    suspend fun grantAll() {
        if (!privileged.isAvailable) return
        ensureGrants()
        val me = shellQuote(context.packageName)
        if (!canInstallApps()) privileged.exec("appops set $me REQUEST_INSTALL_PACKAGES allow")
        if (!ignoresBatteryOptimizations()) privileged.exec("dumpsys deviceidle whitelist ${shellQuote("+" + context.packageName)}")
    }
}
