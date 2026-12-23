package app.mcleaner.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class FoldStateTest {
    private enum class Block { FIRST, SECOND }

    private val saved = HashMap<String, Boolean>()
    private fun state() = FoldState(Block.entries, open = { it == Block.FIRST }, read = { saved[it] }, write = { k, v -> saved[k] = v })

    @Test
    fun `until the user taps, only the blocks open by default are open`() {
        assertEquals(setOf(Block.SECOND), state().folded.value)
    }

    @Test
    fun `the user's choice is kept for the next time`() {
        state().set(Block.FIRST, true)
        assertEquals(setOf(Block.FIRST, Block.SECOND), state().folded.value)
        state().set(Block.SECOND, false)
        assertEquals(setOf(Block.FIRST), state().folded.value)
    }

    /** The preferences of 1.16 builds already on the car: block name → folded. */
    @Test
    fun `reads what is saved under the block's name`() {
        saved["FIRST"] = true
        saved["SECOND"] = false
        assertEquals(setOf(Block.FIRST), state().folded.value)
    }
}
