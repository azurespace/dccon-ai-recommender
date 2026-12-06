package com.dccon.aihelper.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DcConTrayGeometryTest {
    @Test fun packNamesNormalizeWhitespacePunctuationAndUnicode() {
        assertEquals(PackNameMatch.EXACT, packMatches("움직이는 AI콘-v２", "움직이는AI콘 v2"))
        assertEquals(PackNameMatch.EXACT, packMatches("[클로드 콘_#]", "클로드콘"))
        assertEquals(PackNameMatch.NONE, packMatches("클로드", "클로드콘"))
        assertEquals(PackNameMatch.NONE, packMatches("클로드콘 동거", "클로드콘"))
    }

    @Test fun explicitVersionsNeverSubstituteForEachOther() {
        for ((displayed, target) in listOf(
            "딥시크콘" to "딥시크콘 v2",
            "딥시크콘 v2" to "딥시크콘",
            "움직이는AI콘v2" to "움직이는AI콘v3",
            "특붕콘" to "특붕콘2",
            "특붕콘2" to "특붕콘3",
            "움직이는AI콘v2…" to "움직이는AI콘v20",
        )) {
            assertEquals(displayed, PackNameMatch.NONE, packMatches(displayed, target))
        }
    }

    @Test fun truncationOnlyMatchesAnExplicitPrefix() {
        assertEquals(PackNameMatch.TRUNCATED, packMatches("잼민E콘…", "잼민E콘 동거"))
        assertEquals(PackNameMatch.TRUNCATED, packMatches("잼민E콘... ", "잼민E콘 동거"))
        assertEquals(PackNameMatch.NONE, packMatches("동거…", "잼민E콘 동거"))
        assertEquals(PackNameMatch.NONE, packMatches("특…", "특붕콘2"))
    }

    @Test fun truncatedHeaderNeedsExactCorroboration() {
        assertTrue(packSelectionMatches("잼민E콘 동거", "", "잼민E콘 동거"))
        assertTrue(packSelectionMatches("잼민E콘…", "잼민E콘 동거", "잼민E콘 동거"))
        assertFalse(packSelectionMatches("잼민E콘…", "잼민E콘...", "잼민E콘 동거"))
        assertFalse(packSelectionMatches("잼민E콘 v2", "잼민E콘", "잼민E콘"))
    }

    @Test fun excludesKnownUtilitiesAndUsesClockPositionOnlyAtStart() {
        assertTrue(isUtilityTab("com.dcinside.app.android:id/dccon_picker_new_more", ""))
        assertTrue(isUtilityTab("com.dcinside.app.android:id/dccon_picker_new_setting", ""))
        assertTrue(isUtilityTab("com.dcinside.app.android:id/tab_folder_name", "내 폴더"))
        assertTrue(isUtilityTab("", "⚙️"))
        assertTrue(isUtilityTab("", "최근 디시콘"))
        assertTrue(isUtilityTab("", "+"))
        val imageId = "com.dcinside.app.android:id/dccon_tab_icon"
        assertTrue(isUtilityTab(imageId, "", firstAtStart = true))
        assertFalse(isUtilityTab(imageId, "", firstAtStart = false))
        assertFalse(isUtilityTab(imageId, "클로드콘", firstAtStart = true))
    }

    @Test fun identifiesAnImageOnlyTabAcrossRecentering() {
        val atEdge = PackTabPosition("dccon_tab_icon", "", 632, 712, 14)
        val centered = atEdge.copy(left = 350, right = 430)
        val first = PackBarPosition(listOf(atEdge), 7, 14, null)
        val second = PackBarPosition(listOf(centered), 11, 18, null)
        assertEquals(packTabKey(atEdge, first), packTabKey(centered, second))
        assertNotEquals(packTabKey(atEdge, first), packTabKey(centered.copy(adapterIndex = 15), second))
    }

    @Test fun unlabeledTabsAtTheSameCoordinatesUseTheScrollPageWithoutAdapterIndices() {
        val tab = PackTabPosition("image", "", 0, 80, null)
        val first = PackBarPosition(listOf(tab), 0, 6, null)
        val second = first.copy(firstIndex = 7, lastIndex = 13)
        assertNotEquals(packTabKey(tab, first), packTabKey(tab, second))
        assertFalse(packBarMoved(first, second, freshEvent = false))
        assertTrue(packBarMoved(first, second, freshEvent = true))
        assertFalse(packBarMoved(second, second, freshEvent = true))
        assertTrue(packBarMoved(first, first.copy(tabs = listOf(tab.copy(left = 10))), freshEvent = false))
    }

    @Test fun distinctLabelsDeduplicateWhenTabsMoveButDuplicateLabelsKeepSlots() {
        val tab = PackTabPosition("tab", "클로드콘", 0, 80, null)
        val next = tab.copy(left = 80, right = 160)
        val page = PackBarPosition(listOf(tab), null, null, null)
        assertEquals(packTabKey(tab, page), packTabKey(next, page.copy(tabs = listOf(next))))
        val both = page.copy(tabs = listOf(tab, next))
        assertNotEquals(packTabKey(tab, both), packTabKey(next, both))
    }

    @Test fun sweepTracksDozensOfPagesAndStopsAtRepeatedPosition() {
        val sweep = PackSweep()
        val tab = PackTabPosition("icon", "", 10, 90, null)
        val pages = (0..39).map { PackBarPosition(listOf(tab), it, it + 7, null) }
        pages.forEach { assertTrue(sweep.advance(it)) }
        assertFalse(sweep.advance(pages[20]))
        assertTrue(PackSweep().advance(pages[20]))
    }

    @Test fun stripIsAnchoredToPickerWithOffsetWindowInsteadOfScreenHeight() {
        val window = GridCellBox(160, 360, 920, 1600)
        val grid = GridCellBox(160, 480, 920, 780)
        assertTrue(isPackStripGeometry(GridCellBox(160, 778, 858, 841), grid, window))
        assertFalse(isPackStripGeometry(GridCellBox(160, 520, 850, 610), grid, window))
        assertFalse(isPackStripGeometry(GridCellBox(860, 778, 920, 841), grid, window))
        assertFalse(isPackStripGeometry(GridCellBox(160, 910, 920, 962), grid, window))
    }

    @Test fun shallowDeepAndLastStickerUseCurrentColumnCount() {
        assertEquals(1 to 1, gridPosition(1, 4, 1))
        assertEquals(32 to 1, gridPosition(125, 4, 1))
        assertEquals(16 to 5, gridPosition(125, 8, 1))
        assertEquals(300, gridStickerIndex(38, 4, 8, 1))
        assertNull(gridStickerIndex(0, 0, 8, 1))
        assertNull(gridStickerIndex(1, 8, 8, 1))
    }

    @Test fun infersColumnsWhenFoldConfigurationOrFirstRowIsIncomplete() {
        assertEquals(4, gridColumns(1080, 4, listOf(258, 259, 260, 259)))
        assertEquals(8, gridColumns(1760, 4, listOf(210, 214, 211)))
        assertEquals(8, gridColumns(1760, null, listOf(218, 219)))
        assertEquals(1, gridColumn(GridCellBox(210, 330, 290, 430), GridCellBox(100, 300, 500, 600), 4))
    }

    @Test fun visibleHeaderMapsShallowCellsWithoutAnEventAndWithMissingChildren() {
        val rows = listOf(listOf(0, 1, 3), listOf(0, 1, 2, 3))
        assertEquals(listOf(0, 1), resolveVisibleStickerIndices(rows, 4, true, null, 1, null))
    }

    @Test fun adapterRangeMapsDeepRowsEvenWhenChildCountDiffers() {
        val rows = listOf(listOf(0, 1, 2, 3), listOf(0, 2, 3), listOf(0, 1))
        assertEquals(listOf(29, 30, 31), resolveVisibleStickerIndices(rows, 4, false, 117..126, 1, null))
        assertNull(resolveVisibleStickerIndices(rows, 4, false, 117..130, 1, null))
        assertNull(resolveVisibleStickerIndices(rows, 4, false, 118..126, 1, null))
    }

    @Test fun reliableCollectionItemAnchorsRowsWithoutScrollEvent() {
        val rows = listOf(listOf(0, 1, 2, 3), listOf(0, 2, 3), listOf(0, 1))
        assertEquals(listOf(29, 30, 31), resolveVisibleStickerIndices(rows, 4, false, null, 1, 2 to 125))
        assertNull(resolveVisibleStickerIndices(rows, 4, false, null, 1, null))
    }

    @Test fun detectsClippedCellsEvenIfScreenBoundsWereAlreadyClipped() {
        val viewport = GridCellBox(0, 100, 400, 400)
        val bottom = GridCellBox(100, 350, 200, 400)
        val top = GridCellBox(100, 100, 200, 170)
        assertEquals(GridVisibility(0.50f, 1), gridVisibility(bottom, bottom, viewport, 100))
        assertEquals(GridVisibility(0.70f, -1), gridVisibility(top, top, viewport, 100))
        val fullEnough = GridCellBox(100, 322, 200, 400)
        assertEquals(GridVisibility(0.78f, 0), gridVisibility(fullEnough, fullEnough, viewport, 100))
        val last = GridCellBox(100, 300, 200, 400)
        assertEquals(GridVisibility(1f, 0), gridVisibility(last, last, viewport, 100))
    }
}
