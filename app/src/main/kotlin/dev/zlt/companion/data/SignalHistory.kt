package dev.zlt.companion.data

/** One walk-test sample. Either reading may be missing. */
data class SignalSample(val atMs: Long, val rsrp: Int?, val rssi: Int?)

/**
 * The walk-test trace, ported from pushHist() in the web dashboard's
 * signal.js: every poll appends, and anything older than [windowMs] falls off
 * the front. Immutable, so it can sit in UI state as-is.
 */
data class SignalHistory(
    val samples: List<SignalSample> = emptyList(),
    val windowMs: Long = WINDOW_MS,
) {
    fun plus(sample: SignalSample): SignalHistory {
        val kept = (samples + sample).dropWhile { sample.atMs - it.atMs > windowMs }
        return copy(samples = kept)
    }

    val hasRsrp: Boolean get() = samples.any { it.rsrp != null }

    companion object {
        const val WINDOW_MS = 15 * 60 * 1000L

        /** The fixed vertical scale the web graph uses, in dBm. */
        const val FLOOR = -120
        const val CEILING = -45
    }
}
