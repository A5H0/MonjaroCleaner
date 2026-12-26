package app.mcleaner.ui.about

/**
 * Texts of the «this is a fork» card in About: (ru, en) pairs, Arabic is in ar.tsv.
 * The fork's own account is never shown here — only the original project is named.
 * A new feature of the fork = one more line in [FORK_ADDITIONS] (+ its Arabic in ar.tsv).
 */
object AboutText {
    val FORK_TITLE = "MCleaner fork" to "MCleaner fork"
    val FORK_INTRO =
        "Доработка MCleaner от разработчика harms-danil, ему большое спасибо за работу. Мы добавляем:" to
            "A fork of MCleaner by harms-danil, with many thanks for his work. It adds:"
    val FORK_ADDITIONS = listOf(
        "Арабский язык." to "Arabic language.",
        "Полный режим через ADB магнитолы, без установки Shizuku." to "Full mode over the head unit's ADB, without installing Shizuku.",
        "Поиск и удаление остатков удалённых приложений даже без полного режима; остатки приложений из белого списка показываются с пометкой и не отмечаются сами." to
            "Finding and removing leftovers of removed apps even without the full mode; leftovers of whitelisted apps are shown with a note and are not selected automatically.",
        "Исключение папок из очистки, в том числе из автоматической." to
            "Excluding folders from cleanup, automatic cleanup included.",
    )
    val ORIGINAL_LABEL = "Оригинальный проект" to "Original project"

    /** Every string of the card, for tests. */
    val ALL: List<String> =
        (listOf(FORK_TITLE, FORK_INTRO, ORIGINAL_LABEL) + FORK_ADDITIONS).flatMap { listOf(it.first, it.second) }
}
