package com.dccon.aihelper.service

import kotlinx.coroutines.delay

internal data class SettledGridSnapshot<G : Any>(
    val grid: G,
)

internal suspend fun <G : Any> awaitStableGridSnapshot(
    read: () -> G?,
): SettledGridSnapshot<G>? {
    var previous: G? = null
    var stableTicks = 0
    var missing = 0

    // A fling can keep moving beyond the first ten samples. Finish early once it stops.
    repeat(32) {
        delay(55L)

        val current = read()

        if (current == null) {
            // A missing frame invalidates the stability streak.
            previous = null
            stableTicks = 0
            if (++missing == 10) return null
            return@repeat
        }

        missing = 0
        stableTicks = if (current == previous) {
            stableTicks + 1
        } else {
            0
        }

        previous = current

        if (stableTicks >= 3) {
            return SettledGridSnapshot(current)
        }
    }

    // Never publish the last unconfirmed snapshot.
    return null
}

internal data class GridProbeSnapshot<B : Any>(
    val direction: Int,
    val visible: B? = null,
    val visibleRatio: Float = 0f,
    val rowDistance: Int = 0,
) {
    val nudge: Boolean
        get() = visible != null && direction != 0

    fun boundsAtEdge(): B? =
        visible?.takeIf { visibleRatio >= 0.4f }
}

internal fun <G : Any, B : Any> settledHighlightBounds(
    settled: SettledGridSnapshot<G>?,
    edgeAttempt: G? = null,
    probe: (G) -> GridProbeSnapshot<B>?,
): B? {
    val grid = settled?.grid ?: return null
    val target = probe(grid) ?: return null

    return when {
        target.direction == 0 -> target.visible

        // Allow a clipped target only after an unsuccessful
        // nudge and an unchanged, settled grid.
        edgeAttempt == grid -> target.boundsAtEdge()

        else -> null
    }
}
