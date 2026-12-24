package app.mcleaner.domain

import app.mcleaner.core.model.ShellResult
import app.mcleaner.privileged.FakePrivileged
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundLimiterTest {
    @Test
    fun reapply_onlyTouchesAppsThatMayBeRestricted_andAfterReinstall() = runTest {
        val fake = FakePrivileged()
        // After a reinstall the op is back at default: Android 9 prints no op line.
        fake.responses["cmd appops get 'com.example.game' RUN_ANY_IN_BACKGROUND"] = ShellResult(0, "No operations.\nDefault mode: allow\n")
        fake.responses["cmd appops get 'com.ecarx.radio' RUN_ANY_IN_BACKGROUND"] = ShellResult(0, "No operations.\nDefault mode: allow\n")
        BackgroundLimiter(fake).reapply(setOf("com.example.game", "com.ecarx.radio"), allowed = { it == "com.example.game" })
        assertTrue("cmd appops set 'com.example.game' RUN_ANY_IN_BACKGROUND ignore" in fake.calls)
        assertTrue(fake.calls.none { "com.ecarx.radio" in it })
    }

    @Test
    fun reapply_neverAsksAppopsAboutSkippedApps_evenOnTheNextPass() = runTest {
        // On the car SD Maid (protected) and a removed browser were asked about on every start; appops failed
        // with 255 «No UID» for the removed one.
        val fake = FakePrivileged()
        val limiter = BackgroundLimiter(fake)
        repeat(2) { limiter.reapply(setOf("eu.thedarken.sdm", "com.yandex.browser"), allowed = { false }) }
        assertTrue(fake.calls.isEmpty())
    }

    @Test
    fun liftingIsReportedAsDone_whenAndroidDropsTheOp() = runTest {
        val fake = FakePrivileged()
        fake.responses["cmd appops get 'com.example.game' RUN_ANY_IN_BACKGROUND"] = ShellResult(0, "No operations.\nDefault mode: allow\n")
        assertEquals(true, BackgroundLimiter(fake).set("com.example.game", restricted = false))
    }
}
