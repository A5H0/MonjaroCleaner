package app.mcleaner.core.diag

import app.mcleaner.core.ReadOnlyShell
import org.junit.Test

class SystemRestartsTest {
    /** It runs as root on the car. */
    @Test
    fun `only looks`() = ReadOnlyShell.assertReadOnly(SystemRestarts.COMMAND)
}
