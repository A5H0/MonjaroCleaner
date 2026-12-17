package app.mcleaner.core.storage

import java.io.File

/**
 * «Папки» without Shizuku: MCleaner reads the folder itself, as far as its own file access lets it.
 * Folder sizes add up file lengths (not disk blocks, unlike du). Stops at [deadlineMs] by [now] and then reports
 * the listing as incomplete. Symbolic links are not followed.
 */
object LocalListing {
    fun list(dir: File, deadlineMs: Long, now: () -> Long): FolderListing {
        val children = dir.listFiles()
            ?: return FolderListing(dir.path, null, emptyList(), emptyList(), 0, unreadable = 1, complete = false, viaShell = false)
        var timedOut = false
        var unreadable = 0
        val folders = ArrayList<StorageEntry>()
        val files = ArrayList<StorageEntry>()
        for (f in children) {
            if (isLink(f)) continue
            if (f.isDirectory) {
                var size = 0L
                val stack = ArrayDeque<File>().apply { add(f) }
                while (stack.isNotEmpty()) {
                    if (now() > deadlineMs) {
                        timedOut = true
                        break
                    }
                    val inner = stack.removeLast().listFiles()
                    if (inner == null) {
                        unreadable++
                        continue
                    }
                    for (x in inner) {
                        if (isLink(x)) continue
                        if (x.isDirectory) stack.add(x) else size += x.length()
                    }
                }
                folders += StorageEntry(f.name, size, isDir = true)
            } else {
                files += StorageEntry(f.name, f.length(), isDir = false)
            }
        }
        val complete = !timedOut
        return FolderListing(
            path = dir.path,
            totalBytes = if (complete) folders.sumOf { it.bytes } + files.sumOf { it.bytes } else null,
            folders = DuListing.largestFirst(folders),
            files = DuListing.largestFirst(files).take(DuListing.FILES_SHOWN),
            fileCount = files.size,
            unreadable = unreadable,
            complete = complete,
            viaShell = false,
        )
    }

    private fun isLink(f: File): Boolean = runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)
}
