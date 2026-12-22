package app.mcleaner.core.apk

import app.mcleaner.core.policy.BoostPolicy
import app.mcleaner.core.policy.PackageNames

/** Why «Удалить» is not offered for an app; the first that applies wins. */
enum class UninstallBlock { SELF, SHIZUKU, ROOT_MANAGER, GMC, CAR, GOOGLE, SYSTEM, PROTECTED }

/** [block] null = may be uninstalled; [whitelisted] = ask with an extra warning first. */
data class UninstallVerdict(val block: UninstallBlock?, val whitelisted: Boolean) {
    val allowed: Boolean get() = block == null
}

object UninstallPolicy {
    /** GMC: the steering-wheel buttons depend on it. */
    const val GMC = "com.logstas.myregion"

    /**
     * Only apps the user installed. [isSystem] covers updated system apps too (their update can only be rolled
     * back, not removed). [protected]: accessibility services, notification listeners, live wallpaper, launchers,
     * keyboard — the car loses a function without them; null = not known yet, and then nothing is offered.
     */
    fun verdict(
        packageName: String,
        isSystem: Boolean,
        selfPackage: String,
        protected: Set<String>?,
        whitelist: Set<String>,
    ): UninstallVerdict {
        val block = when {
            packageName == selfPackage -> UninstallBlock.SELF
            packageName == BoostPolicy.SHIZUKU_PACKAGE -> UninstallBlock.SHIZUKU
            BoostPolicy.isAccessApp(packageName) -> UninstallBlock.ROOT_MANAGER
            packageName == GMC -> UninstallBlock.GMC
            BoostPolicy.isCarSystem(packageName) -> UninstallBlock.CAR
            packageName in BoostPolicy.GOOGLE_PACKAGES -> UninstallBlock.GOOGLE
            isSystem -> UninstallBlock.SYSTEM
            protected == null || packageName in protected -> UninstallBlock.PROTECTED
            else -> null
        }
        return UninstallVerdict(block, packageName in whitelist)
    }

    /**
     * «Установить» from a saved file: only what «Удалить» could have removed — never over a car app, GMC, MCleaner,
     * Shizuku, Google, an installed system app ([installedIsSystem]) or a protected app (a foreign build would break
     * the car or MCleaner itself), and never when the file's package could not be read or protection is unknown.
     */
    fun mayReinstall(packageName: String?, selfPackage: String, installedIsSystem: Boolean, protected: Set<String>?): Boolean {
        if (packageName == null || !PackageNames.isValid(packageName)) return false
        return verdict(packageName, installedIsSystem, selfPackage, protected, emptySet()).allowed
    }
}

/**
 * File names in `MCleaner/apk`: `<label>-<versionName>.apk`. An app split into several APKs (base + config splits)
 * is saved as one `.apks` — a zip of `base.apk` and the `split_*.apk` files, the format SAI (Split APKs Installer)
 * and MCleaner's own «Установить» read: one file to copy and keep, where loose splits would be easy to lose and
 * the system installer can open none of them anyway.
 */
object ApkNames {
    const val APK = ".apk"
    const val BUNDLE = ".apks"

    // UTF-8 bytes: the file system limit is 255 bytes per name, and «.part» is added while writing.
    private const val MAX_LABEL = 120
    private const val MAX_VERSION = 40
    private const val MAX_PACKAGE = 80

    // Characters FAT/exFAT and shells trip over, plus control characters.
    private val forbidden = Regex("[\\\\/:*?\"<>|\\x00-\\x1f\\x7f]")
    private val spaces = Regex(" {2,}")

    fun fileName(label: String, versionName: String?, versionCode: Long, packageName: String, bundle: Boolean): String {
        val name = clean(label, MAX_LABEL).ifEmpty { clean(packageName, MAX_LABEL) }.ifEmpty { "app" }
        val version = clean(versionName.orEmpty(), MAX_VERSION).ifEmpty { versionCode.toString() }
        return "$name-$version${if (bundle) BUNDLE else APK}"
    }

    /** Another app already has a file of this name: keep both, telling them apart by package. */
    fun withPackage(fileName: String, packageName: String): String {
        val ext = if (fileName.endsWith(BUNDLE)) BUNDLE else APK
        return fileName.removeSuffix(ext) + "-" + clean(packageName, MAX_PACKAGE) + ext
    }

    /** The name of one APK inside a `.apks` bundle: the file's own name (`base.apk`, `split_config.xx.apk`). */
    fun bundleEntry(path: String): String = path.substringAfterLast('/')

    private fun clean(text: String, maxBytes: Int): String =
        cut(text.replace(forbidden, "_").replace(spaces, " ").trim().trimStart('.').trim(), maxBytes).trim()

    /** At most [maxBytes] in UTF-8, whole characters only (a surrogate pair is never split). */
    private fun cut(text: String, maxBytes: Int): String {
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (bytes + n > maxBytes) break
            bytes += n
            i += Character.charCount(cp)
        }
        return text.substring(0, i)
    }
}

/** A file in `MCleaner/apk`. [version] is a guess from the name. */
data class SavedApk(val name: String, val bytes: Long, val modifiedMs: Long, val bundle: Boolean, val version: String?)

object SavedApks {
    /** A directory entry as listed: name, size, time of the last change. */
    data class Entry(val name: String, val bytes: Long, val modifiedMs: Long, val isFile: Boolean)

    /** Saved APKs, newest first; half-written `.part` files, hidden files and folders are left out. */
    fun list(entries: List<Entry>): List<SavedApk> =
        entries.filter { it.isFile && isSafeName(it.name) }
            .sortedWith(compareByDescending<Entry> { it.modifiedMs }.thenBy { it.name })
            .map { SavedApk(it.name, it.bytes, it.modifiedMs, it.name.endsWith(ApkNames.BUNDLE), versionFromName(it.name)) }

    /** `Name-1.2.3.apk` → `1.2.3`; the version is the last `-`-separated part that starts with a digit. */
    fun versionFromName(name: String): String? {
        val stem = name.removeSuffix(ApkNames.BUNDLE).removeSuffix(ApkNames.APK)
        val parts = stem.split('-')
        if (parts.size < 2) return null
        return parts.drop(1).lastOrNull { it.firstOrNull()?.isDigit() == true }
    }

    /** A plain `.apk`/`.apks` name right in the folder: what «Удалить» may ever touch. */
    fun isSafeName(name: String): Boolean =
        name.isNotEmpty() && '/' !in name && '\\' !in name && !name.startsWith('.') &&
            (name.endsWith(ApkNames.APK) || name.endsWith(ApkNames.BUNDLE))
}

/** What `pm uninstall` / `pm install*` print. */
object PmOutput {
    private val bracket = Regex("Failure \\[([^\\]]+)\\]")
    private val session = Regex("\\[(\\d+)\\]")

    /** Exit code alone is not enough: some builds print «Failure [...]» and still exit 0. */
    fun succeeded(code: Int, out: String): Boolean =
        code == 0 && out.lineSequence().any { it.trim() == "Success" || it.trim().startsWith("Success:") } && "Failure" !in out

    /** The reason to show and log: the code in `Failure [CODE]`, else the first non-empty line. */
    fun failure(out: String): String? =
        bracket.find(out)?.groupValues?.get(1) ?: out.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }

    /** `Success: created install session [1234]` → 1234. */
    fun sessionId(out: String): Int? =
        if (!out.trim().startsWith("Success")) null else session.find(out)?.groupValues?.get(1)?.toIntOrNull()
}

/** `pm` commands for the shell (uid 2000); every path and name is quoted. */
object PmCommands {
    private val plainApk = Regex("^[A-Za-z0-9_][A-Za-z0-9_.\\-]*\\.apk$")

    /**
     * Plain `pm uninstall`, not `--user 0`: «Удалить» is offered only for apps the user installed, and for those
     * Android 9 then removes the APK and the data for every user. With `--user N` the APK stays on disk while any
     * other user (the unit may run the driver as user 10, not 0) still has the app — nothing would be freed, and the
     * app could even stay on screen when N is not the user in front.
     */
    fun uninstall(packageName: String): String = "pm uninstall ${app.mcleaner.privileged.shellQuote(packageName)}"

    /**
     * `pm install-write <path>` makes system_server open the file itself, and it may not open shared storage: each APK
     * is copied by the shell into this folder first (as the self-update does with /data/local/tmp).
     */
    private const val STAGING = "/data/local/tmp/mcleaner-apk"

    fun staged(name: String): String = "$STAGING/$name"

    fun stage(src: String, name: String): String {
        val dst = app.mcleaner.privileged.shellQuote(staged(name))
        return "mkdir -p $STAGING && cp ${app.mcleaner.privileged.shellQuote(src)} $dst && chmod 644 $dst"
    }

    fun sha256(path: String): String = "sha256sum ${app.mcleaner.privileged.shellQuote(path)}"

    fun clearStaged(): String = "rm -r -f $STAGING"

    fun installCreate(totalBytes: Long): String = "pm install-create -r -S $totalBytes"

    fun installWrite(session: Int, bytes: Long, name: String, path: String): String =
        "pm install-write -S $bytes $session ${app.mcleaner.privileged.shellQuote(name)} ${app.mcleaner.privileged.shellQuote(path)}"

    fun installCommit(session: Int): String = "pm install-commit $session"

    fun installAbandon(session: Int): String = "pm install-abandon $session"

    /** A bundle entry that may be unpacked: `base.apk`, `split_config.xx.apk` — no folders, no `..`. */
    fun isPlainApkName(name: String): Boolean = plainApk.matches(name)
}
