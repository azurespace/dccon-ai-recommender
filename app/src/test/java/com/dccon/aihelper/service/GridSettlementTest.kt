package com.dccon.aihelper.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GridSettlementTest {
    private data class Frame(
        val rect: GridCellBox = GridCellBox(100, 200, 200, 300),
        val event: TrayScrollWindow = TrayScrollWindow(time = 1, first = 1, last = 12, windowId = 1),
        val columns: Int = 4,
        val direction: Int = 0,
        val visibleRatio: Float = 1f,
    )

    private val target = Frame()
    private val edge = Frame(direction = 1, visibleRatio = 0.4f)

    private suspend fun sample(vararg frames: Frame?): SettledGridSnapshot<Frame>? {
        val iterator = frames.iterator()
        return awaitStableGridSnapshot { if (iterator.hasNext()) iterator.next() else null }
    }

    private suspend fun settle(frame: Frame) = sample(frame, frame, frame, frame)

    private fun bounds(settled: SettledGridSnapshot<Frame>?, failedNudgeAt: Frame? = null) =
        settledHighlightBounds(settled, failedNudgeAt) { frame ->
            GridProbeSnapshot(frame.direction, frame.rect, frame.visibleRatio)
        }

    @Test
    fun singleMatchingFrameDoesNotFinishSettling() = runTest {
        val moved = target.copy(rect = GridCellBox(100, 160, 200, 260))
        assertEquals(moved.rect, bounds(sample(target, target, moved, moved, moved, moved)))
        assertEquals(330L, currentTime)
    }

    @Test
    fun stableGridNeedsFourFreshObservations() = runTest {
        assertEquals(target, settle(target)?.grid)
        assertEquals(220L, currentTime)
    }

    @Test
    fun waitsForTheTargetToStopAfterALongFling() = runTest {
        val moving = Array(11) { offset -> target.copy(rect = GridCellBox(0, offset, 100, 100 + offset)) }
        assertEquals(target, sample(*moving, target, target, target, target)?.grid)
    }

    @Test
    fun continuousMovementReturnsNoHighlight() = runTest {
        val frames = Array(40) { offset -> target.copy(rect = GridCellBox(0, offset, 100, 100 + offset)) }
        val settled = sample(*frames)
        assertNull(settled)
        assertNull(bounds(settled))
        assertEquals(1760L, currentTime)
    }

    @Test
    fun missingFrameResetsStabilityStreak() = runTest {
        assertEquals(target, sample(target, target, target, null, target, target, target, target)?.grid)
        assertEquals(440L, currentTime)
    }

    @Test
    fun disappearingTrayDoesNotReturnOldBounds() = runTest {
        assertNull(bounds(sample(target, target, null)))
        assertEquals(660L, currentTime)
    }

    @Test
    fun changedAdapterRangeRestartsSettling() = runTest {
        val changed = target.copy(event = target.event.copy(first = 5, last = 16))
        assertEquals(changed, sample(target, target, target, changed, changed, changed, changed)?.grid)
        assertEquals(385L, currentTime)
    }

    @Test
    fun freshScrollEventWithSameRangeRestartsSettling() = runTest {
        val changed = target.copy(event = target.event.copy(time = 2))
        assertEquals(changed, sample(target, target, target, changed, changed, changed, changed)?.grid)
        assertEquals(385L, currentTime)
    }

    @Test
    fun changedColumnCountRestartsSettling() = runTest {
        val unfolded = target.copy(columns = 8)
        assertEquals(unfolded, sample(target, target, target, unfolded, unfolded, unfolded, unfolded)?.grid)
        assertEquals(385L, currentTime)
    }

    @Test
    fun unsettledEdgeNeverReturnsBounds() = runTest {
        assertNull(bounds(sample(edge, edge, null), failedNudgeAt = edge))
    }

    @Test
    fun stableEdgeWithoutFailedNudgeIsRejected() = runTest {
        assertNull(bounds(settle(edge)))
    }

    @Test
    fun failedNudgeAndUnchangedStableEdgeAreAccepted() = runTest {
        assertEquals(edge.rect, bounds(settle(edge), failedNudgeAt = edge))
    }

    @Test
    fun edgeBelowMinimumVisibleRatioIsRejected() = runTest {
        val clipped = edge.copy(visibleRatio = 0.39f)
        assertNull(bounds(settle(clipped), failedNudgeAt = clipped))
    }

    @Test
    fun edgeMovedAfterFailedNudgeIsRejected() = runTest {
        val moved = edge.copy(rect = GridCellBox(100, 220, 200, 320))
        assertNull(bounds(settle(moved), failedNudgeAt = edge))
    }

    @Test
    fun normalVisibleTargetDoesNotRequireEdgeAttempt() = runTest {
        assertEquals(target.rect, bounds(settle(target.copy(visibleRatio = 0.78f))))
    }
}
