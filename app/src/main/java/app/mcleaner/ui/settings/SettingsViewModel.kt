package app.mcleaner.ui.settings

import app.mcleaner.core.access.RootState
import app.mcleaner.core.access.ShizukuRemoval
import app.mcleaner.core.i18n.tr
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.mcleaner.AppContainer
import app.mcleaner.BuildConfig
import app.mcleaner.core.policy.InstalledApp
import app.mcleaner.core.policy.WhitelistEntry
import app.mcleaner.core.policy.WhitelistModel
import app.mcleaner.core.junk.AutoCleanFrequency
import app.mcleaner.data.Settings
import app.mcleaner.ui.common.FoldState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import app.mcleaner.core.update.BackupData
import app.mcleaner.core.update.SettingsBackup

/** The submenus of «Настройки». [BACKGROUND], [BOOST] and [CLEAN] are inside [AUTOMATION]. The names are saved. */
enum class SettingsBlock { ACCESS, PERMISSIONS, APPEARANCE, AUTOMATION, BACKGROUND, BOOST, CLEAN, WHITELIST, FROZEN, TRANSFER }

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<Settings?> = c.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val access = c.access.state
    val version: String = BuildConfig.VERSION_NAME

    /** All folded at first, except a full mode that does not work yet: that is what the user comes here for. */
    val folds = FoldState.of(c.appContext, "settings_screen", SettingsBlock.entries) { it == SettingsBlock.ACCESS && !c.access.state.value.ready }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** An unfreeze is running: the buttons are off, so a double tap does not unfreeze (and open) twice. */
    private val _unfreezing = MutableStateFlow(false)
    val unfreezing: StateFlow<Boolean> = _unfreezing.asStateFlow()


    private val installed = MutableStateFlow<List<InstalledApp>>(emptyList())
    val selfPackage: String = c.appContext.packageName

    val whitelistEntries: StateFlow<List<WhitelistEntry>> =
        combine(c.settings.settings, installed) { s, apps -> WhitelistModel.entries(s.whitelist, apps) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Frozen apps with their names (name = package when the app is no longer installed). */
    val frozenEntries: StateFlow<List<Pair<String, String>>> =
        combine(c.settings.settings, installed) { s, apps ->
            s.frozen.sorted().map { pkg -> pkg to (apps.firstOrNull { it.packageName == pkg }?.label ?: pkg) }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Just unfrozen (package, name): the screen offers «Открыть» for it. */
    private val _unfrozen = MutableStateFlow<Pair<String, String>?>(null)
    val unfrozen: StateFlow<Pair<String, String>?> = _unfrozen.asStateFlow()

    /** [open]: «Разморозить и открыть» — start the app right after enabling it. */
    fun unfreeze(pkg: String, label: String, open: Boolean) {
        if (_unfreezing.value) return
        _unfreezing.value = true
        viewModelScope.launch {
            val ok = try { c.freezeManager.unfreeze(pkg) } finally { _unfreezing.value = false }
            app.mcleaner.core.log.L.i("Freeze", "unfreeze $pkg: $ok, open $open")
            when {
                !ok -> _message.value = tr("$label: не удалось разморозить", "$label: could not unfreeze")
                open -> openApp(pkg, label)
                else -> _unfrozen.value = pkg to label
            }
        }
    }

    fun openApp(pkg: String, label: String) {
        if (!app.mcleaner.ui.common.SystemScreens.openApp(c.appContext, pkg)) {
            _message.value = tr("$label включено, но у него нет экрана для открытия", "$label is enabled but has no screen to open")
        }
    }

    fun consumeUnfrozen() {
        _unfrozen.value = null
    }

    /** The unit has been on a while, the user opened MCleaner, and no start signal reached it this boot. */
    val missedStart: Boolean = c.startup.let { st ->
        app.mcleaner.core.policy.StartupGate.missedStart(st.bootCount(), st.lastStartedBoot, android.os.SystemClock.elapsedRealtime(), keepRunning = true)
    }

    init {
        loadInstalled()
    }

    fun loadInstalled() {
        viewModelScope.launch { installed.value = c.apps.installedApps() }
    }

    fun candidates(query: String): List<InstalledApp> =
        WhitelistModel.candidates(settings.value?.whitelist.orEmpty(), installed.value, query, selfPackage)

    fun setWhitelisted(pkg: String, on: Boolean) {
        viewModelScope.launch { c.settings.setWhitelisted(pkg, on) }
    }

    fun resetWhitelist() {
        viewModelScope.launch {
            c.settings.resetWhitelist()
            _message.value = tr("Белый список сброшен к стандартному", "Whitelist reset to default")
        }
    }

    fun refreshAccess() = c.access.refresh()

    val adbProblem: String? get() = c.adb.problem
    val adbConnecting: StateFlow<Boolean> = c.adb.busy

    fun connectAdb() = c.adb.connectByHand()

    fun checkAdb() {
        viewModelScope.launch {
            _message.value = if (c.adb.check()) tr("Подключение работает", "The connection works") else tr("ADB не ответил, подключаюсь заново", "ADB did not answer, connecting again")
        }
    }

    // --- own root -----------------------------------------------------------------------------

    val rootProblem: String? get() = c.root.problem

    /** Kept on only if it worked; not tied to this screen: the root manager's dialog covers it. */
    fun enableRoot() {
        c.appScope.launch {
            when (val r = c.root.connectByHand()) {
                RootState.READY -> c.settings.setRootEnabled(true)
                RootState.DENIED, RootState.FAILED -> c.startup.rootFailure = r.name
                else -> {} // turned off meanwhile
            }
        }
    }

    fun disableRoot() {
        c.appScope.launch {
            c.root.setEnabled(false)
            c.settings.setRootEnabled(false)
            c.startup.rootFailure = null
            c.startup.rootBoots.forget()
            c.settings.setRemoveShizuku(null)
            c.shizuku.refresh()
        }
    }

    /** Whether Shizuku may go; null: not checked yet. */
    private val _removal = MutableStateFlow<ShizukuRemoval.Verdict?>(null)
    val removal: StateFlow<ShizukuRemoval.Verdict?> = _removal.asStateFlow()
    private val _removing = MutableStateFlow(false)
    val removing: StateFlow<Boolean> = _removing.asStateFlow()

    fun checkRemoval() {
        viewModelScope.launch { _removal.value = c.shizukuRemover.verdict() }
    }

    /** «Удалять Shizuku автоматически». */
    fun setAutoRemoveShizuku(on: Boolean) {
        c.appScope.launch {
            c.settings.setRemoveShizuku(on)
            c.shizukuFarewell.ifAgreed()
        }
    }

    /** [despite]: apps using Shizuku that the user was told about. */
    fun removeShizuku(despite: List<String> = emptyList()) {
        if (_removing.value) return
        _removing.value = true
        c.appScope.launch {
            try {
                val gone = c.shizukuFarewell.byHand(despite)
                _message.value = if (gone) tr("Shizuku удалён", "Shizuku removed") else tr("Не удалось удалить Shizuku", "Could not remove Shizuku")
                _removal.value = c.shizukuRemover.verdict()
            } finally {
                _removing.value = false
            }
        }
    }

    fun requestPermission() = c.shizuku.requestPermission()

    fun setGentleTrim(on: Boolean) {
        viewModelScope.launch { c.settings.setGentleTrim(on) }
    }

    fun setKeepRunning(on: Boolean) {
        viewModelScope.launch {
            c.settings.setKeepRunning(on)
            c.syncBackgroundWork()
        }
    }

    fun setAutoBoost(on: Boolean) {
        viewModelScope.launch {
            c.settings.setAutoBoost(on)
            c.syncBackgroundWork()
        }
    }

    fun setAutoClean(frequency: AutoCleanFrequency) {
        viewModelScope.launch { c.setAutoClean(frequency) }
    }

    fun setAutoCleanSystemLogs(on: Boolean) {
        viewModelScope.launch { c.settings.setAutoCleanSystemLogs(on) }
    }

    fun setScheduleMinutes(minutes: Int) {
        viewModelScope.launch {
            c.settings.setScheduleMinutes(minutes)
            c.syncBackgroundWork()
        }
    }

    fun setLowMemoryAlert(on: Boolean) {
        viewModelScope.launch {
            c.settings.setLowMemoryAlert(on)
            c.syncBackgroundWork()
        }
    }

    fun setShizukuAutostart(on: Boolean) {
        viewModelScope.launch {
            c.settings.setShizukuAutostart(on)
            if (on) app.mcleaner.auto.ShizukuAutostartWorker.enqueue(c.appContext)
        }
    }

    private val _adbBusy = MutableStateFlow(false)
    val adbBusy: StateFlow<Boolean> = _adbBusy.asStateFlow()
    private val _adbResult = MutableStateFlow<app.mcleaner.core.adb.AdbStartResult?>(null)
    val adbResult: StateFlow<app.mcleaner.core.adb.AdbStartResult?> = _adbResult.asStateFlow()

    /** «Проверить ADB по сети» (probe) or «Запустить Shizuku сейчас» (start). */
    fun runAdb(start: Boolean) {
        if (_adbBusy.value) return
        _adbBusy.value = true
        _adbResult.value = null
        viewModelScope.launch {
            _adbResult.value = if (start) c.adbAutostart.startShizuku() else c.adbAutostart.probe()
            _adbBusy.value = false
            if (start) {
                kotlinx.coroutines.delay(2_000)
                c.shizuku.refresh()
            }
        }
    }

    fun setLowMemoryPercent(percent: Int) {
        viewModelScope.launch { c.settings.setLowMemoryPercent(percent) }
    }

    // --- export / import (a flash drive via the system file picker) ---------------------------

    /** Parsed file waiting for «Импортировать?» confirmation. */
    private val _pendingImport = MutableStateFlow<BackupData?>(null)
    val pendingImport: StateFlow<BackupData?> = _pendingImport.asStateFlow()

    /** Day (yyyyMMdd) of the copy waiting in [pendingImport]; null for a file import. */
    private val _pendingDay = MutableStateFlow<String?>(null)
    val pendingDay: StateFlow<String?> = _pendingDay.asStateFlow()

    /** Daily copies from /sdcard/MCleaner/backup, newest first; null = not loaded yet. */
    private val _copies = MutableStateFlow<List<Pair<String, BackupData>>?>(null)
    val copies: StateFlow<List<Pair<String, BackupData>>?> = _copies.asStateFlow()

    fun loadCopies() {
        viewModelScope.launch { _copies.value = c.folder.copies() }
    }

    fun restoreCopy(day: String) {
        val d = _copies.value?.firstOrNull { it.first == day }?.second ?: return
        _pendingDay.value = day
        _pendingImport.value = d
    }

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            val text = SettingsBackup.encode(c.backupSnapshot(c.settings.current()))
            val ok = withContext(Dispatchers.IO) {
                runCatching { c.appContext.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess
            }
            _message.value = if (ok) tr("Настройки сохранены в файл", "Settings saved to file") else tr("Не удалось записать файл", "Could not write the file")
        }
    }

    /** No system file picker on the head unit: save into /sdcard/MCleaner/export instead. */
    fun exportToFolder() {
        viewModelScope.launch {
            val text = SettingsBackup.encode(c.backupSnapshot(c.settings.current()))
            val path = withContext(Dispatchers.IO) { c.folder.writeExport(text) }
            _message.value = path?.let { tr("Сохранено: $it", "Saved: $it") } ?: tr("Нет доступа к памяти: включите полный режим", "No storage access: enable full mode")
        }
    }

    fun importFrom(uri: Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    c.appContext.contentResolver.openInputStream(uri)!!.use { input ->
                        // A settings file is a few KB; refuse anything over 1 MB instead of reading it whole.
                        // (InputStream.readNBytes is API 33+, the head unit runs Android 9.)
                        val maxBytes = 1 shl 20
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8 * 1024)
                        while (out.size() <= maxBytes) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                        if (out.size() > maxBytes) null else out.toByteArray().decodeToString()
                    }
                }.getOrNull()
            }
            val data = text?.let(SettingsBackup::decode)
            if (data == null) {
                _message.value = tr("Это не файл настроек MCleaner", "This is not an MCleaner settings file")
            } else {
                _pendingDay.value = null
                _pendingImport.value = data
            }
        }
    }

    fun confirmImport() {
        val data = _pendingImport.value ?: return
        val day = _pendingDay.value
        _pendingImport.value = null
        _pendingDay.value = null
        viewModelScope.launch {
            c.settings.applyImport(data)
            c.syncBackgroundWork()
            c.ui.applyBackup(data.language, data.theme)
            _message.value = day?.let { tr("Настройки восстановлены из копии от ${app.mcleaner.core.update.BackupCopies.label(it)}", "Settings restored from the copy of ${app.mcleaner.core.update.BackupCopies.label(it)}") }
                ?: tr("Настройки импортированы", "Settings imported")
        }
    }

    fun cancelImport() {
        _pendingImport.value = null
        _pendingDay.value = null
    }

    fun reportNoPicker() {
        _message.value = tr(
            "На магнитоле нет окна выбора файла. Скопируйте файл в /sdcard/MCleaner/settings.json и переустановите MCleaner или используйте ноутбук.",
            "The head unit has no file picker. Copy the file to /sdcard/MCleaner/settings.json and reinstall MCleaner, or use a laptop.",
        )
    }

    fun setStopGoogle(on: Boolean) {
        viewModelScope.launch { c.settings.setStopGoogle(on) }
    }

    fun unfreezeAll() {
        if (_unfreezing.value) return
        _unfreezing.value = true
        viewModelScope.launch {
            val frozen = c.settings.current().frozen
            val n = try { c.freezeManager.unfreezeAll(frozen) } finally { _unfreezing.value = false }
            _message.value = tr("Разморожено: $n из ${frozen.size}", "Unfrozen: $n of ${frozen.size}")
        }
    }

    fun consumeMessage() {
        _message.value = null
    }
}
