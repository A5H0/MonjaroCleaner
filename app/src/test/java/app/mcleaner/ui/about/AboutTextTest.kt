package app.mcleaner.ui.about

import app.mcleaner.core.update.ORIGINAL_REPO
import app.mcleaner.core.update.UPDATE_REPO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutTextTest {
    private val owner = UPDATE_REPO.substringBefore('/')

    @Test
    fun `about never shows the fork's own account`() {
        AboutText.ALL.forEach { assertFalse(it, it.contains(owner, ignoreCase = true)) }
        assertFalse(ORIGINAL_REPO.contains(owner, ignoreCase = true))
    }

    @Test
    fun `updates come from the fork, about links to the original`() {
        assertNotEquals(UPDATE_REPO, ORIGINAL_REPO)
        assertEquals("harms-danil/MonjaroCleaner", ORIGINAL_REPO)
        assertTrue(AboutText.FORK_INTRO.second.contains("harms-danil"))
    }

    @Test
    fun `every card text has both languages`() {
        AboutText.ALL.forEach { assertTrue(it.isNotBlank()) }
    }
}
