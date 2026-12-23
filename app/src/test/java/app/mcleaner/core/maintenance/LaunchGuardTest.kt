package app.mcleaner.core.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchGuardTest {
    private fun check(pkg: String, process: String = pkg, protected: Set<String> = emptySet()) =
        LaunchGuard.check(pkg, self = "app.mcleaner", protected = protected, screen = LaunchScreen("$pkg/.Main", setOf(process)))

    @Test
    fun `own and system apps with a screen are measured`() {
        assertNull(check("ru.yandex.yandexnavi"))
        assertNull(check("com.android.calendar"))
        assertNull(check("com.android.calendar", process = "com.android.calendar:ui"))
    }

    @Test
    fun `what must not be opened and closed is not measured`() {
        assertEquals(LaunchSkip.SELF, check("app.mcleaner"))
        assertEquals(LaunchSkip.ACCESS, check("moe.shizuku.privileged.api"))
        for (car in listOf("ecarx.settings", "com.ecarx.btphone", "com.geely.x", "net.easyconn", "com.cam.geely")) {
            assertEquals(car, LaunchSkip.CAR, check(car))
        }
        assertEquals(LaunchSkip.IN_USE, check("com.launcher", protected = setOf("com.launcher")))
    }

    @Test
    fun `nothing to open`() {
        assertEquals(LaunchSkip.NO_SCREEN, LaunchGuard.check("a.b", "app.mcleaner", emptySet(), screen = null))
    }

    /** Whether it is closed is seen by the process name: under another name every start after the first would be warm. */
    @Test
    fun `a screen in someone else's process is not measured`() {
        assertEquals(LaunchSkip.SHARED_PROCESS, check("com.android.contacts", process = "android.process.acore"))
        assertEquals(LaunchSkip.SHARED_PROCESS, check("a.b", process = "a.bc"))
    }

    /** «ps» would not find it by the app's name, yet `am kill` ends it together with the app. */
    @Test
    fun `a service in another process is not measured either`() {
        val screen = LaunchScreen("a.b/.Main", setOf("a.b", "a.b:push", "com.vendor.remote"))
        assertEquals(LaunchSkip.SHARED_PROCESS, LaunchGuard.check("a.b", "app.mcleaner", emptySet(), screen))
        assertNull(LaunchGuard.check("a.b", "app.mcleaner", emptySet(), screen.copy(processes = setOf("a.b", "a.b:push"))))
    }
}
