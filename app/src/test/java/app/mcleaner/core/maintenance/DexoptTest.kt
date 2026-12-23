package app.mcleaner.core.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DexoptTest {
    private val dump = """
        Dexopt state:
          [com.android.cts.priv.ctsshim]
          [com.android.providers.calendar]
            path: /system/priv-app/CalendarProvider/CalendarProvider.apk
              arm64: [status=quicken] [reason=prebuilt]
          [com.shihab.diplay]
            path: /data/app/com.shihab.diplay-FMtf==/base.apk
              arm64: [status=run-from-apk] [reason=unknown]
          [ru.yandex.yandexnavi]
            path: /data/app/ru.yandex.yandexnavi-1/base.apk
              arm64: [status=speed-profile] [reason=bg-dexopt]
              arm: [status=quicken] [reason=install]
          [com.launcher]
            path: /system/app/Launcher/Launcher.apk
              arm64: [status=speed] [reason=prebuilt]
    """.trimIndent()

    @Test
    fun `status per package, the worst one when there are several`() {
        assertEquals(
            mapOf(
                "com.android.providers.calendar" to "quicken",
                "com.shihab.diplay" to "run-from-apk",
                "ru.yandex.yandexnavi" to "quicken",
                "com.launcher" to "speed",
            ),
            Dexopt.parse(dump),
        )
    }

    @Test
    fun `ranks from not compiled to fully compiled`() {
        assertTrue(Dexopt.rank("run-from-apk") < Dexopt.rank("quicken"))
        assertTrue(Dexopt.rank("quicken") < Dexopt.rank("speed-profile"))
        assertTrue(Dexopt.rank("speed-profile") < Dexopt.rank("speed"))
        assertTrue(Dexopt.rank("speed") <= Dexopt.rank("everything"))
        assertFalse(Dexopt.isOptimal("run-from-apk"))
        assertTrue(Dexopt.isOptimal("speed-profile"))
    }

    @Test
    fun `plan compiles important apps fully first, other user apps by profile, only when it helps`() {
        val statuses = Dexopt.parse(dump)
        val plan = Dexopt.plan(
            statuses,
            userApps = setOf("com.shihab.diplay", "ru.yandex.yandexnavi"),
            important = setOf("ru.yandex.yandexnavi", "com.launcher"),
        )
        assertEquals(
            listOf(CompileStep("ru.yandex.yandexnavi", "speed"), CompileStep("com.shihab.diplay", "speed-profile")),
            plan,
        )
    }

    /** «Навигатора нет в списке»: a candidate missing from the plan must be explained by the ready list. */
    @Test
    fun `ready lists the apps the plan leaves out because they are already at their target`() {
        val statuses = mapOf("navi" to "speed", "music" to "speed-profile", "game" to "speed-profile", "chat" to "quicken", "system" to "speed")
        val userApps = setOf("navi", "music", "game", "chat", "no.code")
        val important = setOf("navi", "music", "not.installed")
        assertEquals(setOf("navi", "game"), Dexopt.ready(statuses, userApps, important))
        assertEquals(setOf("music", "chat"), Dexopt.plan(statuses, userApps, important).map { it.packageName }.toSet())
    }

    @Test
    fun `an app moves from the plan to the ready list once compiled`() {
        val important = setOf("navi")
        assertEquals(emptySet<String>(), Dexopt.ready(mapOf("navi" to "quicken"), emptySet(), important))
        assertEquals(setOf("navi"), Dexopt.ready(mapOf("navi" to "speed"), emptySet(), important))
        assertEquals(emptyList<CompileStep>(), Dexopt.plan(mapOf("navi" to "speed"), emptySet(), important))
    }

    @Test
    fun `every candidate with a known status is either in the plan or ready, never both`() {
        val all = listOf(
            "error", "run-from-apk", "extract", "assume-verified", "verify", "interpret-only", "quicken",
            "space-profile", "space", "speed-profile", "speed", "everything", "something-new",
        )
        val statuses = all.associateBy { "own.$it" } + all.associateBy { "white.$it" }
        val userApps = all.map { "own.$it" }.toSet() + "own.no.code"
        val important = all.map { "white.$it" }.toSet() + "white.not.installed"
        val plan = Dexopt.plan(statuses, userApps, important).map { it.packageName }
        val ready = Dexopt.ready(statuses, userApps, important)
        assertEquals(statuses.keys.sorted(), (plan + ready).sorted())
        assertEquals(setOf("own.speed-profile", "own.speed", "own.everything", "white.speed", "white.everything"), ready)
    }

    @Test
    fun `apps compiled with the firmware`() {
        assertEquals(setOf("com.android.providers.calendar", "com.launcher"), Dexopt.prebuilt(dump))
        // One of the two code paths was compiled later: no longer as it came.
        val mixed = "  [a.b]\n    path: /system/a.apk\n      arm64: [status=speed] [reason=prebuilt]\n      arm: [status=speed] [reason=unknown]"
        assertEquals(emptySet<String>(), Dexopt.prebuilt(mixed))
    }

    @Test
    fun `a step whose app is prepared already is dropped`() {
        val steps = listOf(CompileStep("navi", "speed"), CompileStep("game", "speed-profile"), CompileStep("new", "speed"))
        assertEquals(listOf(steps[1], steps[2]), Dexopt.stillNeeded(steps, mapOf("navi" to "speed", "game" to "quicken")))
    }
}
