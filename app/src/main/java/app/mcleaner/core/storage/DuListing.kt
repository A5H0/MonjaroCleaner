package app.mcleaner.core.storage

import app.mcleaner.privileged.shellQuote

/** A folder or a file directly inside the folder being looked at. */
data class StorageEntry(val name: String, val bytes: Long, val isDir: Boolean)

/** What one folder holds, for «Место» → «Папки». Folders and files are largest first. */
data class FolderListing(
    val path: String,
    /** The whole folder; null when du did not get to the end. */
    val totalBytes: Long?,
    val folders: List<StorageEntry>,
    /** At most [DuListing.FILES_SHOWN], the largest. */
    val files: List<StorageEntry>,
    /** Every file directly in the folder, shown or not. */
    val fileCount: Int,
    /** Folders the count could not read (permission denied and other errors). */
    val unreadable: Int,
    val complete: Boolean,
    /** Counted by `du` through Shizuku; false when MCleaner read the files itself. */
    val viaShell: Boolean = true,
)

/** `du -k -d 1` of one folder plus its largest files, run as one shell command, and its output read back. */
object DuListing {
    /** Files of the folder shown in the list; the rest are only counted. */
    const val FILES_SHOWN = 100

    /** Subfolders read back: keeps the output far below the shell's output limit even in odd folders. */
    const val FOLDERS_MAX = 1000

    const val FILES_MARK = "##MC_FILES##"
    const val COUNT_MARK = "##MC_COUNT## "

    private val duLine = Regex("""^(\d+)\t(.+)$""")
    private val statLine = Regex("""^(\d+) (.+)$""")

    private fun normalize(dir: String): String = if (dir.length > 1) dir.trimEnd('/') else dir

    /**
     * Sizes of the subfolders (du counts blocks, KB), then the file count and the largest files (stat: bytes).
     * Runs inside the folder, so paths come back short («./name») and the output stays far below the shell's
     * limit. du goes through `head` only, never `sort` (which waits for all input): when the count times out, the
     * subfolders finished so far have already reached the app. du's errors go to the same stream to be counted.
     */
    fun command(dir: String): String {
        val q = shellQuote(normalize(dir))
        return "cd $q || exit 1; du -k -d 1 . 2>&1 | head -n $FOLDERS_MAX; " +
            "echo '$FILES_MARK'; " +
            "echo \"$COUNT_MARK\$(find . -mindepth 1 -maxdepth 1 -type f 2>/dev/null | wc -l)\"; " +
            "find . -mindepth 1 -maxdepth 1 -type f -exec stat -c '%s %n' {} + 2>/dev/null | sort -rn | head -n $FILES_SHOWN"
    }

    /** The command got as far as listing files: the shell ran it (whatever du itself reported). */
    fun ran(out: String): Boolean = out.lineSequence().any { it.trimEnd('\r') == FILES_MARK }

    /** The name of [path] («./name», as du and find print it inside the folder); null for anything else. */
    private fun childName(path: String): String? {
        if (!path.startsWith("./")) return null
        val name = path.substring(2)
        return name.takeIf { it.isNotEmpty() && '/' !in it }
    }

    /** [code] is the shell's exit code: 124 timed out, 125 output too long (then the listing is partial). */
    fun parse(out: String, dir: String, code: Int): FolderListing {
        val d = normalize(dir)
        var total: Long? = null
        var unreadable = 0
        var fileCount = 0
        var inFiles = false
        val folders = ArrayList<StorageEntry>()
        val files = ArrayList<StorageEntry>()
        for (raw in out.lineSequence()) {
            val line = raw.trimEnd('\r')
            if (line == FILES_MARK) {
                inFiles = true
                continue
            }
            if (!inFiles) {
                if (line.startsWith("du:")) {
                    unreadable++
                    continue
                }
                val m = duLine.find(line) ?: continue
                val bytes = m.groupValues[1].toLongOrNull()?.times(1024) ?: continue
                val path = m.groupValues[2]
                if (path == ".") {
                    total = bytes
                } else {
                    childName(path)?.let { folders += StorageEntry(it, bytes, isDir = true) }
                }
            } else {
                if (line.startsWith(COUNT_MARK)) {
                    fileCount = line.removePrefix(COUNT_MARK).trim().toIntOrNull() ?: 0
                    continue
                }
                val m = statLine.find(line) ?: continue
                val bytes = m.groupValues[1].toLongOrNull() ?: continue
                childName(m.groupValues[2])?.let { files += StorageEntry(it, bytes, isDir = false) }
            }
        }
        val finished = code != 124 && code != 125 && inFiles && total != null
        return FolderListing(
            path = d,
            // du prints the total last, once every subfolder is counted: valid even if listing files timed out.
            totalBytes = total,
            folders = largestFirst(folders),
            files = largestFirst(files).take(FILES_SHOWN),
            fileCount = maxOf(fileCount, files.size),
            unreadable = unreadable,
            complete = finished,
        )
    }

    internal fun largestFirst(entries: List<StorageEntry>): List<StorageEntry> =
        entries.sortedWith(compareByDescending<StorageEntry> { it.bytes }.thenBy { it.name })
}
