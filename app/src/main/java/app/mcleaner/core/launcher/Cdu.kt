package app.mcleaner.core.launcher

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One icon of the car launcher's all-apps window: its title and its place, a page ([screenId]) and a cell. */
data class PaneItem(
    val title: String,
    val screenId: Long,
    val cellX: Int,
    val cellY: Int,
    val spanX: Int = 1,
    val spanY: Int = 1,
)

/**
 * The files `ecarx.launcher3` keeps the order of its all-apps window in: `cache/cacheUtils/cdu_pa_<hash>`, one per
 * icon, read at every cold start of the window (`launcher3-cache: read: AppPaneSortModel`). The launcher writes them
 * with an Android Parcel, little-endian: int32 title length n, the title in UTF-16 (n chars and a zero char, padded to
 * four bytes), int64 screenId, int32 cellX, cellY, spanX, spanY. Seen on the car 2026-12-24.
 */
object Cdu {
    const val PREFIX = "cdu_pa_"

    /**
     * Java's String.hashCode of the title the file was made with. The name stays when the title changes with the
     * language (the firmware's «Телефон» is in Phone's file), so files are found by name, never by title.
     */
    fun fileName(title: String): String = PREFIX + title.hashCode()

    fun decode(bytes: ByteArray): PaneItem? {
        val at = placeOffset(bytes) ?: return null
        val b = buffer(bytes)
        val n = b.getInt(0)
        val title = String(bytes, 4, n * 2, Charsets.UTF_16LE)
        return PaneItem(title, b.getLong(at), b.getInt(at + 8), b.getInt(at + 12), b.getInt(at + 16), b.getInt(at + 20))
    }

    fun encode(item: PaneItem): ByteArray {
        val text = stringBytes(item.title.length)
        val b = ByteBuffer.allocate(4 + text + 24).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(item.title.length)
        item.title.forEach { b.putChar(it) }
        b.position(4 + text)
        b.putLong(item.screenId).putInt(item.cellX).putInt(item.cellY).putInt(item.spanX).putInt(item.spanY)
        return b.array()
    }

    /** The same file with another place; the title, the spans and anything after them stay byte for byte. */
    fun withPlace(bytes: ByteArray, screenId: Long, cellX: Int, cellY: Int): ByteArray? {
        val at = placeOffset(bytes) ?: return null
        val copy = bytes.copyOf()
        buffer(copy).putLong(at, screenId).putInt(at + 8, cellX).putInt(at + 12, cellY)
        return copy
    }

    /** Bytes from `od -An -v -tx1` (any spacing); null if it is not whole bytes of hex. */
    fun fromHex(text: String): ByteArray? {
        val digits = text.filterNot { it.isWhitespace() }
        if (digits.length % 2 != 0 || digits.any { Character.digit(it, 16) < 0 }) return null
        return ByteArray(digits.length / 2) { ((Character.digit(digits[2 * it], 16) shl 4) + Character.digit(digits[2 * it + 1], 16)).toByte() }
    }

    /** For `printf '<this>' > file`: every byte as a three-digit octal escape, which toybox printf and sh understand. */
    fun printfOctal(bytes: ByteArray): String = bytes.joinToString("") { "\\" + (it.toInt() and 0xff).toString(8).padStart(3, '0') }

    private fun buffer(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    /** The title with its zero char, padded to four bytes. */
    private fun stringBytes(n: Int) = ((n + 1) * 2 + 3) / 4 * 4

    /** Where screenId starts, after a sane title; null for a file that is not one of these. */
    private fun placeOffset(bytes: ByteArray): Int? {
        if (bytes.size < 4) return null
        val n = buffer(bytes).getInt(0)
        if (n < 0 || n > MAX_TITLE) return null
        val at = 4 + stringBytes(n)
        if (bytes.size < at + 24) return null
        if (bytes[4 + n * 2] != 0.toByte() || bytes[5 + n * 2] != 0.toByte()) return null
        return at
    }

    private const val MAX_TITLE = 1000
}
