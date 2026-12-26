package app.mcleaner.ui.diagnostics

import app.mcleaner.core.cpu.RowKey
import app.mcleaner.core.i18n.tr
import app.mcleaner.core.model.AppInfo
import app.mcleaner.core.net.Traffic
import app.mcleaner.core.net.TrafficRow
import app.mcleaner.core.parse.ProcessNames
import app.mcleaner.core.policy.BoostPolicy

/** What «Остановить» looks like for a row of the CPU / traffic / crashes tabs. */
sealed interface StopButton {
    /** No button; [note] explains why when it matters. */
    data class Hidden(val note: String?) : StopButton

    data object NotRunning : StopButton

    /** In the whitelist: ask before stopping. */
    data object Confirm : StopButton

    data object Ready : StopButton
}

object DiagActions {
    /** GMC: stopping it turns off the steering-wheel buttons. */
    const val GMC = "com.logstas.myregion"

    /** In «Сейчас» a row exists only while the app uses the CPU; an idle app can still be running. */
    fun cpuRunning(inRows: Boolean, app: AppInfo?): Boolean = inRows || app?.isRunning == true

    fun stopButton(app: AppInfo?, running: Boolean, selfPackage: String, whitelist: Set<String>): StopButton = when {
        app == null -> StopButton.Hidden(null)
        app.packageName == GMC -> StopButton.Hidden(tr("Остановка отключает кнопки на руле", "Stopping it disables the steering-wheel buttons"))
        !BoostPolicy.canStopManually(app, selfPackage) -> StopButton.Hidden(null)
        !running -> StopButton.NotRunning
        app.packageName in whitelist -> StopButton.Confirm
        else -> StopButton.Ready
    }
}

object DiagLabels {
    /** Right-pane explanation for a traffic row that is not one app; null for a plain app. */
    fun trafficNote(row: TrafficRow): String? = when {
        row.uid == Traffic.UID_REMOVED -> tr("Трафик приложений, которые уже удалены.", "Traffic of apps that have been removed.")
        row.uid == Traffic.UID_TETHERING -> tr("Трафик устройств, которым магнитола раздаёт интернет.", "Traffic of devices the head unit shares its connection with.")
        row.shared && row.packages.isEmpty() -> tr("Это служба Android, а не приложение.", "This is an Android service, not an app.")
        row.shared -> tr(
            "Android считает трафик по номеру пользователя (UID). Эти приложения делят один номер, разделить их нельзя.",
            "Android counts traffic per user id (UID). These apps share one, so they cannot be split.",
        )
        else -> null
    }

    /** Fixed Android ids (android_filesystem_config.h) that show up in netstats. */
    private fun systemUidNames() = mapOf(
        0 to tr("ядро системы", "system core"),
        1001 to tr("телефония", "telephony"),
        1002 to "Bluetooth",
        1013 to tr("медиа", "media"),
        1020 to tr("поиск устройств в сети", "network device discovery"),
        1021 to "GPS",
        1041 to tr("звук", "audio"),
        1051 to "DNS",
        1052 to tr("DNS для раздачи", "tethering DNS"),
        2000 to tr("оболочка (ADB)", "shell (ADB)"),
    )

    fun row(key: RowKey, labelOf: (String) -> String?): String = when (key) {
        RowKey.Kernel -> tr("Ядро системы", "System kernel")
        RowKey.AndroidSystem -> tr("Система Android", "Android system")
        is RowKey.Proc -> ProcessNames.friendly(key.name) ?: key.name
        is RowKey.App -> labelOf(key.pkg) ?: key.pkg
    }

    fun traffic(row: TrafficRow, labelOf: (String) -> String?): String = when {
        row.uid == Traffic.UID_REMOVED -> tr("Удалённые приложения", "Removed apps")
        row.uid == Traffic.UID_TETHERING -> tr("Раздача интернета", "Tethering")
        // UID 1000 is where GMC and the ECARX apps run along with system_server.
        row.uid == 1000 -> tr("Система Android и приложения машины", "Android system and car apps")
        row.uid in 0 until 10000 -> systemUidNames()[row.uid]?.let { tr("Системная служба: $it", "System service: $it") }
            ?: tr("Системная служба (UID ${row.uid})", "System service (UID ${row.uid})")
        row.packages.isEmpty() -> "UID ${row.uid}"
        else -> {
            val first = labelOf(row.packages.first()) ?: row.packages.first()
            if (row.packages.size > 1) first + tr(" и ещё ${row.packages.size - 1}", " and ${row.packages.size - 1} more") else first
        }
    }
}
