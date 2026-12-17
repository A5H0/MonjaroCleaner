package app.mcleaner.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import app.mcleaner.core.apk.ApkNames
import app.mcleaner.core.apk.PmCommands
import app.mcleaner.core.apk.PmOutput
import app.mcleaner.core.apk.SavedApk
import app.mcleaner.core.apk.SavedApks
import app.mcleaner.core.apk.UninstallPolicy
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.log.L
import app.mcleaner.core.update.ShellSha
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Outcome of an APK operation: [detail] is the file name or package on success, the reason (for the user and the journal) otherwise. */
data class ApkOutcome(val ok: Boolean, val detail: String)

/**
 * `/sdcard/MCleaner/apk`: copies of installed apps («Сохранить APK») and what can be done with them. Files are read and
 * written by MCleaner itself, which needs all-files access ([MCleanerFolder.available]); an APK the app cannot read
 * (some firmware locks `/system` folders) is first copied by the shell into a hidden staging folder.
 */
class ApkStore(private val context: Context, private val privileged: Privileged, private val folder: MCleanerFolder) {
    private val pm: PackageManager = context.packageManager
    val dir: File get() = File(Environment.getExternalStorageDirectory(), "MCleaner/apk")

    /** Shell copies of APKs MCleaner cannot read itself (saving). */
    private val staging: File get() = File(dir, ".staging")

    /** Where a checked APK is handed to the shell (installing): the shell cannot read MCleaner's private files. */
    private val handover: File get() = File(dir, ".handover")

    /** Private copies of the APKs being installed: checked here, where no other app can change them. */
    private val checked: File get() = File(context.filesDir, "apk-install")

    /** Saving, deleting and installing one at a time: «Удалить все» must not race a save in progress. */
    private val lock = Mutex()

    /** Null without storage access. Leftovers of an interrupted save or install are removed when nothing runs. */
    suspend fun list(): List<SavedApk>? = withContext(Dispatchers.IO) {
        if (!folder.available) return@withContext null
        if (lock.tryLock()) {
            try {
                tidy()
            } finally {
                lock.unlock()
            }
        }
        SavedApks.list(dir.listFiles().orEmpty().map { SavedApks.Entry(it.name, it.length(), it.lastModified(), it.isFile) })
    }

    /** Only under [lock]: half-written `.part` files (a power cut, a killed process) and the work folders. */
    private fun tidy() {
        dir.listFiles { f -> f.isFile && f.name.endsWith(PART) }.orEmpty().forEach { it.delete() }
        staging.deleteRecursively()
        handover.deleteRecursively()
        checked.deleteRecursively()
    }

    /** Version and package of a saved file, when they can be read (null for an unreadable file). */
    fun describe(apk: SavedApk): Pair<String?, String?>? {
        val f = File(dir, apk.name)
        if (apk.bundle) return bundlePackage(f)?.let { apk.version to it }
        val info = runCatching { pm.getPackageArchiveInfo(f.path, 0) }.getOrNull() ?: return null
        return info.versionName to info.packageName
    }

    /** Copies [packageName]'s APK (plus splits, as one `.apks`) into the folder; [ApkOutcome.detail] = the file name. */
    suspend fun save(packageName: String, label: String): ApkOutcome = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!folder.available) return@withContext ApkOutcome(false, noAccess())
            val pi = runCatching { pm.getPackageInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS) }.getOrNull()
                ?: return@withContext ApkOutcome(false, tr("приложение не найдено", "app not found"))
            val ai = pi.applicationInfo ?: return@withContext ApkOutcome(false, "no application info")
            val sources = listOfNotNull(ai.sourceDir) + ai.splitSourceDirs.orEmpty().toList()
            if (sources.isEmpty()) return@withContext ApkOutcome(false, "no APK path")
            val bundle = sources.size > 1
            @Suppress("DEPRECATION")
            val version = if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
            var name = ApkNames.fileName(label, pi.versionName, version, packageName, bundle)
            dir.mkdirs()
            if (!dir.isDirectory) return@withContext ApkOutcome(false, noAccess())
            tidy()
            // Same name, other app (two «Карты» of one version): keep both. A bundle carries its package in the zip comment.
            val existing = File(dir, name)
            if (existing.exists() && archivePackage(existing) != packageName) name = ApkNames.withPackage(name, packageName)
            val total = sources.sumOf { File(it).length() }
            if (dir.usableSpace < total + FREE_MARGIN) return@withContext ApkOutcome(false, tr("мало свободного места", "not enough free space"))
            val target = File(dir, name)
            val part = File(dir, name + PART)
            try {
                val readable = sources.mapIndexed { i, src ->
                    readableCopy(src, i) ?: return@withContext ApkOutcome(false, tr("нет доступа к $src", "cannot read $src"))
                }
                part.delete()
                FileOutputStream(part).use { fos ->
                    if (bundle) {
                        val zip = ZipOutputStream(fos.buffered())
                        // APKs are already compressed: STORED would need CRCs up front, DEFLATED at level 0 is as fast.
                        zip.setLevel(0)
                        // Read back by «Сохранить APK» (same-name check) and the saved list: whose bundle this is.
                        zip.setComment(packageName)
                        sources.zip(readable).forEach { (src, file) ->
                            zip.putNextEntry(ZipEntry(ApkNames.bundleEntry(src)))
                            file.inputStream().use { it.copyTo(zip, BUFFER) }
                            zip.closeEntry()
                        }
                        zip.finish()
                        zip.flush()
                        // «Сначала сохранить APK» uninstalls right after: the copy must be on disk, not in the page cache.
                        fos.fd.sync()
                        zip.close() // frees the Deflater; closing fos again in `use` is harmless
                    } else {
                        readable[0].inputStream().use { it.copyTo(fos, BUFFER) }
                        fos.fd.sync()
                    }
                }
                val complete = if (bundle) part.length() >= total else part.length() == readable[0].length()
                if (!complete || !part.renameTo(target)) {
                    part.delete()
                    return@withContext ApkOutcome(false, tr("не удалось записать $name", "could not write $name"))
                }
                ApkOutcome(true, name)
            } catch (e: CancellationException) {
                part.delete()
                throw e
            } catch (e: Exception) {
                L.w("Apk", "save $packageName failed", e)
                part.delete()
                ApkOutcome(false, e.message ?: e.javaClass.simpleName)
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /** [src] itself when MCleaner can read it; otherwise a shell copy in the staging folder (Shizuku only). */
    private suspend fun readableCopy(src: String, index: Int): File? {
        val f = File(src)
        if (f.canRead() && runCatching { f.inputStream().use { it.read() } }.isSuccess) return f
        if (!privileged.isAvailable) return null
        staging.mkdirs()
        val copy = File(staging, "$index.apk")
        val r = privileged.execLong("cp ${shellQuote(src)} ${shellQuote(copy.path)}", COPY_TIMEOUT_MS)
        return copy.takeIf { r.ok && it.canRead() && it.length() > 0 }
    }

    /** The package a saved file is for: from the APK itself, or from the comment MCleaner writes into a `.apks`. */
    private fun archivePackage(f: File): String? =
        if (f.name.endsWith(ApkNames.BUNDLE)) bundlePackage(f) else runCatching { pm.getPackageArchiveInfo(f.path, 0)?.packageName }.getOrNull()

    private fun bundlePackage(f: File): String? = runCatching { ZipFile(f).use { it.comment } }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    /** Deletes one saved file; only plain `.apk`/`.apks` names right in the folder. */
    suspend fun delete(name: String): Boolean = deleteNames(listOf(name)).first == 1

    /** «Удалить все»: exactly the files the user confirmed (one saved meanwhile stays); returns deleted and failed counts. */
    suspend fun deleteNames(names: List<String>): Pair<Int, Int> = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!folder.available) return@withContext 0 to names.size
            val deleted = names.count { name -> SavedApks.isSafeName(name) && File(dir, name).let { it.isFile && it.delete() } }
            deleted to names.size - deleted
        }
    }

    /**
     * «Установить» (Shizuku only): one install session (create, write each APK, commit) for a plain APK and a `.apks`
     * alike; `-r` keeps the data of an installed copy, and Android refuses a downgrade, as it should. The APKs are
     * copied into MCleaner's private folder first and checked there (package, SHA-256); the shell then copies them
     * into /data/local/tmp, where system_server may open them, and the hash the shell sees must match — so the
     * world-writable file on shared storage cannot be swapped between the check and the install.
     * [installedIsSystem] and [protected]: see [UninstallPolicy.mayReinstall].
     */
    suspend fun install(name: String, installedIsSystem: (String) -> Boolean, protected: Set<String>?): ApkOutcome = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!privileged.isAvailable) return@withContext ApkOutcome(false, tr("нужен полный режим (Shizuku)", "needs full mode (Shizuku)"))
            if (!SavedApks.isSafeName(name)) return@withContext ApkOutcome(false, tr("недопустимое имя файла", "invalid file name"))
            if (!folder.available) return@withContext ApkOutcome(false, noAccess())
            val file = File(dir, name)
            if (!file.isFile) return@withContext ApkOutcome(false, tr("файл не найден", "file not found"))
            tidy()
            var session: Int? = null
            var committed = false
            try {
                val parts = (if (name.endsWith(ApkNames.BUNDLE)) unpack(file) else copyChecked(file))
                    ?: return@withContext ApkOutcome(false, tr("набор APK в незнакомом формате (нужны base.apk и split_*.apk в корне архива)", "unsupported APK bundle layout (needs base.apk and split_*.apk at the top of the archive)"))
                val base = parts.firstOrNull { it.file.name == "base.apk" }
                    ?: return@withContext ApkOutcome(false, tr("в наборе нет base.apk", "no base.apk in the bundle"))
                val pkg = runCatching { pm.getPackageArchiveInfo(base.file.path, 0)?.packageName }.getOrNull()
                if (!UninstallPolicy.mayReinstall(pkg, context.packageName, pkg != null && installedIsSystem(pkg), protected)) {
                    return@withContext ApkOutcome(false, tr("это приложение так ставить нельзя (${pkg ?: "файл не читается"})", "this app may not be installed this way (${pkg ?: "unreadable file"})"))
                }
                privileged.exec(PmCommands.clearStaged())
                handover.mkdirs()
                for (p in parts) {
                    val hand = File(handover, p.file.name)
                    p.file.copyTo(hand, overwrite = true)
                    val staged = privileged.execLong(PmCommands.stage(hand.path, p.file.name), COPY_TIMEOUT_MS)
                    hand.delete()
                    if (!staged.ok) return@withContext ApkOutcome(false, tr("не удалось подготовить файл: ${staged.out.take(200)}", "could not prepare the file: ${staged.out.take(200)}"))
                    val sum = privileged.execLong(PmCommands.sha256(PmCommands.staged(p.file.name)), COPY_TIMEOUT_MS)
                    val seen = ShellSha.parse(sum.out)
                        ?: return@withContext ApkOutcome(false, tr("не удалось проверить файл: ${sum.out.take(200)}", "could not check the file: ${sum.out.take(200)}"))
                    if (seen != p.sha256) return@withContext ApkOutcome(false, tr("файл изменился при подготовке — установка отменена", "the file changed while preparing — installation cancelled"))
                    // The staged copy is what gets installed: the private one is no longer needed (frees space).
                    p.file.delete()
                }
                val created = privileged.exec(PmCommands.installCreate(parts.sumOf { it.bytes }))
                val id = PmOutput.sessionId(created.out) ?: return@withContext ApkOutcome(false, PmOutput.failure(created.out) ?: "install-create failed")
                session = id
                for (p in parts) {
                    val w = privileged.execLong(PmCommands.installWrite(id, p.bytes, p.file.name, PmCommands.staged(p.file.name)), INSTALL_TIMEOUT_MS)
                    if (!PmOutput.succeeded(w.code, w.out)) return@withContext ApkOutcome(false, PmOutput.failure(w.out) ?: "install-write failed")
                }
                val c = privileged.execLong(PmCommands.installCommit(id), INSTALL_TIMEOUT_MS)
                committed = true
                if (PmOutput.succeeded(c.code, c.out)) ApkOutcome(true, pkg!!) else ApkOutcome(false, PmOutput.failure(c.out) ?: "install-commit failed")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Apk", "install $name failed", e)
                ApkOutcome(false, e.message ?: e.javaClass.simpleName)
            } finally {
                withContext(NonCancellable) {
                    session?.takeIf { !committed }?.let { privileged.exec(PmCommands.installAbandon(it)) }
                    privileged.exec(PmCommands.clearStaged())
                }
                handover.deleteRecursively()
                checked.deleteRecursively()
            }
        }
    }

    /** An APK copied into [checked], with the SHA-256 of exactly the bytes written. */
    private class Checked(val file: File, val sha256: String, val bytes: Long)

    private fun copyChecked(apk: File): List<Checked> = listOf(apk.inputStream().use { write(it, "base.apk") })

    /** The bundle's APKs, in [checked]; null when it holds none or a name that is not a plain `*.apk`. */
    private fun unpack(bundle: File): List<Checked>? {
        val out = mutableListOf<Checked>()
        ZipFile(bundle).use { zip ->
            for (entry in zip.entries()) {
                if (entry.isDirectory) continue
                // SAI bundles may carry an icon or a manifest json next to the APKs: skip anything else.
                if (!entry.name.endsWith(ApkNames.APK)) continue
                if (!PmCommands.isPlainApkName(entry.name)) return null
                out += zip.getInputStream(entry).use { write(it, entry.name) }
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun write(input: InputStream, name: String): Checked {
        checked.mkdirs()
        val f = File(checked, name)
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER)
        f.outputStream().use { out ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                out.write(buf, 0, n)
            }
        }
        return Checked(f, md.digest().joinToString("") { "%02x".format(it) }, f.length())
    }

    private fun noAccess() = tr("нет доступа к памяти — выдайте MCleaner доступ ко всем файлам", "no storage access — grant MCleaner all-files access")

    private companion object {
        const val PART = ".part"
        const val BUFFER = 256 * 1024
        const val FREE_MARGIN = 50L * 1024 * 1024
        const val COPY_TIMEOUT_MS = 300_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
