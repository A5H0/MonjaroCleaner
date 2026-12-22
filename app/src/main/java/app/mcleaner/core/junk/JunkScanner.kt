package app.mcleaner.core.junk

import java.io.File
import java.nio.file.Files

/**
 * Walks [root] without following symlinks, skipping unreadable directories and stopping at [maxDepth].
 * Anything modified less than [minAgeMs] before [now] is skipped: likely a download or a file being written.
 */
class JunkScanner(
    private val maxDepth: Int = 12,
    private val now: () -> Long = System::currentTimeMillis,
    private val minAgeMs: Long = MIN_AGE_MS,
    /** Anything dated before this is skipped too. */
    private val notBeforeMs: Long = Long.MIN_VALUE,
) {
    /** [skip]: folders not to look into (kept apps' files: gigabytes of maps and music). May throw to stop the walk. */
    fun scan(root: File, skip: (File) -> Boolean = { false }): List<JunkItem> {
        val out = mutableListOf<JunkItem>()
        walkChildren(root, depth = 1, Walk(root.path, notBeforeMs..now() - minAgeMs, skip, out))
        return out
    }

    private class Walk(val root: String, val dates: LongRange, val skip: (File) -> Boolean, val out: MutableList<JunkItem>)

    private fun walkChildren(dir: File, depth: Int, w: Walk) {
        if (depth > maxDepth) return
        val children = dir.listFiles() ?: return
        for (child in children.sortedBy { it.name }) {
            if (Files.isSymbolicLink(child.toPath())) continue
            if (child.isDirectory) {
                if (w.skip(child)) continue
                val listing = child.listFiles() ?: continue
                if (listing.isEmpty()) {
                    if (child.lastModified() !in w.dates) continue
                    JunkClassifier.classify(child.path, isDirectory = true, isEmptyDir = true, topLevel = depth == 1, root = w.root)
                        ?.let { w.out += JunkItem(child.path, 0, it) }
                } else {
                    walkChildren(child, depth + 1, w)
                }
            } else {
                if (child.lastModified() !in w.dates) continue
                JunkClassifier.classify(child.path, isDirectory = false, isEmptyDir = false, root = w.root)
                    ?.let { w.out += JunkItem(child.path, child.length(), it) }
            }
        }
    }

    private companion object {
        const val MIN_AGE_MS = 3_600_000L
    }
}
