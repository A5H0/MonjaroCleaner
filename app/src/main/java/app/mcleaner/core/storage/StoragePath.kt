package app.mcleaner.core.storage

/**
 * Where «Место» → «Папки» is: the shared storage [root] and the folders opened below it, one name per level.
 * Never goes above [root]: «..», «.», empty names and names with a slash are refused.
 */
class StoragePath private constructor(val root: String, val relative: List<String>) {
    constructor(root: String) : this(if (root.length > 1) root.trimEnd('/') else root, emptyList())

    val isRoot: Boolean get() = relative.isEmpty()

    val path: String get() = if (relative.isEmpty()) root else root.trimEnd('/') + "/" + relative.joinToString("/")

    fun child(name: String): StoragePath = if (valid(name)) StoragePath(root, relative + name) else this

    fun up(): StoragePath = if (isRoot) this else StoragePath(root, relative.dropLast(1))

    /** The crumb [level] of the path: 0 is [root], 1 the first folder opened, and so on. */
    fun upTo(level: Int): StoragePath = StoragePath(root, relative.take(level.coerceIn(0, relative.size)))

    override fun equals(other: Any?): Boolean = other is StoragePath && other.root == root && other.relative == relative
    override fun hashCode(): Int = root.hashCode() * 31 + relative.hashCode()
    override fun toString(): String = path

    private companion object {
        fun valid(name: String): Boolean = name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\u0000' !in name
    }
}
