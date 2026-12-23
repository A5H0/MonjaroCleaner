package app.mcleaner.domain

import app.mcleaner.core.access.ShizukuRemoval

/**
 * In how many starts of the unit own root worked (see ShizukuRemoval). Told apart by the kernel's boot id and not by
 * BOOT_COUNT: that one also grows when Android alone starts anew, with the root daemon still running, which says
 * nothing about root lasting through a restart of the unit.
 */
class RootBoots(private val sets: StringSets, private val bootId: () -> String?) {
    val count: Int get() = sets[KEY].size

    fun mark() {
        val id = bootId()?.trim().orEmpty()
        val seen = sets[KEY]
        // Two already show that root lasts; no need to collect every boot.
        if (id.isNotEmpty() && seen.size < ShizukuRemoval.ENOUGH_BOOTS && id !in seen) sets[KEY] = seen + id
    }

    fun forget() {
        sets[KEY] = emptySet()
    }

    companion object {
        private const val KEY = "root_kernel_boots"
    }
}
