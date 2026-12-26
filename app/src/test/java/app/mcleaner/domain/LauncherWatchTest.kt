package app.mcleaner.domain

import app.mcleaner.core.launcher.AppliedLayout
import app.mcleaner.core.launcher.CheckState
import app.mcleaner.core.launcher.Place
import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.Privileged
import app.mcleaner.ui.icons.IconTexts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherWatchTest {
    @Test
    fun `what was applied survives MCleaner's restart`() {
        val a = AppliedLayout(
            files = mapOf("cdu_pa_77090126" to Place(1, 0, 0), "cdu_pa_-1574518599" to Place(6, 4, 0)),
            titles = mapOf("cdu_pa_77090126" to "Телефон", "cdu_pa_-1574518599" to "Навигатор | Я.Музыка 70/30"),
            baseMaxId = 34364,
            at = 1798112965155,
            shared = setOf("Maps"),
        )
        assertEquals(a, LauncherWatch.decode(LauncherWatch.encode(a)))
        assertEquals(a.copy(baseMaxId = null), LauncherWatch.decode(LauncherWatch.encode(a.copy(baseMaxId = null))))
        assertNull(LauncherWatch.decode("{"))
        // Written by a version that did not know shared titles.
        assertEquals(a.copy(shared = emptySet()), LauncherWatch.decode(JSONObject(LauncherWatch.encode(a)).apply { remove("shared") }.toString()))
    }

    @Test
    fun `the user is told why the layout went back`() {
        assertEquals(
            "Иконки: окно приложений показало другой порядок (GMC, DVR) — прежняя раскладка возвращена.",
            IconTexts.rolledBack(WatchState.RolledBack(CheckState.WRONG, listOf("GMC", "DVR"), restored = true)),
        )
        assertTrue(IconTexts.rolledBack(WatchState.RolledBack(CheckState.CRASHED, emptyList(), restored = false)).contains("/data/local/tmp/mcleaner-launcher/before-apply"))
        assertEquals(
            "Записано. Из базы лаунчера убрано старых копий раскладки: 34291 строк. Откройте окно приложений («4 квадратика»).",
            IconTexts.applied(ApplyResult.Applied(AppliedLayout(emptyMap(), emptyMap(), 1, 0), BaseCleanup.REMOVED, 34291)),
        )
        assertEquals("Ничего не изменено: окно приложений не закрылось.", IconTexts.applied(ApplyResult.NotStarted("stop")))
    }

    /** The preferences alone: one string by key. */
    private fun prefs(): android.content.SharedPreferences {
        val kept = java.util.concurrent.ConcurrentHashMap<String, String>()
        val loader = javaClass.classLoader
        val editor = java.lang.reflect.Proxy.newProxyInstance(loader, arrayOf(android.content.SharedPreferences.Editor::class.java)) { proxy, m, args ->
            when (m.name) {
                "putString" -> { kept[args[0] as String] = args[1] as String; proxy }
                "remove" -> { kept.remove(args[0] as String); proxy }
                else -> null
            }
        }
        return java.lang.reflect.Proxy.newProxyInstance(loader, arrayOf(android.content.SharedPreferences::class.java)) { _, m, args ->
            if (m.name == "getString") kept[args[0] as String] else editor
        } as android.content.SharedPreferences
    }

    @Test
    fun `a paused watch does not take the window stopped by the next apply for a crash`() = runBlocking {
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val restores = java.util.concurrent.atomic.AtomicInteger()
        val car = object : Privileged {
            override val isAvailable = true
            override suspend fun deleteCache(packageName: String, userId: Int) = false
            override suspend fun exec(command: String): ShellResult {
                if (command.contains("restore ok")) restores.incrementAndGet()
                return ShellResult(0, if (running.get()) "P 7\nend\n" else "P \nend\n")
            }
        }
        val scope = CoroutineScope(Dispatchers.Default)
        val applied = AppliedLayout(emptyMap(), mapOf("cdu_pa_1" to "A"), 1, 0)
        val watch = LauncherWatch(LauncherLayout(car), prefs(), scope)
        watch.start(applied)
        while (watch.state.value != WatchState.Loading) delay(20)
        watch.pause()
        running.set(false)
        delay(LauncherWatch.LOOK_EVERY_MS + 500)
        assertEquals(0, restores.get())
        assertEquals(applied, watch.pending)
        scope.cancel()
    }
}
