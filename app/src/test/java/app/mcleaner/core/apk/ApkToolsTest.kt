package app.mcleaner.core.apk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UninstallPolicyTest {
    private val self = "app.mcleaner"

    private fun verdict(
        pkg: String,
        system: Boolean = false,
        protected: Set<String>? = emptySet(),
        whitelist: Set<String> = emptySet(),
    ) = UninstallPolicy.verdict(pkg, system, self, protected, whitelist)

    @Test
    fun userAppMayBeUninstalled() {
        val v = verdict("com.example.game")
        assertTrue(v.allowed)
        assertFalse(v.whitelisted)
    }

    @Test
    fun systemAndUpdatedSystemAppsAreNot() {
        assertEquals(UninstallBlock.SYSTEM, verdict("com.android.chrome", system = true).block)
    }

    @Test
    fun carAppsAreNeverOffered_evenIfInstalledByTheUser() {
        assertEquals(UninstallBlock.CAR, verdict("com.ecarx.radio").block)
        assertEquals(UninstallBlock.CAR, verdict("com.geely.someapp").block)
        assertEquals(UninstallBlock.GMC, verdict("com.logstas.myregion").block)
    }

    @Test
    fun mcleanerShizukuAndGoogleAreNot() {
        assertEquals(UninstallBlock.SELF, verdict(self).block)
        assertEquals(UninstallBlock.SHIZUKU, verdict("moe.shizuku.privileged.api").block)
        assertEquals(UninstallBlock.ROOT_MANAGER, verdict("eu.chainfire.supersu").block)
        assertEquals(UninstallBlock.GOOGLE, verdict("com.google.android.gms").block)
    }

    @Test
    fun protectedAppsAreNot_andUnknownProtectionFailsClosed() {
        assertEquals(UninstallBlock.PROTECTED, verdict("com.example.launcher", protected = setOf("com.example.launcher")).block)
        assertEquals(UninstallBlock.PROTECTED, verdict("com.example.game", protected = null).block)
    }

    @Test
    fun whitelistedAppIsAllowedButFlaggedForAnExtraWarning() {
        val v = verdict("ru.yandex.music", whitelist = setOf("ru.yandex.music"))
        assertTrue(v.allowed)
        assertTrue(v.whitelisted)
    }

    private fun reinstall(pkg: String?, installedSystem: Boolean = false, protected: Set<String>? = emptySet()) =
        UninstallPolicy.mayReinstall(pkg, self, installedSystem, protected)

    @Test
    fun reinstallIsRefusedForCarAppsGmcSelfShizukuAndUnknownPackages() {
        assertTrue(reinstall("com.example.game"))
        assertFalse(reinstall("com.ecarx.radio"))
        assertFalse(reinstall("com.logstas.myregion"))
        assertFalse(reinstall(self))
        assertFalse(reinstall("moe.shizuku.privileged.api"))
        assertFalse(reinstall(null))
        assertFalse(reinstall("not a package"))
    }

    @Test
    fun reinstallIsRefusedOverSystemGoogleAndProtectedApps() {
        assertFalse(reinstall("com.android.chrome", installedSystem = true))
        assertFalse(reinstall("com.google.android.gms"))
        assertFalse(reinstall("com.example.launcher", protected = setOf("com.example.launcher")))
        assertFalse(reinstall("com.example.game", protected = null))
    }
}

class ApkNamesTest {
    @Test
    fun labelAndVersion() {
        assertEquals("Яндекс Музыка-2024.12.1.apk", ApkNames.fileName("Яндекс Музыка", "2024.12.1", 7, "ru.yandex.music", bundle = false))
    }

    @Test
    fun splitAppsGetABundle() {
        assertEquals("Waze-4.100.apks", ApkNames.fileName("Waze", "4.100", 1, "com.waze", bundle = true))
    }

    @Test
    fun forbiddenCharactersAreReplaced() {
        assertEquals("a_b_c_d_e_f_g_h_i-1_2.apk", ApkNames.fileName("a/b\\c:d*e?f\"g<h>i", "1/2", 1, "x.y", bundle = false))
        assertEquals("tab_new_line-1.apk", ApkNames.fileName("tab\tnew\nline", "1", 1, "x.y", bundle = false))
    }

    @Test
    fun noHiddenOrEmptyNames() {
        assertEquals("app-1.apk", ApkNames.fileName("...app", "1", 1, "x.y", bundle = false))
        assertEquals("com.example.x-1.apk", ApkNames.fileName("  ", "1", 1, "com.example.x", bundle = false))
        assertEquals("com.example.x-1.apk", ApkNames.fileName("..", "1", 1, "com.example.x", bundle = false))
    }

    @Test
    fun missingVersionNameFallsBackToVersionCode() {
        assertEquals("Game-42.apk", ApkNames.fileName("Game", null, 42, "x.y", bundle = false))
        assertEquals("Game-42.apk", ApkNames.fileName("Game", "  ", 42, "x.y", bundle = false))
    }

    @Test
    fun spacesCollapsedAndLongPartsCut() {
        assertEquals("A B-1.apk", ApkNames.fileName("  A   B  ", "1", 1, "x.y", bundle = false))
        val long = ApkNames.fileName("Я".repeat(200), "9".repeat(100), 1, "x.y", bundle = false)
        assertTrue(long.toByteArray().size <= 255)
        assertTrue(long.endsWith(".apk"))
    }

    @Test
    fun namesStayWithin255BytesWithPartSuffix_andNeverSplitASurrogatePair() {
        val emoji = "\uD83D\uDE97".repeat(100) // 🚗 x100: 400 UTF-8 bytes
        val cjk = "地".repeat(100)
        val pkg = "com." + "a".repeat(200)
        for (label in listOf(emoji, cjk, "Я".repeat(300))) {
            val name = ApkNames.withPackage(ApkNames.fileName(label, "1.0." + "9".repeat(80), 1, pkg, bundle = true), pkg)
            assertTrue(name, (name + ".part").toByteArray(Charsets.UTF_8).size <= 255)
            assertTrue(name.endsWith(".apks"))
            assertTrue(name, wellFormed(name))
        }
    }

    private fun wellFormed(s: String): Boolean = s.indices.all { i ->
        val c = s[i]
        when {
            Character.isHighSurrogate(c) -> i + 1 < s.length && Character.isLowSurrogate(s[i + 1])
            Character.isLowSurrogate(c) -> i > 0 && Character.isHighSurrogate(s[i - 1])
            else -> true
        }
    }

    @Test
    fun anotherAppsFileOfTheSameNameGetsThePackageAdded() {
        assertEquals("Карты-1.0-ru.yandex.maps.apk", ApkNames.withPackage("Карты-1.0.apk", "ru.yandex.maps"))
        assertEquals("Карты-1.0-ru.dublgis.apks", ApkNames.withPackage("Карты-1.0.apks", "ru.dublgis"))
    }

    @Test
    fun bundleEntryNamesAreBaseAndSplits() {
        assertEquals("base.apk", ApkNames.bundleEntry("/data/app/com.waze-1/base.apk"))
        assertEquals("split_config.arm64_v8a.apk", ApkNames.bundleEntry("/data/app/com.waze-1/split_config.arm64_v8a.apk"))
    }
}

class SavedApksTest {
    private fun e(name: String, bytes: Long = 100, at: Long = 0, file: Boolean = true) = SavedApks.Entry(name, bytes, at, file)

    @Test
    fun listsOnlyApkFilesNewestFirst() {
        val list = SavedApks.list(
            listOf(
                e("Старое-1.0.apk", 10, at = 1_000),
                e("Waze-4.100.apks", 20, at = 3_000),
                e("notes.txt", at = 5_000),
                e("Game-2.apk.part", at = 6_000),
                e(".staging", file = false, at = 7_000),
                e(".hidden.apk", at = 8_000),
                e("dir.apk", file = false, at = 9_000),
            ),
        )
        assertEquals(listOf("Waze-4.100.apks", "Старое-1.0.apk"), list.map { it.name })
        assertTrue(list[0].bundle)
        assertFalse(list[1].bundle)
        assertEquals(20L, list[0].bytes)
        assertEquals(3_000L, list[0].modifiedMs)
    }

    @Test
    fun versionIsGuessedFromTheName() {
        assertEquals("4.100", SavedApks.versionFromName("Waze-4.100.apks"))
        assertEquals("2024.12.1", SavedApks.versionFromName("Яндекс-Музыка-2024.12.1.apk"))
        assertEquals("1.0", SavedApks.versionFromName("Карты-1.0-ru.yandex.maps.apk"))
        assertNull(SavedApks.versionFromName("something.apk"))
        assertNull(SavedApks.versionFromName("my-app.apk"))
    }

    @Test
    fun onlyPlainApkNamesInTheFolderMayBeDeleted() {
        assertTrue(SavedApks.isSafeName("Game-1.apk"))
        assertTrue(SavedApks.isSafeName("Waze-4.100.apks"))
        assertFalse(SavedApks.isSafeName("../settings.json"))
        assertFalse(SavedApks.isSafeName("sub/Game-1.apk"))
        assertFalse(SavedApks.isSafeName("..apk"))
        assertFalse(SavedApks.isSafeName(".hidden.apk"))
        assertFalse(SavedApks.isSafeName("notes.txt"))
        assertFalse(SavedApks.isSafeName(""))
    }
}

class PmOutputTest {
    @Test
    fun successOnlyWithExitZeroAndSuccessLine() {
        assertTrue(PmOutput.succeeded(0, "Success\n"))
        assertFalse(PmOutput.succeeded(0, "Failure [DELETE_FAILED_INTERNAL_ERROR]"))
        assertFalse(PmOutput.succeeded(1, "Failure [DELETE_FAILED_DEVICE_POLICY_MANAGER]"))
        assertFalse(PmOutput.succeeded(0, ""))
        assertFalse(PmOutput.succeeded(124, "Success"))
    }

    @Test
    fun failureReasonInBrackets() {
        assertEquals("DELETE_FAILED_INTERNAL_ERROR", PmOutput.failure("Failure [DELETE_FAILED_INTERNAL_ERROR]\n"))
        assertEquals("INSTALL_FAILED_VERSION_DOWNGRADE", PmOutput.failure("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]"))
        assertEquals("Unknown package: x", PmOutput.failure("Unknown package: x\n"))
        assertNull(PmOutput.failure(""))
    }

    @Test
    fun sessionIdOfInstallCreate() {
        assertEquals(1234, PmOutput.sessionId("Success: created install session [1234]\n"))
        assertNull(PmOutput.sessionId("Error: something"))
    }
}

class PmCommandsTest {
    @Test
    fun stagingCopiesIntoDataLocalTmp_whereSystemServerMayOpenTheFile() {
        assertEquals("/data/local/tmp/mcleaner-apk/base.apk", PmCommands.staged("base.apk"))
        assertEquals(
            "mkdir -p /data/local/tmp/mcleaner-apk && cp '/storage/emulated/0/MCleaner/apk/.handover/It'\\''s.apk' '/data/local/tmp/mcleaner-apk/base.apk' && chmod 644 '/data/local/tmp/mcleaner-apk/base.apk'",
            PmCommands.stage("/storage/emulated/0/MCleaner/apk/.handover/It's.apk", "base.apk"),
        )
        assertEquals("sha256sum '/data/local/tmp/mcleaner-apk/base.apk'", PmCommands.sha256(PmCommands.staged("base.apk")))
        assertTrue(PmCommands.clearStaged().contains("/data/local/tmp/mcleaner-apk"))
    }

    @Test
    fun pathsAreQuoted() {
        assertEquals("pm install-write -S 100 7 'split_config.xx.apk' '/sd/a b/split_config.xx.apk'", PmCommands.installWrite(7, 100, "split_config.xx.apk", "/sd/a b/split_config.xx.apk"))
    }

    @Test
    fun sessionCommands() {
        assertEquals("pm install-create -r -S 300", PmCommands.installCreate(300))
        assertEquals("pm install-commit 7", PmCommands.installCommit(7))
        assertEquals("pm install-abandon 7", PmCommands.installAbandon(7))
    }

    @Test
    fun uninstallRemovesThePackageForEveryUser() {
        assertEquals("pm uninstall 'com.example.game'", PmCommands.uninstall("com.example.game"))
    }

    @Test
    fun bundleEntriesMustBePlainApkNames() {
        assertTrue(PmCommands.isPlainApkName("base.apk"))
        assertTrue(PmCommands.isPlainApkName("split_config.arm64_v8a.apk"))
        assertFalse(PmCommands.isPlainApkName("../base.apk"))
        assertFalse(PmCommands.isPlainApkName("dir/base.apk"))
        assertFalse(PmCommands.isPlainApkName(".apk"))
        assertFalse(PmCommands.isPlainApkName("a b.apk"))
    }
}
