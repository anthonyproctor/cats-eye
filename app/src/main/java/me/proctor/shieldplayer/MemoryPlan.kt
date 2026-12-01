package me.proctor.shieldplayer

/**
 * 1.21 "runs well on cheap boxes": how much decoded art Cats Eye keeps in memory, and what it drops when the system
 * says memory is short. Pure, unit tested (MemoryPlanTest). Applied by [Images].
 */
object MemoryPlan {
    /** The 1.20 size: Full mode (the Shield) keeps it, and it is the ceiling for Light mode too. */
    const val DEFAULT_CACHE_KB = 64 * 1024
    const val MIN_CACHE_KB = 12 * 1024

    /**
     * The decoded-image cache. Full mode (not a low-RAM device, Light off: the Shield) keeps 1.20's 64 MB. A low-RAM
     * device or Light mode gets a twelfth of the app's memory class, between 12 and 64 MB: a 1 GB Fire TV Stick (memory
     * class about 128 MB) 12 MB, a 192 MB class 16 MB. Review 1.21 S4: the memory-class share applies only there.
     */
    fun cacheKb(memoryClassMb: Int, lowRam: Boolean, light: Boolean): Int {
        if (!lowRam && !light) return DEFAULT_CACHE_KB
        if (memoryClassMb <= 0) return MIN_CACHE_KB
        return (memoryClassMb * 1024 / 12).coerceIn(MIN_CACHE_KB, DEFAULT_CACHE_KB)
    }

    enum class Trim { NONE, HALF, QUARTER, ALL }

    /** What to keep for a ComponentCallbacks2 trim level (the constants' values, so this stays pure). */
    fun trim(level: Int): Trim = when {
        level >= 60 -> Trim.ALL       // TRIM_MEMORY_MODERATE, COMPLETE
        level >= 40 -> Trim.ALL       // TRIM_MEMORY_BACKGROUND
        level >= 20 -> Trim.HALF      // TRIM_MEMORY_UI_HIDDEN
        level >= 10 -> Trim.QUARTER   // TRIM_MEMORY_RUNNING_LOW, RUNNING_CRITICAL (15)
        level >= 5 -> Trim.HALF       // TRIM_MEMORY_RUNNING_MODERATE
        else -> Trim.NONE
    }

    /**
     * After power-of-two sampling the image is [w] x [h]; when its larger side is still more than 10% over [target],
     * the densities to scale it down to the target while decoding (from, to), else null (no scaling). Never upscales.
     */
    fun scaleTo(w: Int, h: Int, target: Int): Pair<Int, Int>? {
        val big = maxOf(w, h)
        if (target <= 0 || big <= 0 || big * 10 <= target * 11) return null
        return big to target
    }
}
