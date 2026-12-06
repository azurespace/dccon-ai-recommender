package com.dccon.aihelper.service

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PackNameMatch { NONE, TRUNCATED, EXACT }

private val ellipsis = Regex("""(?:\.{3,}|…+)\s*$""")
private val packVersion = Regex("""(?:v)?\d+$""")

internal fun normalizePackName(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .filter(Char::isLetterOrDigit)

internal fun packMatches(displayed: String, target: String): PackNameMatch {
    val shown = normalizePackName(displayed)
    val wanted = normalizePackName(target)
    if (shown.isEmpty() || wanted.isEmpty()) return PackNameMatch.NONE
    if (!ellipsis.containsMatchIn(displayed)) {
        return if (shown == wanted) PackNameMatch.EXACT else PackNameMatch.NONE
    }
    if (shown.length < 3 || !wanted.startsWith(shown)) return PackNameMatch.NONE
    // A visible version suffix is meaningful, even when something after it was clipped.
    val shownVersion = packVersion.find(shown)?.value
    if (shownVersion != null && shownVersion != packVersion.find(wanted)?.value) return PackNameMatch.NONE
    return PackNameMatch.TRUNCATED
}

internal fun packSelectionMatches(header: String, tabLabel: String, target: String): Boolean =
    when (packMatches(header, target)) {
        PackNameMatch.EXACT -> true
        PackNameMatch.TRUNCATED -> packMatches(tabLabel, target) == PackNameMatch.EXACT
        PackNameMatch.NONE -> false
    }

private val utilityTabId = Regex("""(?:^|_)(?:recent|clock|favorite|bookmark|add|more|settings?|option|folder)(?:_|$)""")
private val utilityTabLabel = Regex(
    """(?i)^(?:(?:최근|즐겨찾기|추가|설정|recent|clock|favorites?|bookmark|add|settings?)(?:\s*(?:디시콘|보기|관리|used|packs?))?|[+＋⚙★☆⌚🕒🕘]\uFE0F?)$""",
)

internal fun isUtilityTab(id: String, label: String, firstAtStart: Boolean = false): Boolean =
    utilityTabId.containsMatchIn(id.substringAfterLast('/').lowercase(Locale.ROOT)) ||
        utilityTabLabel.matches(label.trim()) ||
        (firstAtStart && label.isBlank() && id.endsWith("/dccon_tab_icon"))

internal data class PackTabPosition(
    val id: String,
    val label: String,
    val left: Int,
    val right: Int,
    val adapterIndex: Int?,
)

internal data class PackBarPosition(
    val tabs: List<PackTabPosition>,
    val firstIndex: Int?,
    val lastIndex: Int?,
    val scrollX: Int?,
)

internal data class PackTabKey(
    val adapterIndex: Int?,
    val label: String,
    val page: PackBarPosition? = null,
    val left: Int? = null,
)

internal fun packTabKey(tab: PackTabPosition, page: PackBarPosition): PackTabKey {
    val label = normalizePackName(tab.label)
    return when {
        tab.adapterIndex != null -> PackTabKey(tab.adapterIndex, label)
        label.isNotBlank() && page.tabs.count { normalizePackName(it.label) == label } == 1 ->
            PackTabKey(null, label)
        else -> PackTabKey(null, label, page, tab.left)
    }
}

internal fun packBarMoved(before: PackBarPosition, after: PackBarPosition, freshEvent: Boolean): Boolean =
    after.tabs.isNotEmpty() && (after.tabs != before.tabs || (freshEvent && after != before))

internal fun isPackStripGeometry(bounds: GridCellBox, picker: GridCellBox, window: GridCellBox): Boolean =
    bounds.width > 0 && bounds.height > 0 &&
        bounds.left < window.right && bounds.right > window.left &&
        bounds.top < window.bottom && bounds.bottom > window.top &&
        bounds.width >= picker.width * 0.28 && bounds.height <= bounds.width / 2 &&
        bounds.top in (picker.bottom - bounds.height / 3)..(picker.bottom + bounds.height)

internal class PackSweep {
    private val positions = mutableSetOf<PackBarPosition>()

    fun advance(position: PackBarPosition): Boolean =
        positions.size < 96 && positions.add(position)
}

internal data class GridCellBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
}

internal fun gridColumns(viewportWidth: Int, reported: Int?, cellWidths: List<Int>): Int {
    val sortedWidths = cellWidths.filter { it > 0 && it < viewportWidth * 0.65 }.sorted()
    val cellWidth = sortedWidths.getOrNull(sortedWidths.size / 2)
    val estimated = cellWidth?.let { (viewportWidth.toFloat() / it).roundToInt() }?.takeIf { it in 2..32 }
    val metadata = reported?.takeIf { it in 2..32 }
    if (cellWidth != null && metadata != null && abs(viewportWidth.toFloat() / metadata - cellWidth) <= cellWidth * 0.15) {
        return metadata
    }
    return estimated ?: metadata ?: 4
}

internal fun gridColumn(cell: GridCellBox, viewport: GridCellBox, columns: Int): Int =
    ((cell.centerX - viewport.left).toFloat() / viewport.width * columns).toInt().coerceIn(0, columns - 1)

internal fun gridPosition(index: Int, columns: Int, headerRows: Int): Pair<Int, Int> =
    (index / columns + headerRows) to (index % columns)

internal fun gridStickerIndex(row: Int, column: Int, columns: Int, headerRows: Int): Int? =
    if (row >= headerRows && column in 0 until columns) (row - headerRows) * columns + column else null

/**
 * A scroll event and the accessibility tree can represent different layout frames. Map rows
 * from the visible header, a trusted collection item, or a range whose two ends agree with
 * the rows and columns on screen. Missing or extra children then cannot shift later cells.
 */
internal fun resolveVisibleStickerIndices(
    rows: List<List<Int>>,
    columns: Int,
    headerVisible: Boolean,
    eventRange: IntRange?,
    headerItems: Int,
    knownIndexInRow: Pair<Int, Int>?,
): List<Int>? {
    if (rows.isEmpty()) return null
    val anchoredStart = when {
        headerVisible -> 0
        knownIndexInRow != null -> knownIndexInRow.second / columns - knownIndexInRow.first
        else -> null
    }
    if (anchoredStart != null) {
        return anchoredStart.takeIf { it >= 0 }?.let { first -> rows.indices.map { first + it } }
    }
    val range = eventRange ?: return null
    val first = rows.first().minOrNull() ?: return null
    val last = rows.last().maxOrNull() ?: return null
    if (range.first < headerItems || first != (range.first - headerItems) % columns ||
        last != (range.last - headerItems) % columns
    ) return null
    val start = (range.first - headerItems) / columns
    val end = (range.last - headerItems) / columns
    return (start..end).takeIf { end - start + 1 == rows.size }?.toList()
}

internal data class GridVisibility(val visibleHeightRatio: Float, val nudgeDirection: Int)

internal fun gridVisibility(
    raw: GridCellBox,
    clipped: GridCellBox,
    viewport: GridCellBox,
    expectedHeight: Int,
): GridVisibility {
    val ratio = clipped.height.toFloat() / maxOf(raw.height, expectedHeight, 1)
    if (ratio >= 0.78f && clipped.height >= raw.width / 2) return GridVisibility(ratio, 0)
    return GridVisibility(ratio, if (clipped.centerY >= viewport.centerY) 1 else -1)
}
