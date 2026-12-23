package app.mcleaner.core.parse

import app.mcleaner.core.model.CpuTimes

object CpuStatParser {
    /** Aggregate `cpu ` line: total = user..steal (8 fields), idle = idle + iowait. */
    fun parse(text: String): CpuTimes? {
        val line = text.lineSequence().firstOrNull { it.startsWith("cpu ") } ?: return null
        val f = line.removePrefix("cpu").trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
        if (f.size < 4) return null
        val fields = f.take(8)
        val idle = fields[3] + (fields.getOrNull(4) ?: 0L)
        return CpuTimes(idle = idle, total = fields.sum())
    }

    /**
     * Per-core lines `cpu0`…`cpuN`, counted like [parse]; index = core number. The kernel lists only online cores:
     * an offline one gets zero times, so later cores keep their numbers.
     */
    fun perCore(text: String): List<CpuTimes> {
        val byCore = text.lineSequence().filter { it.length > 3 && it.startsWith("cpu") && it[3].isDigit() }
            .mapNotNull { l -> l.substring(3).substringBefore(' ').toIntOrNull()?.let { n -> times(l.substringAfter(' '))?.let { n to it } } }
            .toMap()
        val last = byCore.keys.maxOrNull() ?: return emptyList()
        return (0..last).map { byCore[it] ?: CpuTimes(0, 0) }
    }

    private fun times(fieldsText: String): CpuTimes? {
        val f = fieldsText.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
        if (f.size < 4) return null
        val fields = f.take(8)
        return CpuTimes(idle = fields[3] + (fields.getOrNull(4) ?: 0L), total = fields.sum())
    }

    /** Load of each core of [cur] since [prev], both from [perCore]; null: the core is or was off. */
    fun coreUsage(prev: List<CpuTimes>, cur: List<CpuTimes>): List<Int?> = (0 until maxOf(prev.size, cur.size)).map { i ->
        val p = prev.getOrNull(i)
        val c = cur.getOrNull(i)
        if (p == null || c == null || p.total <= 0 || c.total <= p.total) null else usagePercent(p, c)
    }

    fun usagePercent(prev: CpuTimes, cur: CpuTimes): Int {
        val total = cur.total - prev.total
        if (total <= 0) return 0
        val busy = total - (cur.idle - prev.idle)
        return (busy * 100 / total).toInt().coerceIn(0, 100)
    }
}
