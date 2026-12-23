package app.mcleaner.ui.common

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which submenus of a screen are folded. Only how the screen looks, so it is kept apart from the settings and their backup. */
class FoldState<B : Enum<B>>(
    blocks: List<B>,
    /** Until the user folds or opens the block. */
    open: (B) -> Boolean,
    read: (String) -> Boolean?,
    private val write: (String, Boolean) -> Unit,
) {
    private val _folded = MutableStateFlow(blocks.filter { read(it.name) ?: !open(it) }.toSet())
    val folded: StateFlow<Set<B>> = _folded.asStateFlow()

    fun set(block: B, folded: Boolean) {
        _folded.value = if (folded) _folded.value + block else _folded.value - block
        write(block.name, folded)
    }

    companion object {
        /** Saved in the preferences file [name]. */
        fun <B : Enum<B>> of(context: Context, name: String, blocks: List<B>, open: (B) -> Boolean): FoldState<B> {
            val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            return FoldState(blocks, open, { if (prefs.contains(it)) prefs.getBoolean(it, true) else null }) { k, v -> prefs.edit().putBoolean(k, v).apply() }
        }
    }
}
