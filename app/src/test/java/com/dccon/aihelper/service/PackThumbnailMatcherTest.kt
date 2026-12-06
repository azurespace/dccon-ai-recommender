package com.dccon.aihelper.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackThumbnailMatcherTest {

    private fun solidPattern(w: Int, h: Int, block: (x: Int, y: Int) -> Int): IntArray =
        IntArray(w * h) { idx -> block(idx % w, idx / w) }

    private fun argb(r: Int, g: Int, b: Int, a: Int = 255): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun matchesDimmedAndBorderedTabCropWithHighSimilarity() {
        val w = 64
        val h = 64
        val original = solidPattern(w, h) { x, y ->
            when {
                x < w / 2 && y < h / 2 -> argb(230, 50, 40)
                x >= w / 2 && y < h / 2 -> argb(40, 200, 70)
                x < w / 2 -> argb(50, 80, 230)
                else -> argb(240, 220, 60)
            }
        }
        // Simulate unselected tab: 20% darker + bright white 4px outer selection ring
        val tabCrop = solidPattern(w, h) { x, y ->
            if (x < 4 || y < 4 || x >= w - 4 || y >= h - 4) {
                argb(255, 255, 255)
            } else {
                val p = original[y * w + x]
                val r = (((p ushr 16) and 0xFF) * 0.8f).toInt()
                val g = (((p ushr 8) and 0xFF) * 0.8f).toInt()
                val b = ((p and 0xFF) * 0.8f).toInt()
                argb(r, g, b)
            }
        }
        val inverted = solidPattern(w, h) { x, y ->
            val p = original[y * w + x]
            argb(255 - ((p ushr 16) and 0xFF), 255 - ((p ushr 8) and 0xFF), 255 - (p and 0xFF))
        }

        val sigOrig = requireNotNull(PackThumbnailMatcher.computeRgbSignature(original, w, h, insetFraction = 0.08f))
        val sigCrop = requireNotNull(PackThumbnailMatcher.computeRgbSignature(tabCrop, w, h, insetFraction = 0.12f))
        val sigOther = requireNotNull(PackThumbnailMatcher.computeRgbSignature(inverted, w, h, insetFraction = 0.12f))

        assertEquals(PackThumbnailMatcher.SIGNATURE_BYTES, sigOrig.size)
        val sameScore = PackThumbnailMatcher.similarity(sigOrig, sigCrop)
        val diffScore = PackThumbnailMatcher.similarity(sigOrig, sigOther)
        assertTrue("Expected dimmed+bordered crop similarity >= 0.85, got $sameScore", sameScore >= 0.85f)
        assertTrue("Expected inverted image similarity < 0.45, got $diffScore", diffScore < 0.45f)

        val matches = PackThumbnailMatcher.rankTabMatches(
            targetSignatures = listOf(sigOrig),
            tabSignatures = listOf(0 to sigOther, 1 to sigCrop, 2 to sigOther),
        )
        assertNotNull(matches.firstOrNull())
        assertEquals(1, matches.first().tabIndex)
        assertEquals(1, matches.size)
    }
}
