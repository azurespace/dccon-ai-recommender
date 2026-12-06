package com.dccon.aihelper.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackOrderCacheTest {
    private val cache = PackOrderCache()

    @Test fun recordsAndUpdatesNormalizedPackNames() {
        cache.record("[움직이는 AI콘-v２]", 0)
        assertEquals(0, cache.indexOf("움직이는ai콘 v2"))

        cache.record("움직이는AI콘 v2", 9)
        assertEquals(9, cache.indexOf("움직이는 ai콘-v2"))
    }

    @Test fun ignoresBlankNamesAndNegativeIndices() {
        cache.record(" ... ", 3)
        cache.record("Pack", 1)
        cache.record("Pack", -1)

        assertNull(cache.indexOf(""))
        assertEquals(1, cache.indexOf("Pack"))
    }

    @Test fun usesTheRelativeIndexWhenBothPacksAreKnown() {
        cache.record("First", 1)
        cache.record("Second", 2)
        cache.record("Third", 7)
        cache.record("Fourth", 10)

        assertEquals(listOf(1, -1), cache.preferredDirections("First", "Second"))
        assertEquals(listOf(-1, 1), cache.preferredDirections("Fourth", "Third"))
        assertEquals(listOf(-1, 1), cache.preferredDirections("Third", "Third"))
    }

    @Test fun usesTargetIndexOrDefaultWhenAPackIsUnknown() {
        cache.record("Early", 4)
        cache.record("Late", 5)

        assertEquals(listOf(-1, 1), cache.preferredDirections("Unknown", "Early"))
        assertEquals(listOf(1, -1), cache.preferredDirections(null, "Late"))
        assertEquals(listOf(-1, 1), cache.preferredDirections("Late", "Unknown"))
        assertEquals(listOf(-1, 1), cache.preferredDirections(null, "Unknown"))
    }

    @Test fun invalidatesAndRelearnsAReorderedPack() {
        cache.record("Target Pack", 12)
        cache.record("Current", 8)
        cache.invalidate("target-pack")

        assertNull(cache.indexOf("Target Pack"))
        assertEquals(8, cache.indexOf("Current"))

        cache.record("Target Pack", 3)
        assertEquals(listOf(-1, 1), cache.preferredDirections("Current", "Target Pack"))
    }

    @Test fun movingIntoAnOccupiedIndexEvictsThePreviousPack() {
        cache.record("Moving", 5)
        cache.record("Displaced", 8)
        cache.record("Other", 12)

        cache.record("Moving", 8)

        assertEquals(8, cache.indexOf("Moving"))
        assertNull(cache.indexOf("Displaced"))
        assertEquals(12, cache.indexOf("Other"))
    }

    @Test fun clearsAllLearnedIndices() {
        cache.record("First", 0)
        cache.record("Second", 1)
        cache.clear()

        assertNull(cache.indexOf("First"))
        assertNull(cache.indexOf("Second"))
    }

    @Test fun estimatesPackIndexFromCatalogOrderAndLiveAnchor() {
        val catalog = listOf("잼민E콘 돚거", "제미니 환각콘", "특붕쿤콘", "클로드콘", "GPT콘")
        // Live anchor: 클로드콘 (catalog rank 3) is at tab index 24 -> 잼민E콘 돚거 (rank 0) should be at 21
        assertEquals(21, cache.estimateIndex("잼민E콘 돚거", "클로드콘", 24, catalog))
        assertEquals(listOf(-1, 1), cache.preferredDirections("클로드콘", "잼민E콘 돚거", 24, catalog))
        assertEquals(listOf(1, -1), cache.preferredDirections("잼민E콘 돚거", "GPT콘", 3, catalog))

        // Bracketing anchors interpolate accurately
        cache.record("잼민E콘 돚거", 3)
        cache.record("GPT콘", 15)
        assertEquals(9, cache.estimateIndex("특붕쿤콘", null, null, catalog))
    }
}
