package app.mcleaner.domain

import app.mcleaner.core.storage.DuListing
import app.mcleaner.core.storage.FolderListing
import app.mcleaner.core.storage.LocalListing
import app.mcleaner.privileged.Privileged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * «Место» → «Папки»: sizes inside one folder of the shared storage. Through Shizuku `du` sees every folder;
 * without it (or when the shell could not run the command) MCleaner reads what its own file access allows.
 */
class StorageScanner(
    private val privileged: Privileged,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun list(dir: String): FolderListing = withContext(Dispatchers.IO) {
        if (privileged.isAvailable) {
            val r = privileged.execLong(DuListing.command(dir), SHELL_TIMEOUT_MS)
            // Timed out: keep what was counted (reading it all again ourselves would take as long).
            // Too much output, folder refused, Shizuku gone or no du: read the files ourselves.
            if (DuListing.ran(r.out) || r.code == 124) return@withContext DuListing.parse(r.out, dir, r.code)
        }
        LocalListing.list(File(dir), deadlineMs = now() + LOCAL_TIMEOUT_MS, now = now)
    }

    companion object {
        /** All of /sdcard on the car (thousands of files, slow flash) takes a while; past this the count is cut. */
        const val SHELL_TIMEOUT_MS = 180_000L
        const val LOCAL_TIMEOUT_MS = 60_000L
    }
}
