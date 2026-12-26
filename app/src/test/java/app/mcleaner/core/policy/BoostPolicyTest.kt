package app.mcleaner.core.policy

import app.mcleaner.core.model.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoostPolicyTest {
    private fun app(pkg: String, system: Boolean = false, running: Boolean = true) =
        AppInfo(pkg, pkg, isSystem = system, isRunning = running, pssKb = 1000, cacheBytes = 10, isFrozen = false)

    private fun ctx(
        whitelist: Set<String> = emptySet(),
        stopGoogle: Boolean = false,
        foreground: String? = null,
        busy: Set<String> = emptySet(),
    ) = BoostContext(
        whitelist = whitelist,
        stopGoogle = stopGoogle,
        foregroundPackage = foreground,
        launcherPackage = "com.ecarx.launcher2",
        imePackage = "com.example.ime",
        selfPackage = "app.mcleaner",
        busyPackages = busy,
    )

    @Test
    fun skipReason_explainsWhyARunningAppStays() {
        val c = ctx(whitelist = setOf("ru.yandex.music"), busy = setOf("com.player"))
        assertEquals(null, BoostPolicy.skipReason(app("com.example.game"), c))
        assertEquals(SkipReason.WHITELIST, BoostPolicy.skipReason(app("ru.yandex.music"), c))
        assertEquals(SkipReason.IN_USE, BoostPolicy.skipReason(app("com.player"), c))
        assertEquals(SkipReason.IN_USE, BoostPolicy.skipReason(app("com.example.ime"), c))
        assertEquals(SkipReason.SYSTEM, BoostPolicy.skipReason(app("com.android.settings", system = true), c))
        assertEquals(SkipReason.SYSTEM, BoostPolicy.skipReason(app("com.ecarx.radio"), c))
        assertEquals(SkipReason.GOOGLE, BoostPolicy.skipReason(app("com.google.android.gms", system = true), c))
        assertEquals(SkipReason.SELF, BoostPolicy.skipReason(app("app.mcleaner"), c))
    }

    @Test
    fun `an app that a kept app needs is not stopped`() {
        val microG = "app.revanced.android.gms"
        val maps = "com.google.android.apps.maps"
        val apps = listOf(app(microG), app(maps), app("com.example.game"))
        val c = ctx(whitelist = setOf(maps)).copy(neededBy = mapOf(microG to setOf(maps, "com.example.game")))
        assertEquals(SkipReason.NEEDED, BoostPolicy.skipReason(app(microG), c))
        assertEquals(setOf(maps), BoostPolicy.keptUsers(microG, c))
        assertEquals(listOf("com.example.game"), BoostPolicy.killCandidates(apps, c))
        // Needed only by an app that is stopped too.
        assertEquals(listOf(microG, maps, "com.example.game"), BoostPolicy.killCandidates(apps, c.copy(whitelist = emptySet())))
        // Through another app; a circle ends.
        val chain = c.copy(neededBy = mapOf(microG to setOf("a.b"), "a.b" to setOf(maps, microG)))
        assertEquals(SkipReason.NEEDED, BoostPolicy.skipReason(app(microG), chain))
    }

    @Test
    fun skipReason_agreesWithKillCandidates() {
        val apps = listOf(app("com.example.game"), app("ru.yandex.music"), app("com.player"), app("com.android.settings", system = true))
        val c = ctx(whitelist = setOf("ru.yandex.music"), busy = setOf("com.player"))
        assertEquals(BoostPolicy.killCandidates(apps, c), apps.filter { BoostPolicy.skipReason(it, c) == null }.map { it.packageName })
    }

    @Test
    fun trimTargets_kept_running_apps_get_a_gentle_signal() {
        val apps = listOf(
            app("ru.yandex.yandexnavi"), // whitelisted, background
            app("com.player"), // busy (playing)
            app("com.ecarx.launcher2", system = true), // launcher
            app("com.example.game"), // will be stopped instead
            app("com.android.settings", system = true), // system: left alone
            app("app.mcleaner"),
            app("ru.yandex.music", running = false),
        )
        val c = ctx(whitelist = setOf("ru.yandex.yandexnavi", "ru.yandex.music"), busy = setOf("com.player")).copy(gentleTrim = true)
        assertEquals(
            listOf("ru.yandex.yandexnavi" to "MODERATE", "com.player" to "RUNNING_LOW", "com.ecarx.launcher2" to "RUNNING_LOW"),
            BoostPolicy.trimTargets(apps, c),
        )
        assertEquals(emptyList<Pair<String, String>>(), BoostPolicy.trimTargets(apps, c.copy(gentleTrim = false)))
    }

    @Test
    fun trimTargets_skip_system_processes_that_are_busy_but_not_the_launcher() {
        // "android" (system_server) handles HOME on some firmwares; signalling it fails every boost.
        val apps = listOf(app("android", system = true), app("com.android.settings", system = true), app("com.ecarx.launcher2", system = true))
        val c = ctx(busy = setOf("android", "com.android.settings")).copy(gentleTrim = true)
        assertEquals(listOf("com.ecarx.launcher2" to "RUNNING_LOW"), BoostPolicy.trimTargets(apps, c))
    }

    @Test
    fun canClose_onlyRunningAppsThatMayBeStopped() {
        assertTrue(BoostPolicy.canClose(app("com.shihab.diplay", running = true), "app.mcleaner"))
        // Already stopped: nothing to close (the sheet used to still offer «Остановить»).
        assertFalse(BoostPolicy.canClose(app("com.shihab.diplay", running = false), "app.mcleaner"))
        assertFalse(BoostPolicy.canClose(app("com.android.systemui", system = true, running = true), "app.mcleaner"))
        assertFalse(BoostPolicy.canClose(app("app.mcleaner", running = true), "app.mcleaner"))
    }

    @Test
    fun userBackgroundApp_isCandidate() {
        assertEquals(listOf("com.example.game"), BoostPolicy.killCandidates(listOf(app("com.example.game")), ctx()))
    }

    @Test
    fun notRunning_notCandidate() {
        assertTrue(BoostPolicy.killCandidates(listOf(app("com.example.game", running = false)), ctx()).isEmpty())
    }

    @Test
    fun whitelisted_notKilled() {
        val apps = listOf(app("ru.yandex.yandexnavi"))
        assertTrue(BoostPolicy.killCandidates(apps, ctx(whitelist = setOf("ru.yandex.yandexnavi"))).isEmpty())
    }

    @Test
    fun systemApp_notKilled() {
        assertTrue(BoostPolicy.killCandidates(listOf(app("com.android.settings", system = true)), ctx()).isEmpty())
    }

    @Test
    fun ecarxAndGeelyPrefixes_neverKilled() {
        val apps = listOf(app("com.ecarx.weather"), app("com.geely.hicar"))
        assertTrue(BoostPolicy.killCandidates(apps, ctx()).isEmpty())
        assertTrue(BoostPolicy.blindKillCandidates(apps, ctx()).isEmpty())
    }

    @Test
    fun foregroundAndMediaApps_notKilled() {
        val apps = listOf(app("ru.yandex.yandexnavi"), app("ru.fmplay"), app("com.example.game"))
        val result = BoostPolicy.killCandidates(apps, ctx(foreground = "ru.yandex.yandexnavi", busy = setOf("ru.fmplay")))
        assertEquals(listOf("com.example.game"), result)
    }

    @Test
    fun busyProbeFailed_nothingKilled() {
        val apps = listOf(app("com.example.navitel"), app("com.example.game"))
        assertTrue(BoostPolicy.killCandidates(apps, ctx().copy(busyKnown = false)).isEmpty())
    }

    @Test
    fun selfShizukuLauncherIme_notKilled() {
        val apps = listOf(
            app("app.mcleaner"), app(BoostPolicy.SHIZUKU_PACKAGE), app("com.ecarx.launcher2"), app("com.example.ime"),
        )
        assertTrue(BoostPolicy.killCandidates(apps, ctx()).isEmpty())
    }

    @Test
    fun google_notKilledByDefault_killedWhenStopGoogle() {
        val apps = listOf(app("com.google.android.gms", system = true), app("com.android.vending"))
        assertTrue(BoostPolicy.killCandidates(apps, ctx()).isEmpty())
        assertEquals(
            listOf("com.google.android.gms", "com.android.vending"),
            BoostPolicy.killCandidates(apps, ctx(stopGoogle = true)),
        )
    }

    @Test
    fun google_whitelisted_notKilledEvenWhenStopGoogle() {
        val apps = listOf(app("com.google.android.gms", system = true))
        assertTrue(BoostPolicy.killCandidates(apps, ctx(whitelist = setOf("com.google.android.gms"), stopGoogle = true)).isEmpty())
    }

    @Test
    fun blind_includesNotRunning_neverGoogle() {
        val apps = listOf(
            app("com.example.game", running = false),
            app("com.android.vending", running = false),
            app("com.android.settings", system = true, running = false),
        )
        assertEquals(listOf("com.example.game"), BoostPolicy.blindKillCandidates(apps, ctx(stopGoogle = true)))
    }

    @Test
    fun cacheTargets_skipWhitelistAndPrefixes_includeGoogle() {
        val apps = listOf(
            app("ru.yandex.yandexnavi"), app("com.ecarx.map", system = true),
            app("com.google.android.gms", system = true), app("com.example.game", running = false),
        )
        assertEquals(
            listOf("com.google.android.gms", "com.example.game"),
            BoostPolicy.cacheTargets(apps, setOf("ru.yandex.yandexnavi")),
        )
    }

    @Test
    fun canStopManually_userAndGoogleOnly() {
        assertTrue(BoostPolicy.canStopManually(app("com.example.game"), "app.mcleaner"))
        assertTrue(BoostPolicy.canStopManually(app("com.google.android.gms", system = true), "app.mcleaner"))
        assertFalse(BoostPolicy.canStopManually(app("com.android.settings", system = true), "app.mcleaner"))
        assertFalse(BoostPolicy.canStopManually(app("com.ecarx.radio"), "app.mcleaner"))
        assertFalse(BoostPolicy.canStopManually(app("app.mcleaner"), "app.mcleaner"))
    }

    private fun canFreeze(pkg: String, system: Boolean = false, whitelist: Set<String> = emptySet(), protected: Set<String> = emptySet()) =
        BoostPolicy.canFreeze(app(pkg, system = system), "app.mcleaner", whitelist, protected)

    @Test
    fun canFreeze_rejectsSystemGoogleSelfShizuku() {
        assertTrue(canFreeze("com.example.game"))
        assertFalse(canFreeze("com.android.settings", system = true))
        assertFalse(canFreeze("com.android.vending"))
        assertFalse(canFreeze("app.mcleaner"))
        assertFalse(canFreeze(BoostPolicy.SHIZUKU_PACKAGE))
        assertFalse(canFreeze("eu.chainfire.supersu"))
        assertFalse(canFreeze("com.geely.hicar"))
        assertFalse(canFreeze("com.ecarx.launcher2"))
    }

    @Test
    fun canFreeze_rejectsLaunchersImeAndWhitelist() {
        val protected = setOf("com.example.launcher", "com.other.home", "com.example.keyboard")
        assertFalse(canFreeze("com.example.launcher", protected = protected))
        assertFalse(canFreeze("com.other.home", protected = protected))
        assertFalse(canFreeze("com.example.keyboard", protected = protected))
        assertFalse(canFreeze("ru.yandex.yandexnavi", whitelist = setOf("ru.yandex.yandexnavi")))
        assertTrue(canFreeze("com.example.game", whitelist = setOf("ru.yandex.yandexnavi"), protected = protected))
    }

    @Test
    fun cacheTargets_skipBusy() {
        val apps = listOf(app("ru.paused.player"), app("com.example.a11y"), app("com.example.game"))
        assertEquals(
            listOf("com.example.game"),
            BoostPolicy.cacheTargets(apps, emptySet(), busy = setOf("ru.paused.player", "com.example.a11y")),
        )
    }

    @Test
    fun cacheTargets_nothingWhenBusyUnknown() {
        val apps = listOf(app("ru.yandex.yandexnavi"), app("com.example.game"))
        assertEquals(emptyList<String>(), BoostPolicy.cacheTargets(apps, emptySet(), busy = emptySet(), busyKnown = false))
    }

    @Test
    fun cacheTargets_neverSelfOrShizuku() {
        val apps = listOf(app("app.mcleaner"), app(BoostPolicy.SHIZUKU_PACKAGE), app("com.example.game"))
        assertEquals(listOf("com.example.game"), BoostPolicy.cacheTargets(apps, emptySet(), selfPackage = "app.mcleaner"))
    }

    /** Installed on the Monjaro (app-storage.txt, 2026-12-22): most of the firmware's own apps have no `com.` prefix. */
    private val firmwareApps = listOf(
        "ecarx.launcher3", "ecarx.settings", "ecarx.hvac.app", "ecarx.xcgoncall", "ecarx.tcam.service",
        "ecarx.bluetooth.service.extension", "ecarx.notificationcenterui", "ecarx.xsf.mediacenter", "net.easyconn",
    )

    @Test
    fun `the firmware's ecarx apps and CarbitLink are car system apps`() {
        firmwareApps.forEach { assertTrue(it, BoostPolicy.isCarSystem(it)) }
        listOf("ecarxtools.free", "com.example.ecarx.skin", "net.easyconnect.vpn", "com.cam.geely", "ecarx").forEach {
            assertFalse(it, BoostPolicy.isCarSystem(it))
        }
    }

    @Test
    fun `cache of car apps is never cleared, the dashcam app's included`() {
        val apps = (firmwareApps + "com.cam.geely" + "com.example.game").map { app(it) }
        assertEquals(
            listOf("com.example.game"),
            BoostPolicy.cacheTargets(apps, emptySet(), emptySet(), busyKnown = true, selfPackage = "app.mcleaner"),
        )
    }

    @Test
    fun `boost never stops the dashcam app, the user still may`() {
        val dvr = app("com.cam.geely")
        assertTrue(BoostPolicy.killCandidates(listOf(dvr), ctx()).isEmpty())
        assertTrue(BoostPolicy.blindKillCandidates(listOf(dvr), ctx()).isEmpty())
        // Installed by the user, unlike the firmware's apps: everything done by hand stays possible.
        assertTrue(BoostPolicy.canClose(dvr, "app.mcleaner"))
        assertTrue(canFreeze("com.cam.geely"))
        assertTrue(app.mcleaner.core.apk.UninstallPolicy.verdict("com.cam.geely", false, "app.mcleaner", emptySet(), emptySet()).allowed)
        val autostart = app.mcleaner.core.autostart.AutostartApp("com.cam.geely", "DVR", isSystem = false, stopped = false, frozen = false, receivers = emptyList())
        assertTrue(app.mcleaner.core.autostart.AutostartPolicy.canToggle(autostart, "app.mcleaner"))
    }

    @Test
    fun `the root manager is left alone like Shizuku`() {
        for (pkg in listOf("eu.chainfire.supersu", "com.topjohnwu.magisk", BoostPolicy.SHIZUKU_PACKAGE)) {
            assertFalse(BoostPolicy.canStopManually(app(pkg), "app.mcleaner"))
            assertEquals(emptyList<String>(), BoostPolicy.cacheTargets(listOf(app(pkg)), emptySet()))
            assertFalse(BackgroundPolicy.canRestrict(app(pkg), "app.mcleaner", emptySet(), emptySet()))
        }
    }
}
