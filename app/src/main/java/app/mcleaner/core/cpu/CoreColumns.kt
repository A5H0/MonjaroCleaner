package app.mcleaner.core.cpu

/** Core numbers of the «Ядра» card by column: more than four in one column would make the card taller than its neighbours. */
object CoreColumns {
    private const val ONE_COLUMN = 4

    fun of(cores: Int): List<List<Int>> = (0 until cores).chunked(if (cores <= ONE_COLUMN) ONE_COLUMN else (cores + 1) / 2)
}
