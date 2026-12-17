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
import app.mcleaner.privileged.Privileged
import app.mcleaner.privileged.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Outcome of an APK operation: [detail] is the file name on success, the reason (for the user and the journal) otherwise. */
data class ApkOutcome(val ok: Boolean, val detail: String)

/**
 * `/sdcard/MCleaner/apk`: copies of installed apps («Сохранить APK») and what can be done with them. Files are read and
 * written by MCleaner itself, which needs all-files access ([MCleanerFolder.available]); an APK the app cannot read
 * (some firmware locks `/system` folders) is first copied by the shell into a hidden staging folder.
 */
class ApkStore(private val context: Context, private val privileged: Privileged, private val folder: MCleanerFolder) {
    private val pm: PackageManager = context.packageManager
    val dir: File get() = File(Environment.getExternalStorageDirectory(), "MCleaner/apk")
    private val staging: File get() = File(dir, ".staging")
    private val unpacked: File get() = File(dir, ".install")

    /** Saving, deleting and installing one at a time: «Удалить все» must not race a save in progress. */
    private val lock = Mutex()

    /** Null without storage access. */
    suspend fun list(): List<SavedApk>? = withContext(Dispatchers.IO) {
        if (!folder.available) return@withContext null
        val files = dir.listFiles().orEmpty()
        SavedApks.list(files.map { SavedApks.Entry(it.name, it.length(), it.lastModified(), it.isFile) })
    }

    /** Version and package of a saved plain `.apk` (null for a bundle or an unreadable file). */
    fun describe(apk: SavedApk): Pair<String?, String?>? {
        if (apk.bundle) return null
        val info = runCatching { pm.getPackageArchiveInfo(File(dir, apk.name).path, 0) }.getOrNull() ?: return null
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
            // Same name, other app (two «Карты» of one version): keep both. A bundle is not opened to check: rare and big.
            val existing = File(dir, name)
            if (existing.exists() && !bundle && archivePackage(existing) != packageName) name = ApkNames.withPackage(name, packageName)
            val total = sources.sumOf { File(it).length() }
            if (dir.usableSpace < total + FREE_MARGIN) return@withContext ApkOutcome(false, tr("мало свободного места", "not enough free space"))
            try {
                val readable = sources.mapIndexed { i, src -> readableCopy(src, i) ?: return@withContext ApkOutcome(false, tr("нет доступа к $src", "cannot read $src")) }
                val target = File(dir, name)
                val part = File(dir, "$name.part")
                part.delete()
                if (bundle) {
                    ZipOutputStream(part.outputStream().buffered()).use { zip ->
                        // APKs are already compressed: STORED would need CRCs up front, DEFLATED at level 0 is as fast.
                        zip.setLevel(0)
                        sources.zip(readable).forEach { (src, file) ->
                            zip.putNextEntry(ZipEntry(ApkNames.bundleEntry(src)))
                            file.inputStream().use { it.copyTo(zip, BUFFER) }
                            zip.closeEntry()
                        }
                    }
                } else {
                    readable[0].inputStream().use { input -> part.outputStream().use { input.copyTo(it, BUFFER); it.fd.sync() } }
                }
                if (part.length() <= 0 || !part.renameTo(target)) {
                    part.delete()
                    return@withContext ApkOutcome(false, tr("не удалось записать $name", "could not write $name"))
                }
                ApkOutcome(true, name)
            } catch (e: Exception) {
                L.w("Apk", "save $packageName failed", e)
                File(dir, "$name.part").delete()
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

    private fun archivePackage(f: File): String? = runCatching { pm.getPackageArchiveInfo(f.path, 0)?.packageName }.getOrNull()

    /** Deletes one saved file; only plain `.apk`/`.apks` names right in the folder. */
    suspend fun delete(name: String): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!SavedApks.isSafeName(name) || !folder.available) return@withContext false
            val f = File(dir, name)
            f.isFile && f.delete()
        }
    }

    /** «Удалить все»: every saved APK; returns how many went and how many could not be deleted. */
    suspend fun deleteAll(): Pair<Int, Int> = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!folder.available) return@withContext 0 to 0
            val names = SavedApks.list(dir.listFiles().orEmpty().map { SavedApks.Entry(it.name, it.length(), it.lastModified(), it.isFile) }).map { it.name }
            val deleted = names.count { File(dir, it).delete() }
            deleted to names.size - deleted
        }
    }

    /**
     * «Установить» (Shizuku only): `pm install -r` for a plain APK; a `.apks` bundle is unpacked into a hidden folder
     * and installed as one session (create, write each APK, commit). `-r` keeps the data of an installed copy;
     * a downgrade is refused by Android, as it should be. Never over car apps, GMC, MCleaner or Shizuku.
     */
    suspend fun install(name: String): ApkOutcome = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!privileged.isAvailable) return@withContext ApkOutcome(false, tr("нужен полный режим (Shizuku)", "needs full mode (Shizuku)"))
            if (!SavedApks.isSafeName(name) || !folder.available) return@withContext ApkOutcome(false, noAccess())
            val file = File(dir, name)
            if (!file.isFile) return@withContext ApkOutcome(false, tr("файл не найден", "file not found"))
            val self = context.packageName
            if (!name.endsWith(ApkNames.BUNDLE)) {
                val pkg = archivePackage(file)
                if (!UninstallPolicy.mayReinstall(pkg, self)) return@withContext ApkOutcome(false, tr("это приложение так ставить нельзя (${pkg ?: "файл не читается"})", "this app may not be installed this way (${pkg ?: "unreadable file"})"))
                val r = privileged.execLong(PmCommands.install(file.path), INSTALL_TIMEOUT_MS)
                return@withContext if (PmOutput.succeeded(r.code, r.out)) ApkOutcome(true, pkg!!) else ApkOutcome(false, PmOutput.failure(r.out) ?: "exit ${r.code}")
            }
            try {
                val parts = unpack(file) ?: return@withContext ApkOutcome(false, tr("это не набор APK", "not an APK bundle"))
                val base = parts.firstOrNull { it.name == "base.apk" } ?: return@withContext ApkOutcome(false, tr("в наборе нет base.apk", "no base.apk in the bundle"))
                val pkg = archivePackage(base)
                if (!UninstallPolicy.mayReinstall(pkg, self)) return@withContext ApkOutcome(false, tr("это приложение так ставить нельзя (${pkg ?: "файл не читается"})", "this app may not be installed this way (${pkg ?: "unreadable file"})"))
                val created = privileged.exec(PmCommands.installCreate(parts.sumOf { it.length() }))
                val session = PmOutput.sessionId(created.out) ?: return@withContext ApkOutcome(false, PmOutput.failure(created.out) ?: "install-create failed")
                for (p in parts) {
                    val w = privileged.execLong(PmCommands.installWrite(session, p.length(), p.name, p.path), INSTALL_TIMEOUT_MS)
                    if (!PmOutput.succeeded(w.code, w.out)) {
                        privileged.exec(PmCommands.installAbandon(session))
                        return@withContext ApkOutcome(false, PmOutput.failure(w.out) ?: "install-write failed")
                    }
                }
                val c = privileged.execLong(PmCommands.installCommit(session), INSTALL_TIMEOUT_MS)
                if (PmOutput.succeeded(c.code, c.out)) ApkOutcome(true, pkg!!) else ApkOutcome(false, PmOutput.failure(c.out) ?: "install-commit failed")
            } catch (e: Exception) {
                L.w("Apk", "install $name failed", e)
                ApkOutcome(false, e.message ?: e.javaClass.simpleName)
            } finally {
                unpacked.deleteRecursively()
            }
        }
    }

    /** The bundle's APKs as files; null when it holds none or a name that is not a plain `*.apk`. */
    private fun unpack(bundle: File): List<File>? {
        unpacked.deleteRecursively()
        unpacked.mkdirs()
        val out = mutableListOf<File>()
        ZipFile(bundle).use { zip ->
            for (entry in zip.entries()) {
                if (entry.isDirectory) continue
                // SAI bundles may carry an icon or a manifest json next to the APKs: skip anything else.
                if (!entry.name.endsWith(ApkNames.APK)) continue
                if (!PmCommands.isPlainApkName(entry.name)) return null
                val f = File(unpacked, entry.name)
                zip.getInputStream(entry).use { input -> f.outputStream().use { input.copyTo(it, BUFFER) } }
                out += f
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun noAccess() = tr("нет доступа к памяти — выдайте MCleaner доступ ко всем файлам", "no storage access — grant MCleaner all-files access")

    private companion object {
        const val BUFFER = 256 * 1024
        const val FREE_MARGIN = 50L * 1024 * 1024
        const val COPY_TIMEOUT_MS = 300_000L
        const val INSTALL_TIMEOUT_MS = 300_000L
    }
}
