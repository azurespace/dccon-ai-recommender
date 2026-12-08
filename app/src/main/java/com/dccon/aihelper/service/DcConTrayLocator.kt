package com.dccon.aihelper.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.dccon.aihelper.model.DcConGridLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

private typealias GridProbe = GridProbeSnapshot<Rect>

internal const val DCConGridViewId = "com.dcinside.app.android:id/dccon_picker_item_list"

internal fun cleanPackHeader(raw: String): String =
    raw.replace(Regex("""\s*별칭\s*[>›]?$"""), "").trim()
data class TrayScrollWindow(
    val time: Long,
    val first: Int,
    val last: Int,
    val windowId: Int,
    val scrollX: Int = -1,
)

/**
 * Navigates the official DCInside Android app's DCCon tray using Accessibility APIs:
 * 1. Clicks the DCCon (만두) button to open the tray if closed (works with or without keyboard open).
 * 2. Finds & selects the target pack even if the user reordered packs.
 * 3. Scrolls the sticker grid to the target icon WITHOUT clicking it, accounting for DCInside's
 *    full-width pack-header item at rowIndex 0, and returns the exact icon Rect for highlighting.
 */
@Suppress("DEPRECATION")
class DcConTrayLocator(
    private val service: AccessibilityService,
    private val rootProvider: () -> AccessibilityNodeInfo?,
    private val lastGridScroll: () -> TrayScrollWindow? = { null },
    private val lastPackScroll: () -> TrayScrollWindow? = { null },
    private val packOrderCache: PackOrderCache? = null,
    private val packThumbnailStore: PackThumbnailStore? = null,
    private val screenshotProvider: (suspend () -> Bitmap?)? = null,
    private val packCatalogProvider: () -> List<PackCatalogEntry> = { emptyList() },
) {
    private var windowId: Int? = null
    private var gridEventSince = 0L
    private var lastPackBarDiscovery: String? = null

    suspend fun locate(request: TrayLocateRequest): TrayLocateOutcome {
        windowId = withRoot { it.windowId }
        if (windowId == null) return TrayLocateOutcome(false, message = "디시인사이드 화면을 찾지 못했습니다")
        val windowBounds = currentWindowBounds()
        val screenW = windowBounds.width().coerceAtLeast(1)
        val screenH = windowBounds.height().coerceAtLeast(1)

        // 1. Ensure DCCon tray is open — try direct 만두 click first (works even when bar is translated off-screen),
        // then reveal auto-hidden comment bar with a solid downward swipe if still closed!
        if (!isTrayOpen()) {
            if (tryOpenTray(windowBounds)) {
                waitUntilTrayOpen(maxWaitMs = 900L)
            }
            if (!isTrayOpen()) {
                // DCInside auto-hides the bottom comment bar on scroll-down; swipe down ~38% of screen height
                // on the left side (away from the right-edge overlay pill) to slide the comment bar back up.
                val swipeX = windowBounds.left + screenW * 0.30f
                val startY = windowBounds.top + screenH * 0.30f
                val endY = windowBounds.top + screenH * 0.68f
                val swiped = performSwipe(swipeX, startY, swipeX, endY, durationMs = 280L)
                Log.d(TAG, "locate: reveal-bar swipe ($swipeX, $startY -> $endY) result=$swiped")
                delay(420L)
                if (tryOpenTray(windowBounds)) {
                    waitUntilTrayOpen(maxWaitMs = 900L)
                }
            }
            if (!isTrayOpen()) {
                // Fallback: scroll the post container backward via Accessibility action to reveal the bar
                val scrolledUp = withRoot { root -> scrollPostContainerBackward(root, windowBounds) } ?: false
                Log.d(TAG, "locate: reveal-bar ACTION_SCROLL_BACKWARD result=$scrolledUp")
                if (scrolledUp) {
                    delay(400L)
                    if (tryOpenTray(windowBounds)) {
                        waitUntilTrayOpen(maxWaitMs = 900L)
                    }
                }
            }
        }

        if (!isTrayOpen()) {
            return TrayLocateOutcome(
                foundPack = false,
                message = "디시콘(만두) 버튼을 찾지 못했습니다 — 트레이를 연 뒤 다시 눌러주세요 (📍 ${request.packName} · ${request.locationLabel})",
            )
        }

        // 2. Find & select the target pack (resilient to pack reordering)
        val packSelected = findAndSelectPack(request)
        if (!packSelected) {
            return TrayLocateOutcome(
                foundPack = false,
                message = "'${request.packName}' 팩을 트레이에서 찾지 못했습니다 (위치: ${request.locationLabel})",
            )
        }

        // 3. Scroll the sticker grid to the target icon WITHOUT ever clicking an icon!
        val selectedTab = selectedPackTabKey()
        val target = request.indexInPack.takeIf { it >= 0 }?.let {
            scrollGridAndGetIconBounds(it, request.packName)
        }
        val location = target?.let { DcConGridLocator.locationLabel(request.indexInPack, it.settled.grid.columns) }
            ?: request.locationLabel
        val highlight = target?.bounds?.let { bounds ->
            val snapshot = target.settled.grid
            val targetProbe = probeGrid(snapshot, request.indexInPack)
            TrayHighlight(bounds) {
                val current = readGrid()
                current != null &&
                    current.bounds == snapshot.bounds && current.viewport == snapshot.viewport &&
                    current.columns == snapshot.columns && current.headerRows == snapshot.headerRows &&
                    current.packHeader == snapshot.packHeader &&
                    probeGrid(current, request.indexInPack) == targetProbe &&
                    (selectedTab == null || selectedPackTabKey() == selectedTab)
            }
        }
        return TrayLocateOutcome(
            foundPack = true,
            highlight = highlight,
            message = "'${request.packName}' 팩을 선택했습니다 · ${location}에서 선택하세요",
        )
    }

    private fun isTrayOpen(): Boolean = withRoot { root ->
        if (hasStickerGrid(root)) return@withRoot true
        val bar = findPackBar(root) ?: return@withRoot false
        bar.recycle()
        true
    } ?: false

    private suspend fun waitUntilTrayOpen(maxWaitMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + maxWaitMs
        while (SystemClock.uptimeMillis() < deadline) {
            delay(60L)
            if (isTrayOpen()) return true
        }
        return isTrayOpen()
    }

    private fun scrollPostContainerBackward(root: AccessibilityNodeInfo, windowBounds: Rect): Boolean {
        val nodes = collectVisibleNodes(root, windowBounds)
        try {
            val scroller = nodes.firstOrNull { node ->
                val cls = node.className?.toString().orEmpty()
                val b = node.bounds()
                node.isScrollable &&
                    b.height() >= windowBounds.height() * 0.40 &&
                    ("RecyclerView" in cls || "ScrollView" in cls || "NestedScrollView" in cls)
            } ?: return false
            return scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        } finally {
            nodes.forEach { it.recycle() }
        }
    }

    private fun currentWindowBounds(): Rect {
        val fromRoot = withRoot { it.bounds() }
        if (fromRoot != null && !fromRoot.isEmpty) return fromRoot
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return service.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        }
        val size = Point()
        service.getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(size)
        return Rect(0, 0, size.x, size.y)
    }

    /**
     * Clicks DCInside's 만두 (DCCon) button next to the comment input bar.
     * Works whether the keyboard is closed (bottom of screen) OR open (middle of screen),
     * and handles both `[EditText][만두][마이크]` and `[EditText][T 글자콘][만두][마이크]` layouts!
     */
    private suspend fun tryOpenTray(windowBounds: Rect): Boolean {
        if (isTrayOpen()) return true
        val screenW = windowBounds.width().coerceAtLeast(1)
        val screenH = windowBounds.height().coerceAtLeast(1)
        val minY = windowBounds.top + (screenH * 0.25f).toInt()
        val targetBounds = withRoot { root ->
            // Priority 0: direct DCInside view-id lookup — works even if HideBottomViewOnScrollBehavior
            // translated the comment bar slightly off the bottom edge of the viewport!
            for (knownId in KNOWN_DCCON_BUTTON_IDS) {
                val matches = root.findAccessibilityNodeInfosByViewId(knownId)
                try {
                    val hit = matches.firstOrNull { it.isVisibleToUser } ?: matches.firstOrNull()
                    if (hit != null) {
                        val b = hit.bounds()
                        val clicked = clickSelfOrParent(hit)
                        Log.d(TAG, "tryOpenTray: direct id=$knownId visible=${hit.isVisibleToUser} bounds=$b clicked=$clicked")
                        if (clicked) return@withRoot Rect(-1, -1, -1, -1)
                        if (hit.isVisibleToUser && b.intersect(windowBounds)) return@withRoot b
                    }
                } finally {
                    matches.forEach { it.recycle() }
                }
            }

            val allNodes = collectVisibleNodes(root, windowBounds)
            try {
                var commentBar = allNodes.firstOrNull { node ->
                    node.viewIdResourceName?.endsWith("/input_reply_text") == true
                } ?: allNodes.filter { node ->
                    val bounds = node.bounds()
                    bounds.top > minY && (node.isEditable || node.className?.endsWith("EditText") == true)
                }.maxByOrNull { node ->
                    val hint = node.hintText?.toString().orEmpty()
                    val text = node.text?.toString().orEmpty()
                    (if ("댓글" in hint || "댓글" in text) screenH else 0) + node.bounds().top
                }
                var queriedBar: AccessibilityNodeInfo? = null
                if (commentBar == null) {
                    val matches = root.findAccessibilityNodeInfosByText("댓글 입력")
                    try {
                        val hit = matches.firstOrNull { !it.bounds().isEmpty && it.bounds().top > minY }
                        if (hit != null) {
                            queriedBar = AccessibilityNodeInfo.obtain(hit)
                            commentBar = queriedBar
                        }
                    } finally {
                        matches.forEach { it.recycle() }
                    }
                }
                if (commentBar == null) {
                    Log.d(TAG, "tryOpenTray: commentBar not found (scanned ${allNodes.size} native nodes)")
                    return@withRoot null
                }

                try {
                    val barBounds = commentBar.bounds()
                    val rightIcons = allNodes.filter { node ->
                        val b = node.bounds()
                        val text = node.text?.toString().orEmpty()
                        val id = node.viewIdResourceName.orEmpty().lowercase()
                        val cls = node.className?.toString().orEmpty()
                        val desc = node.contentDescription?.toString().orEmpty()
                        (node.isClickable || node.hasClickableParent()) &&
                            !cls.endsWith("EditText") && !node.isEditable &&
                            "글자콘" !in text && "글자콘" !in desc &&
                            "textcon" !in id && "tcon" !in id && "picker" !in id && "dccon_item" !in id &&
                            b.centerX() > barBounds.right - b.width() / 3 &&
                            b.width() in 24..(screenW / 3) &&
                            b.height() in 24..(barBounds.height() * 2).coerceAtLeast(48) &&
                            abs(b.centerY() - barBounds.centerY()) <= (barBounds.height() * 0.75f)
                    }
                        .distinctBy { it.bounds().centerX() / 24 }
                        .sortedBy { it.bounds().left }

                    if (rightIcons.isEmpty()) {
                        Log.d(TAG, "tryOpenTray: commentBar=$barBounds found, but no rightIcons in ${allNodes.size} nodes")
                        return@withRoot null
                    }

                    val explicit = rightIcons.firstOrNull {
                        val id = it.viewIdResourceName.orEmpty()
                        val desc = it.contentDescription?.toString().orEmpty()
                        "dccon" in id || "emoticon" in id || desc in setOf("디시콘", "이모티콘", "만두")
                    }
                    val voice = rightIcons.indexOfFirst {
                        val id = it.viewIdResourceName.orEmpty()
                        val label = extractNodeLabel(it)
                        "voice" in id || "mic" in id || "음성" in label || "마이크" in label
                    }
                    val targetBtn = explicit ?: when {
                        voice > 0 -> rightIcons[voice - 1]
                        voice == 0 -> return@withRoot null
                        rightIcons.size >= 2 -> rightIcons[rightIcons.lastIndex - 1]
                        else -> rightIcons.single()
                    }
                    Log.d(TAG, "tryOpenTray: commentBar=$barBounds rightIcons=${rightIcons.size} target=${targetBtn.viewIdResourceName} bounds=${targetBtn.bounds()}")
                    if (clickSelfOrParent(targetBtn)) return@withRoot Rect(-1, -1, -1, -1)
                    targetBtn.bounds()
                } finally {
                    queriedBar?.recycle()
                }
            } finally {
                allNodes.forEach { it.recycle() }
            }
        } ?: return false

        if (targetBounds.left == -1) return true
        if (targetBounds.isEmpty) return false
        return performTap(targetBounds.centerX().toFloat(), targetBounds.centerY().toFloat())
    }

    private data class IndexJumpResult(
        val matched: Boolean,
        val landedPack: String? = null,
        val landedIndex: Int? = null,
    )

    private suspend fun findAndSelectPack(request: TrayLocateRequest): Boolean = coroutineScope {
        val target = request.packName
        val current = withRoot(::readActivePackName)
        val alreadySelected = current != null && packMatches(current, target) == PackNameMatch.EXACT
        val initial = if (alreadySelected) readPackBar() else awaitPackBar()
        val selected = initial?.tabs?.singleOrNull { it.selected && !it.utility }
        val currentIndex = selected?.position?.adapterIndex
        if (current != null && currentIndex != null && !isUtilityTab("", current) &&
            !isUtilityTab(selected.position.id, selected.position.label, firstAtStart = currentIndex == 0)
        ) {
            packOrderCache?.record(current, currentIndex)
        }
        if (alreadySelected) return@coroutineScope true
        if (initial == null) return@coroutineScope false

        val catalog = packCatalogProvider()
        val catalogNames = catalog.map { it.packName }
        val catalogEntry = catalog.firstOrNull { packMatches(it.packName, target) == PackNameMatch.EXACT }
            ?: catalog.firstOrNull { packMatches(it.packName, target) == PackNameMatch.TRUNCATED }
        val targetPkgIdx = request.packageIdx ?: catalogEntry?.packageIdx
        val targetFirstUri = catalogEntry?.firstIconUri

        // Kick off thumbnail signature resolution in parallel so visual matching adds 0ms when cached/estimated hits.
        val targetSigsDeferred = if (packThumbnailStore != null && screenshotProvider != null) {
            async { packThumbnailStore.resolveTargetSignatures(target, targetPkgIdx, targetFirstUri) }
        } else {
            null
        }

        val cache = packOrderCache
        val visitedTabs = mutableSetOf<PackTabKey>()
        val visitedNames = mutableSetOf<String>()
        current?.let { visitedNames += normalizePackName(it) }

        // 1. Exact PackOrderCache jump (no MIN_PACK_JUMP restriction — even nearby tabs jump directly!)
        val cachedTargetIndex = cache?.indexOf(target)
        if (cachedTargetIndex != null) {
            val res = selectPackAtIndex(initial, target, cachedTargetIndex, invalidateOnMiss = true, visitedTabs, visitedNames)
            if (res.matched) {
                targetSigsDeferred?.cancel()
                return@coroutineScope true
            }
        }

        // 2. Visual 0-click thumbnail match on currently visible tabs (1 screenshot instead of clicking 12 tabs)
        val afterCacheBar = if (cachedTargetIndex == null) initial else readPackBar() ?: return@coroutineScope false
        val targetSigs = targetSigsDeferred?.await().orEmpty()
        if (targetSigs.isNotEmpty() && tryVisualMatchInBar(afterCacheBar, target, targetSigs, visitedTabs, visitedNames)) {
            return@coroutineScope true
        }

        // 3. DB (/my/setting) order anchor estimation — up to 2 self-calibrating jumps!
        var livePack = withRoot(::readActivePackName) ?: current
        var liveBar = readPackBar() ?: return@coroutineScope false
        var liveIdx = liveBar.tabs.singleOrNull { it.selected && !it.utility }?.position?.adapterIndex
            ?: currentIndex
        val triedIndices = mutableSetOf<Int>()
        cachedTargetIndex?.let(triedIndices::add)

        if (cache != null && catalogNames.isNotEmpty()) {
            repeat(2) { hop ->
                val estIdx = cache.estimateIndex(target, livePack, liveIdx, catalogNames)
                if (estIdx == null || !triedIndices.add(estIdx)) return@repeat
                Log.d(TAG, "Estimated pack index hop=${hop + 1}: target='$target' est=$estIdx (anchor='$livePack'@$liveIdx)")
                val jump = selectPackAtIndex(liveBar, target, estIdx, invalidateOnMiss = false, visitedTabs, visitedNames)
                if (jump.matched) return@coroutineScope true
                livePack = jump.landedPack ?: withRoot(::readActivePackName) ?: livePack
                liveBar = readPackBar() ?: return@coroutineScope false
                liveIdx = jump.landedIndex
                    ?: liveBar.tabs.singleOrNull { it.selected && !it.utility }?.position?.adapterIndex
                    ?: liveIdx
                if (targetSigs.isNotEmpty() &&
                    tryVisualMatchInBar(liveBar, target, targetSigs, visitedTabs, visitedNames)
                ) {
                    return@coroutineScope true
                }
            }
        }

        // 4. Fallback sweep (guided by estimated direction + visual match per page + 3x faster header polling)
        val directions = cache?.preferredDirections(livePack, target, liveIdx, catalogNames) ?: listOf(-1, 1)
        if (scanVisiblePackTabs(liveBar, target, visitedTabs, visitedNames)) return@coroutineScope true

        for (direction in directions) {
            val sweep = PackSweep()
            var bar = readPackBar() ?: return@coroutineScope false
            while (sweep.advance(bar.position)) {
                if (targetSigs.isNotEmpty() &&
                    tryVisualMatchInBar(bar, target, targetSigs, visitedTabs, visitedNames)
                ) {
                    return@coroutineScope true
                }
                if (scanVisiblePackTabs(bar, target, visitedTabs, visitedNames, direction = direction)) {
                    return@coroutineScope true
                }
                val currentBar = readPackBar() ?: return@coroutineScope false
                val next = scrollPackBar(currentBar, direction)
                if (next != null) {
                    bar = next
                } else if (direction < 0) {
                    bar = readPackBar() ?: return@coroutineScope false
                    if (scanVisiblePackTabs(bar, target, visitedTabs, visitedNames, atStart = true)) {
                        return@coroutineScope true
                    }
                    break
                } else {
                    break
                }
            }
        }
        Log.d(TAG, "Pack sweep finished: tabs=${visitedTabs.size} packs=$visitedNames target='$target'")
        false
    }

    private suspend fun tryVisualMatchInBar(
        bar: PackBar,
        target: String,
        targetSigs: List<ByteArray>,
        visitedTabs: MutableSet<PackTabKey>,
        visitedNames: MutableSet<String>,
    ): Boolean {
        val capture = screenshotProvider ?: return false
        if (targetSigs.isEmpty()) return false
        val candidates = bar.tabs.filter { tab ->
            !tab.utility &&
                !isUtilityTab(tab.position.id, tab.position.label, firstAtStart = tab.position.adapterIndex == 0) &&
                packTabKey(tab.position, bar.position) !in visitedTabs &&
                tab.bounds.width() >= 16 && tab.bounds.height() >= 16
        }
        if (candidates.isEmpty()) return false

        val bitmap = capture() ?: return false
        val tabSigs = mutableListOf<Pair<Int, ByteArray>>()
        val sigByTabIdx = mutableMapOf<Int, ByteArray>()
        try {
            candidates.forEachIndexed { listIdx, tab ->
                val sig = PackThumbnailMatcher.computeBitmapSignature(bitmap, tab.bounds) ?: return@forEachIndexed
                tabSigs += listIdx to sig
                sigByTabIdx[listIdx] = sig
            }
        } finally {
            bitmap.recycle()
        }
        if (tabSigs.isEmpty()) return false

        val ranked = PackThumbnailMatcher.rankTabMatches(targetSigs, tabSigs)
        if (ranked.isEmpty()) return false

        for (match in ranked) {
            val tab = candidates[match.tabIndex]
            val targetKey = packTabKey(tab.position, bar.position)
            val currentBar = readPackBar() ?: return false
            val liveTab = currentBar.tabs.firstOrNull { packTabKey(it.position, currentBar.position) == targetKey }
                ?: continue
            val before = withRoot(::readActivePackName)
            Log.d(TAG, "Visual match candidate: target='$target' tab=${liveTab.position.adapterIndex} score=${"%.2f".format(match.score)}")
            gridEventSince = SystemClock.uptimeMillis()
            if (!clickPackTab(currentBar, liveTab)) continue
            visitedTabs += packTabKey(liveTab.position, currentBar.position)
            val header = readSelectedPackHeader(liveTab, before, target)
            if (header != null) {
                visitedNames += normalizePackName(header)
                sigByTabIdx[match.tabIndex]?.let { sig ->
                    packThumbnailStore?.recordCropSignature(header, sig)
                }
                if (packSelectionMatches(header, liveTab.position.label, target)) {
                    Log.d(TAG, "Visual match HIT: '$header' at tab=${liveTab.position.adapterIndex} (score=${"%.2f".format(match.score)})")
                    return true
                }
            }
        }
        return false
    }

    private suspend fun selectPackAtIndex(
        initial: PackBar,
        target: String,
        targetIndex: Int,
        invalidateOnMiss: Boolean,
        visitedTabs: MutableSet<PackTabKey>,
        visitedNames: MutableSet<String>,
    ): IndexJumpResult {
        val visible = initial.visibleIndices() ?: return IndexJumpResult(false)
        var bar = initial
        if (targetIndex !in visible) {
            val direction = if (targetIndex > visible.last) 1 else -1
            bar = scrollPackBarToIndex(initial, targetIndex, direction) ?: initial
            val sweep = PackSweep()
            while (sweep.advance(bar.position)) {
                val indices = bar.visibleIndices() ?: return IndexJumpResult(false)
                if (targetIndex in indices) break
                if ((direction > 0 && targetIndex < indices.first) ||
                    (direction < 0 && targetIndex > indices.last)
                ) return IndexJumpResult(false)
                bar = scrollPackBar(bar, direction) ?: return IndexJumpResult(false)
            }
        }

        val tab = bar.tabs.singleOrNull { it.position.adapterIndex == targetIndex } ?: return IndexJumpResult(false)
        val position = tab.position
        if (tab.utility || isUtilityTab(position.id, position.label, firstAtStart = targetIndex == 0)) {
            if (invalidateOnMiss) packOrderCache?.invalidate(target)
            return IndexJumpResult(false)
        }
        val before = withRoot(::readActivePackName)
        gridEventSince = SystemClock.uptimeMillis()
        if (!clickPackTab(bar, tab)) return IndexJumpResult(false)
        visitedTabs += packTabKey(position, bar.position)
        val header = readSelectedPackHeader(tab, before, target)
        if (header != null) {
            visitedNames += normalizePackName(header)
            if (packSelectionMatches(header, position.label, target)) {
                return IndexJumpResult(true, header, targetIndex)
            }
        }

        if (invalidateOnMiss) packOrderCache?.invalidate(target)
        return IndexJumpResult(false, header, targetIndex)
    }

    private data class PackTab(
        val position: PackTabPosition,
        val bounds: Rect,
        val utility: Boolean,
        val selected: Boolean,
    )

    private data class PackBar(
        val windowId: Int,
        val bounds: Rect,
        val tabs: List<PackTab>,
        val position: PackBarPosition,
    ) {
        fun visibleIndices(): IntRange? {
            val firstTabIndex = tabs.firstOrNull()?.position?.adapterIndex
            val lastTabIndex = tabs.lastOrNull()?.position?.adapterIndex
            if (firstTabIndex != null && lastTabIndex != null && lastTabIndex >= firstTabIndex) {
                return firstTabIndex..lastTabIndex
            }
            val first = position.firstIndex ?: return null
            val last = position.lastIndex ?: return null
            return (first..last).takeUnless { it.isEmpty() }
        }
    }

    private suspend fun awaitPackBar(): PackBar? {
        repeat(5) {
            readPackBar()?.let { return it }
            delay(90)
        }
        Log.d(TAG, "Tray visible but no pack strip discovered")
        return null
    }

    private fun readPackBar(): PackBar? = withRoot { root ->
        val bar = findPackBar(root) ?: return@withRoot null
        try { describePackBar(bar, root.bounds()) } finally { bar.recycle() }
    }

    private fun selectedPackTabKey(): PackTabKey? {
        val bar = readPackBar() ?: return null
        val selected = bar.tabs.singleOrNull { it.selected } ?: return null
        return packTabKey(selected.position, bar.position)
    }

    private fun describePackBar(bar: AccessibilityNodeInfo, window: Rect): PackBar? {
        val bounds = bar.bounds()
        if (!bounds.intersect(window)) return null
        val nodes = packTabNodes(bar, bounds)
        try {
            val tabs = nodes.mapNotNull { node ->
                val raw = node.bounds()
                val visible = Rect(raw)
                if (!visible.intersect(bounds)) return@mapNotNull null
                val label = extractNodeLabel(node)
                val id = node.viewIdResourceName.orEmpty()
                val item = node.collectionItemInfo
                val adapterIndex = item?.let {
                    when {
                        it.columnIndex > 0 || bar.collectionInfo?.rowCount == 1 -> it.columnIndex
                        it.rowIndex > 0 || bar.collectionInfo?.columnCount == 1 -> it.rowIndex
                        else -> null
                    }
                }?.takeIf { it >= 0 }
                PackTab(
                    PackTabPosition(id, label, raw.left - bounds.left, raw.right - bounds.left, adapterIndex),
                    visible,
                    isUtilityTab(id, label) || hasUtilityTabChild(node),
                    node.isSelected,
                )
            }.sortedBy { it.bounds.left }
            val event = lastPackScroll()?.takeIf { it.windowId == bar.windowId }
            val first = event?.first?.takeIf { it >= 0 }
            val indexed = if (first != null && event.last - first + 1 == tabs.size &&
                tabs.withIndex().all { (i, tab) -> tab.position.adapterIndex?.let { it == first + i } != false }
            ) {
                tabs.mapIndexed { index, tab -> tab.copy(position = tab.position.copy(adapterIndex = first + index)) }
            } else {
                tabs
            }
            val position = PackBarPosition(
                indexed.map { it.position },
                first,
                event?.last?.takeIf { it >= 0 },
                event?.scrollX?.takeIf { it >= 0 },
            )
            return PackBar(bar.windowId, bounds, indexed, position)
        } finally { nodes.forEach { it.recycle() } }
    }

    private fun hasUtilityTabChild(node: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (depth >= 3) return false
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                if (isUtilityTab(child.viewIdResourceName.orEmpty(), extractNodeLabel(child)) ||
                    hasUtilityTabChild(child, depth + 1)
                ) return true
            } finally { child.recycle() }
        }
        return false
    }

    private suspend fun scanVisiblePackTabs(
        initial: PackBar,
        target: String,
        visitedTabs: MutableSet<PackTabKey>,
        visitedNames: MutableSet<String>,
        direction: Int = 1,
        atStart: Boolean = false,
    ): Boolean {
        var bar = initial
        repeat(64) {
            val snapshot = bar
            val candidates = bar.tabs.withIndex()
                .filterNot { (index, tab) ->
                    tab.utility || (index == 0 && isUtilityTab(
                        tab.position.id, tab.position.label, atStart || tab.position.adapterIndex == 0,
                    )) || packTabKey(tab.position, snapshot.position) in visitedTabs
                }
                .sortedWith(compareByDescending<IndexedValue<PackTab>> {
                    packMatches(it.value.position.label, target).ordinal
                }.thenByDescending { it.value.selected }.thenBy { it.index * direction })
            val tab = candidates.firstOrNull()?.value ?: return false
            val (position, bounds) = tab
            val before = withRoot(::readActivePackName)
            if (before != null && packMatches(before, target) == PackNameMatch.EXACT) return true
            val tabKey = packTabKey(position, snapshot.position)
            if (tab.selected && before != null && !isUtilityTab("", before)) {
                visitedTabs += tabKey
                return@repeat
            }
            gridEventSince = SystemClock.uptimeMillis()
            val clicked = clickPackTab(snapshot, tab)
            if (!clicked) {
                bar = readPackBar() ?: return false
                if (bar.position == snapshot.position) visitedTabs += tabKey
                return@repeat
            }
            visitedTabs += tabKey

            val header = readSelectedPackHeader(tab, before, target)
            Log.d(TAG, "Pack tab ${position.adapterIndex ?: bounds.left} '${position.label}' -> '$header'")
            if (header != null) {
                visitedNames += normalizePackName(header)
                if (packSelectionMatches(header, position.label, target)) return true
            }
            bar = readPackBar() ?: return false
        }
        return false
    }

    private suspend fun readSelectedPackHeader(tab: PackTab, before: String?, target: String): String? {
        // Poll rapidly until ViewPager exposes the new pack header (~35-60ms typical instead of fixed 170ms).
        var header: String? = null
        delay(35)
        for (attempt in 0 until 7) {
            header = withRoot(::readActivePackName)
            if (header != null && (header != before || packSelectionMatches(header, tab.position.label, target))) {
                break
            }
            delay(25)
        }
        if (header == null && withRoot { root -> hasStickerGrid(root) } == true) {
            val exactTab = packMatches(tab.position.label, target) == PackNameMatch.EXACT
            header = revealPackHeader(if (exactTab || tab.selected || before == null) 100 else 8)
        }
        if (header == null || (header == before && !tab.selected) || isUtilityTab("", header)) return null
        val packName = if (packSelectionMatches(header, tab.position.label, target)) target else header
        tab.position.adapterIndex?.let { packOrderCache?.record(packName, it) }
        return header
    }

    private suspend fun clickPackTab(snapshot: PackBar, tab: PackTab): Boolean {
        val action = withRoot { root ->
            val bar = findPackBar(root) ?: return@withRoot null
            try {
                val current = describePackBar(bar, root.bounds()) ?: return@withRoot null
                if (current.windowId != snapshot.windowId || current.bounds != snapshot.bounds ||
                    current.position.tabs != snapshot.position.tabs
                ) return@withRoot null
                val nodes = packTabNodes(bar, current.bounds)
                try {
                    val matching = nodes.firstOrNull { node ->
                        val bounds = node.bounds()
                        node.viewIdResourceName.orEmpty() == tab.position.id &&
                            bounds.left - current.bounds.left == tab.position.left &&
                            bounds.right - current.bounds.left == tab.position.right &&
                            extractNodeLabel(node) == tab.position.label
                    } ?: return@withRoot null
                    if (tab.utility || !current.bounds.contains(tab.bounds)) return@withRoot null
                    clickSelfOrParent(matching, tab.bounds, current.bounds) ||
                        clickDescendant(matching, tab.bounds)
                } finally { nodes.forEach { it.recycle() } }
            } finally { bar.recycle() }
        } ?: return false
        Log.d(TAG, "Pack tab click id=${tab.position.id} label='${tab.position.label}' bounds=${tab.bounds} action=$action")
        return action || (tab.bounds.width() >= tab.bounds.height() / 3 &&
            performTap(tab.bounds.exactCenterX(), tab.bounds.exactCenterY()))
    }

    private suspend fun scrollPackBar(before: PackBar, direction: Int): PackBar? {
        val action = if (direction > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val started = SystemClock.uptimeMillis()
        val accepted = withRoot { root ->
            val bar = findPackBar(root) ?: return@withRoot false
            try { bar.performAction(action) } finally { bar.recycle() }
        } ?: false
        Log.d(TAG, "Pack strip scroll dir=$direction bounds=${before.bounds} action=$accepted")
        if (accepted) {
            waitForPackBarMove(before, started, direction)?.let { return it }
        }

        repeat(2) { attempt ->
            val current = readPackBar() ?: return null
            val bounds = current.bounds
            val span = bounds.width()
            if (span < 24 || bounds.height() < 12) return null
            val left = bounds.left + span * 0.16f
            val right = bounds.right - span * 0.16f
            val y = bounds.exactCenterY()
            val swipeStarted = SystemClock.uptimeMillis()
            val swiped = if (direction > 0) performSwipe(right, y, left, y, 460)
                else performSwipe(left, y, right, y, 460)
            Log.d(TAG, "Pack strip swipe dir=$direction attempt=${attempt + 1} bounds=$bounds dispatched=$swiped")
            if (swiped) waitForPackBarMove(current, swipeStarted, direction)?.let { return it }
        }
        return null
    }

    private suspend fun scrollPackBarToIndex(before: PackBar, index: Int, direction: Int): PackBar? {
        val started = SystemClock.uptimeMillis()
        val accepted = withRoot { root ->
            val bar = findPackBar(root) ?: return@withRoot false
            try {
                bar.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id,
                    Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, index)
                    },
                )
            } finally { bar.recycle() }
        } == true
        return if (accepted) waitForPackBarMove(before, started, direction) else null
    }

    private suspend fun waitForPackBarMove(
        before: PackBar,
        since: Long,
        direction: Int,
    ): PackBar? {
        repeat(8) {
            delay(35)
            val current = readPackBar() ?: return@repeat
            if (current.tabs.isEmpty()) return@repeat
            val event = lastPackScroll()?.takeIf { it.time >= since && it.windowId == current.windowId }
            if (packBarMoved(before.position, current.position, event != null)) {
                delay(45)
                val settled = readPackBar()?.takeIf { it.tabs.isNotEmpty() } ?: current
                Log.d(TAG, "Pack strip moved dir=$direction index=${settled.position.firstIndex}..${settled.position.lastIndex} x=${settled.position.scrollX} labels=${settled.tabs.map { it.position.label }}")
                if (settled.position != before.position) return settled
            }
        }
        return null
    }

    private suspend fun revealPackHeader(maxPages: Int): String? {
        withRoot(::readActivePackName)?.let { return it }
        if (withRoot { root -> scrollGridToPosition(root, 0, 0) } == true) {
            repeat(4) {
                delay(90)
                withRoot(::readActivePackName)?.let { return it }
            }
        }
        repeat(maxPages) {
            val before = readGrid() ?: return null
            if (!moveGrid(before, -1)) return null
            withRoot(::readActivePackName)?.let { return it }
        }
        return null
    }

    private data class GridCell(
        val bounds: Rect,
        val visible: Rect,
        val header: Boolean,
        val row: Int?,
        val column: Int?,
        val iconBounds: Rect? = null,
    )

    private data class StickerGrid(
        val bounds: Rect,
        val viewport: Rect,
        val cells: List<GridCell>,
        val columns: Int,
        val headerRows: Int,
        val event: TrayScrollWindow?,
        val motionVersion: Long,
        val packHeader: String?,
    )

    private data class GridTarget(val settled: SettledGridSnapshot<StickerGrid>, val bounds: Rect?)

    private suspend fun scrollGridAndGetIconBounds(targetIndex: Int, packName: String): GridTarget? {
        var grid = readGrid()
        for (attempt in 1..4) {
            if (grid != null && grid.cells.isNotEmpty()) break
            delay(40)
            grid = readGrid()
        }
        var currentGrid = grid ?: return null
        var probe = probeGrid(currentGrid, targetIndex)
        val initiallyVisible = probe?.direction == 0 && probe.visible != null

        val (row, column) = gridPosition(targetIndex, currentGrid.columns, currentGrid.headerRows)
        Log.d(TAG, "Grid target=$targetIndex row=$row column=$column columns=${currentGrid.columns} viewport=${currentGrid.viewport}")
        if (!initiallyVisible && probe?.nudge != true && withRoot { scrollGridToPosition(it, row, column) } == true) {
            val jumped = waitForGridMove(currentGrid)
            if (jumped != null) {
                currentGrid = jumped
                probe = probeGrid(currentGrid, targetIndex)
            } else if ((probe?.rowDistance ?: row) >= 3) {
                // ViewPager2 may still be binding the newly selected pack's RecyclerView; retry once after settling.
                delay(65)
                if (withRoot { scrollGridToPosition(it, row, column) } == true) {
                    waitForGridMove(currentGrid)?.let {
                        currentGrid = it
                        probe = probeGrid(currentGrid, targetIndex)
                    }
                }
            }
        }

        var lastDirection = 0
        var reversalCount = 0
        var failedNudgeAt: StickerGrid? = null
        var consecutiveNullProbes = 0
        val visited = mutableSetOf<Triple<Rect, List<GridCell>, IntRange?>>()
        for (step in 0 until 64) {
            if (probe?.direction == 0 && probe.visible != null) {
                val settled = awaitSettledGrid(packName) ?: return null
                currentGrid = settled.grid
                probe = probeGrid(currentGrid, targetIndex)
                settledHighlightBounds(settled) { probe }?.let { return GridTarget(settled, it) }
            }
            if (probe == null) {
                consecutiveNullProbes++
                if (consecutiveNullProbes >= 4) {
                    Log.d(TAG, "Grid probe unresolved $consecutiveNullProbes times in a row, stopping")
                    break
                }
            } else {
                consecutiveNullProbes = 0
            }
            // Never reverse to -1 just because a transient frame had probe == null; keep moving in lastDirection.
            val direction = probe?.direction?.takeIf { it != 0 } ?: lastDirection.takeIf { it != 0 } ?: 1
            if (lastDirection != 0 && lastDirection != direction) {
                reversalCount++
                if (reversalCount >= 4) {
                    Log.d(TAG, "Grid scroll reversed $reversalCount times, stopping to prevent oscillation")
                    break
                }
            }
            val state = Triple(currentGrid.viewport, currentGrid.cells, currentGrid.event?.let { it.first..it.last })
            if (!visited.add(state) && (lastDirection == direction || reversalCount >= 2)) break
            val nudgingTarget = probe?.nudge == true
            val gentle = nudgingTarget || (lastDirection != 0 && lastDirection != direction)
            val rowDist = probe?.rowDistance ?: 0
            lastDirection = direction
            Log.d(TAG, "Grid probe step=$step dir=$direction dist=$rowDist site=${probe?.visible} ratio=${probe?.visibleRatio} items=${currentGrid.event?.first}..${currentGrid.event?.last}")
            val moved = scrollGrid(currentGrid, direction, gentle, probe?.visibleRatio ?: 0f, rowDist) { beforeSwipe ->
                if (nudgingTarget && currentGrid == beforeSwipe) failedNudgeAt = beforeSwipe
            } ?: break
            currentGrid = moved
            probe = probeGrid(currentGrid, targetIndex)
        }

        val settled = awaitSettledGrid(packName) ?: return null
        val bounds = settledHighlightBounds(settled, failedNudgeAt) { probeGrid(it, targetIndex) }
        Log.d(TAG, "Grid final target=$targetIndex visible=${bounds != null} unchangedAfterNudge=${failedNudgeAt == settled.grid}")
        return GridTarget(settled, bounds)
    }

    private suspend fun awaitSettledGrid(packName: String): SettledGridSnapshot<StickerGrid>? {
        val started = SystemClock.uptimeMillis()
        var validSamples = 0
        val settled = awaitStableGridSnapshot {
            readGrid()?.takeIf { grid ->
                !grid.viewport.isEmpty && grid.columns > 0 && grid.cells.any { !it.header } &&
                    (grid.packHeader == null || packMatches(grid.packHeader, packName) != PackNameMatch.NONE)
            }?.also { validSamples++ }
        }
        Log.d(TAG, "Grid settled=${settled != null} validSamples=$validSamples elapsedMs=${SystemClock.uptimeMillis() - started}")
        return settled
    }

    private fun readGrid(): StickerGrid? = withRoot { root ->
        val motionVersion = DcInsideContextBus.trayMotionVersion.value
        val grid = findStickerGrid(root) ?: return@withRoot null
        try {
            val bounds = grid.bounds()
            val viewport = Rect(bounds)
            if (!viewport.intersect(root.bounds())) return@withRoot null
            val strip = visibleView(root, "dccon_picker_new_bar") ?: visibleView(root, "dccon_picker_new_tab")
            if (strip != null) {
                try {
                    val stripBounds = strip.bounds()
                    if (stripBounds.top > viewport.centerY()) {
                        viewport.bottom = minOf(viewport.bottom, stripBounds.top)
                    }
                } finally { strip.recycle() }
            }
            val reportedColumns = grid.collectionInfo?.columnCount
            val cells = mutableListOf<GridCell>()
            for (index in 0 until grid.childCount) {
                val child = grid.getChild(index) ?: continue
                try {
                    if (!child.isVisibleToUser) continue
                    val raw = child.bounds()
                    val visible = Rect(raw)
                    if (raw.isEmpty || !visible.intersect(viewport)) continue
                    val info = child.collectionItemInfo
                    val isHeader = raw.width() > bounds.width() * 0.65 ||
                        (info != null && reportedColumns != null && reportedColumns > 1 &&
                            info.columnSpan >= reportedColumns && info.rowIndex == 0)
                    val icon = if (isHeader) null else stickerImageBounds(child)
                    cells += GridCell(raw, visible, isHeader, info?.rowIndex, info?.columnIndex, icon)
                } finally { child.recycle() }
            }
            val columns = gridColumns(bounds.width(), reportedColumns, cells.filterNot { it.header }.map { it.bounds.width() })
            val event = lastGridScroll()?.takeIf {
                it.time >= gridEventSince && it.windowId == grid.windowId && it.first >= 0 && it.last >= it.first
            }
            val header = if (cells.any { it.header }) visibleView(grid, "dccon_picker_title_name") else null
            val packHeader = try {
                header?.text?.toString()?.takeIf(String::isNotBlank)?.let(::cleanPackHeader)
            } finally { header?.recycle() }
            if (motionVersion != DcInsideContextBus.trayMotionVersion.value) return@withRoot null
            StickerGrid(
                bounds, viewport, cells.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left })),
                columns, if (grid.viewIdResourceName == DCConGridViewId || cells.any { it.header }) 1 else 0, event,
                motionVersion, packHeader,
            )
        } finally { grid.recycle() }
    }

    private fun probeGrid(grid: StickerGrid, targetIndex: Int): GridProbe? {
        val stickers = grid.cells.filterNot { it.header }
        if (stickers.isEmpty()) return null
        val viewport = grid.bounds.toBox()
        val columnOf = { cell: GridCell -> gridColumn(cell.bounds.toBox(), viewport, grid.columns) }

        // Fast & exact path: use RecyclerView CollectionItemInfo directly before visual row grouping.
        // Android clips `bounds.top` of multiple scrolled-past top rows to `viewport.top`, which merges
        // two rows visually even when CollectionItemInfo already has exact row/column indices!
        val indexedStickers = stickers.mapNotNull { cell ->
            val r = cell.row ?: return@mapNotNull null
            val c = cell.column ?: return@mapNotNull null
            if (c != columnOf(cell)) return@mapNotNull null
            val idx = gridStickerIndex(r, c, grid.columns, grid.headerRows) ?: return@mapNotNull null
            idx to cell
        }
        if (indexedStickers.isNotEmpty()) {
            val directHit = indexedStickers.firstOrNull { it.first == targetIndex }?.second
            if (directHit != null) {
                return evaluateCellVisibility(directHit, stickers, grid)
            }
            val minIdx = indexedStickers.minOf { it.first }
            val maxIdx = indexedStickers.maxOf { it.first }
            val cols = grid.columns.coerceAtLeast(1)
            return when {
                targetIndex < minIdx -> GridProbe(-1, rowDistance = (minIdx - targetIndex + cols - 1) / cols)
                targetIndex > maxIdx -> GridProbe(1, rowDistance = (targetIndex - maxIdx + cols - 1) / cols)
                else -> GridProbe(if (targetIndex < (minIdx + maxIdx) / 2) -1 else 1, rowDistance = 1)
            }
        }

        val tolerance = (grid.bounds.width() / grid.columns / 10).coerceAtLeast(2)
        val rows = mutableListOf<MutableList<GridCell>>()
        for (cell in stickers) {
            val col = columnOf(cell)
            val row = rows.lastOrNull()?.takeIf { existing ->
                val first = existing.first()
                val sameTop = abs(first.bounds.top - cell.bounds.top) <= tolerance
                val bothTopClipped = first.bounds.top <= grid.viewport.top + 4 && cell.bounds.top <= grid.viewport.top + 4
                val sameBottom = abs(first.bounds.bottom - cell.bounds.bottom) <= tolerance
                val colFree = existing.none { columnOf(it) == col }
                colFree && if (bothTopClipped) sameBottom else sameTop
            }
            if (row == null) rows += mutableListOf(cell) else row += cell
        }
        val columnsByRow = rows.map { row -> row.map(columnOf) }
        val headerVisible = grid.cells.any { it.header && it.bounds.centerY() < stickers.first().bounds.centerY() }
        val range = grid.event?.let { it.first..it.last }
        val rowIndices = resolveVisibleStickerIndices(columnsByRow, grid.columns, headerVisible, range, grid.headerRows, null)
        if (rowIndices == null) {
            Log.d(TAG, "Grid indices unresolved: children=${grid.cells.size} columns=$columnsByRow event=$range")
            return null
        }

        val (targetRow, column) = gridPosition(targetIndex, grid.columns, 0)
        val row = rowIndices.indexOf(targetRow)
        if (row < 0) {
            val dir = if (targetRow < rowIndices.first()) -1 else 1
            val dist = if (dir < 0) rowIndices.first() - targetRow else targetRow - rowIndices.last()
            return GridProbe(dir, rowDistance = dist.coerceAtLeast(1))
        }
        val matches = rows[row].filter { columnOf(it) == column }
        val cell = matches.singleOrNull() ?: return null
        return evaluateCellVisibility(cell, stickers, grid)
    }

    private fun evaluateCellVisibility(
        cell: GridCell,
        stickers: List<GridCell>,
        grid: StickerGrid,
    ): GridProbe {
        val icon = cell.iconBounds ?: cell.bounds
        val clipped = Rect(icon)
        if (!clipped.intersect(grid.viewport)) {
            return GridProbe(if (icon.centerY() >= grid.viewport.centerY()) 1 else -1)
        }
        val fullHeights = stickers.mapNotNull { other ->
            val box = if (cell.iconBounds == null) other.bounds else other.iconBounds ?: return@mapNotNull null
            box.height().takeIf { box.top > grid.viewport.top && box.bottom < grid.viewport.bottom }
        }.sorted()
        // Screen bounds may already be clipped. Measure an interior sticker first so the
        // 100dp maximum icon size on wide displays does not look like a clipped row.
        val expected = fullHeights.getOrNull(fullHeights.size / 2)
            ?: (minOf(icon.width().toFloat(), 110 * service.resources.displayMetrics.density) * 0.95f).toInt()
        val visibility = gridVisibility(icon.toBox(), clipped.toBox(), grid.viewport.toBox(), expected)
        return GridProbe(visibility.nudgeDirection, clipped, visibility.visibleHeightRatio)
    }

    private fun stickerImageBounds(cell: AccessibilityNodeInfo): Rect? {
        if (cell.viewIdResourceName?.endsWith("/dccon_item_pick") == true) return cell.bounds()
        if (cell.childCount != 1) return null
        val image = cell.getChild(0) ?: return null
        return try {
            image.bounds().takeIf { !it.isEmpty && image.viewIdResourceName?.endsWith("/dccon_item_pick") == true }
        } finally { image.recycle() }
    }

    private fun scrollGridToPosition(root: AccessibilityNodeInfo, row: Int, column: Int): Boolean {
        val grid = findStickerGrid(root) ?: return false
        try {
            val accepted = grid.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id,
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, row)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, column)
                },
            )
            Log.d(TAG, "Grid scroll-to-position row=$row col=$column action=$accepted")
            return accepted
        } finally { grid.recycle() }
    }

    private suspend fun moveGrid(before: StickerGrid, direction: Int): Boolean =
        scrollGrid(before, direction, gentle = false, visibleRatio = 0f, rowDistance = 0) != null

    private suspend fun scrollGrid(
        before: StickerGrid,
        direction: Int,
        gentle: Boolean,
        visibleRatio: Float,
        rowDistance: Int = 0,
        onUnmovedSwipe: (StickerGrid) -> Unit = {},
    ): StickerGrid? {
        // Fast fling swipe when target is far away (>= 6 rows) so deep icons take ~0.5s instead of 3+ seconds.
        if (!gentle && rowDistance >= 6) {
            val bounds = before.viewport
            if (bounds.width() >= 24 && bounds.height() >= 64) {
                val x = bounds.exactCenterX()
                val y = bounds.exactCenterY()
                val offset = bounds.height() * 0.39f * direction
                val dispatched = performSwipe(x, y + offset, x, y - offset, durationMs = 120L)
                Log.d(TAG, "Grid fast-fling dir=$direction dist=$rowDistance dispatched=$dispatched")
                if (dispatched) {
                    delay(140)
                    waitForGridMove(before)?.let { return it }
                }
            }
        }
        if (!gentle) {
            val accepted = withRoot { root ->
                val grid = findStickerGrid(root) ?: return@withRoot false
                val action = if (direction > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                try { grid.performAction(action) } finally { grid.recycle() }
            } ?: false
            Log.d(TAG, "Grid page scroll dir=$direction action=$accepted")
            if (accepted) waitForGridMove(before)?.let { return it }
        }
        val current = readGrid() ?: return null
        val bounds = current.viewport
        if (bounds.width() < 24 || bounds.height() < 32) return null
        val cellHeight = current.bounds.width().toFloat() / current.columns
        val distance = if (gentle) {
            (cellHeight * (1.15f - visibleRatio)).coerceIn(24f, maxOf(24f, bounds.height() * 0.4f))
        } else {
            bounds.height() * 0.65f
        }
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val offset = distance / 2 * direction
        val dispatched = performSwipe(x, y + offset, x, y - offset, if (gentle) 260 else 360)
        Log.d(TAG, "Grid swipe dir=$direction gentle=$gentle dy=$distance dispatched=$dispatched")
        if (!dispatched) return null
        val moved = waitForGridMove(current)
        if (moved == null) onUnmovedSwipe(current)
        return moved
    }

    private suspend fun waitForGridMove(before: StickerGrid): StickerGrid? {
        repeat(7) {
            delay(35)
            val after = readGrid() ?: return@repeat
            val moved = after.cells.isNotEmpty() && (
                after.cells != before.cells || after.viewport != before.viewport ||
                    after.event?.first != before.event?.first || after.event?.last != before.event?.last
                )
            if (moved) {
                delay(50)
                return readGrid() ?: after
            }
        }
        return null
    }

    private fun readActivePackName(root: AccessibilityNodeInfo): String? {
        val grid = findStickerGrid(root) ?: return null
        try {
            val title = visibleView(grid, "dccon_picker_title_name")
            if (title != null) {
                try { title.text?.toString()?.takeIf { it.isNotBlank() }?.let { return cleanPackHeader(it) } }
                finally { title.recycle() }
            }
            val nodes = collectVisibleNodes(grid)
            try {
                val alias = nodes.firstOrNull { node ->
                    val text = node.text?.toString().orEmpty()
                    text.substringBefore("별칭", "").isNotBlank() && "별칭" in text
                }
                return alias?.text?.toString()?.let(::cleanPackHeader)
            } finally { nodes.forEach { it.recycle() } }
        } finally { grid.recycle() }
    }

    private fun Rect.toBox() = GridCellBox(left, top, right, bottom)

    private fun visibleView(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? {
        val matches = root.findAccessibilityNodeInfosByViewId("com.dcinside.app.android:id/$id")
        return try {
            matches.filter { it.isVisibleToUser && !it.bounds().isEmpty }
                .maxByOrNull { it.bounds().let { b -> b.width() * b.height() } }
                ?.let { AccessibilityNodeInfo.obtain(it) }
        } finally { matches.forEach { it.recycle() } }
    }

    private fun findPackBar(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val pickerBar = visibleView(root, "dccon_picker_new_bar")
        val pickerTab = visibleView(pickerBar ?: root, "dccon_picker_new_tab")
        try {
            val nested = visibleView(pickerTab ?: pickerBar ?: root, "tab_list")
                ?: visibleView(root, "tab_list")
            if (nested != null) {
                val page = knownPickerViewport(root)
                val nestedBounds = nested.bounds()
                val valid = pickerTab?.bounds()?.contains(nestedBounds) == true ||
                    pickerBar?.bounds()?.contains(nestedBounds) == true ||
                    (page != null && belowPicker(nestedBounds, page, root.bounds()))
                if (valid) return reportPackBar(nested, "tab_list")
                nested.recycle()
            }
            if (pickerTab != null) return reportPackBar(AccessibilityNodeInfo.obtain(pickerTab), "picker tab")
            val page = knownPickerViewport(root) ?: return null
            val window = root.bounds()
            val nodes = collectVisibleNodes(pickerBar ?: root)
            try {
                val scored = nodes.mapNotNull { node ->
                    val bounds = node.bounds()
                    if (!belowPicker(bounds, page, window)) return@mapNotNull null
                    val cls = node.className?.toString().orEmpty()
                    val explicitHorizontal = "HorizontalScrollView" in cls || "TabLayout" in cls
                    val tabs = packTabNodes(node, bounds)
                    try {
                        if (tabs.size < 2 && !(explicitHorizontal && tabs.size == 1)) return@mapNotNull null
                        if (tabs.zipWithNext().any { (a, b) -> a.bounds().centerX() >= b.bounds().centerX() }) {
                            return@mapNotNull null
                        }
                        val priority = when {
                            explicitHorizontal -> 3
                            "RecyclerView" in cls || node.isScrollable -> 2
                            else -> 1
                        }
                        Triple(node, priority, abs(bounds.top - page.bottom))
                    } finally { tabs.forEach { it.recycle() } }
                }
                val best = scored.maxWithOrNull(compareBy({ it.second }, { -it.third }))?.first
                return best?.let { reportPackBar(AccessibilityNodeInfo.obtain(it), "below picker") }
            } finally { nodes.forEach { it.recycle() } }
        } finally {
            pickerTab?.recycle()
            pickerBar?.recycle()
        }
    }

    private fun reportPackBar(node: AccessibilityNodeInfo, method: String): AccessibilityNodeInfo {
        val signature = "$method id=${node.viewIdResourceName} class=${node.className} bounds=${node.bounds()} children=${node.childCount}"
        if (signature != lastPackBarDiscovery) {
            Log.d(TAG, "Pack strip discovered by $signature")
            lastPackBarDiscovery = signature
        }
        return node
    }

    private fun belowPicker(bounds: Rect, picker: Rect, window: Rect): Boolean =
        isPackStripGeometry(bounds.toBox(), picker.toBox(), window.toBox())

    private fun knownPickerViewport(root: AccessibilityNodeInfo): Rect? {
        for (id in listOf("dccon_picker_new_list", "dccon_picker_item_list", "dccon_picker_recent_list", "dccon_picker_favorite_list")) {
            val node = visibleView(root, id) ?: continue
            try { return node.bounds() } finally { node.recycle() }
        }
        return null
    }

    private fun hasStickerGrid(root: AccessibilityNodeInfo): Boolean {
        val grid = visibleView(root, "dccon_picker_item_list") ?: return false
        grid.recycle()
        return true
    }

    private fun findStickerGrid(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        visibleView(root, "dccon_picker_item_list")?.let { return it }
        val picker = visibleView(root, "dccon_picker_new_list") ?: return null
        try {
            val viewport = picker.bounds()
            val nodes = collectVisibleNodes(picker)
            try {
                return nodes.filter { node ->
                    val cls = node.className?.toString().orEmpty()
                    val bounds = node.bounds()
                    ("GridView" in cls || (node.collectionInfo?.columnCount ?: 0) >= 2) &&
                        bounds.width() >= viewport.width() * 0.6 && bounds.height() >= viewport.height() * 0.5
                }.maxByOrNull { it.bounds().height() }?.let(AccessibilityNodeInfo::obtain)
            } finally { nodes.forEach { it.recycle() } }
        } finally { picker.recycle() }
    }

    private fun packTabNodes(bar: AccessibilityNodeInfo, clip: Rect): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()

        fun collect(container: AccessibilityNodeInfo, depth: Int) {
            if (depth >= 5) return
            for (index in 0 until minOf(container.childCount, 128)) {
                val child = container.getChild(index) ?: continue
                try {
                    val bounds = child.bounds()
                    val visible = Rect(bounds)
                    if (bounds.isEmpty || !visible.intersect(clip) || !child.isVisibleToUser) continue
                    val rowWrapper = child.childCount > 0 && !child.isClickable &&
                        (bounds.width() > clip.height() * 2.5 ||
                            (container.childCount == 1 && child.childCount >= 2 && bounds.width() > clip.height() * 1.6))
                    if (rowWrapper) {
                        collect(child, depth + 1)
                    } else if (visible.height() >= clip.height() / 3 &&
                        (child.isClickable || child.childCount > 0 ||
                            child.className?.let { "ImageView" in it || "Button" in it || "TextView" in it } == true)
                    ) {
                        result += AccessibilityNodeInfo.obtain(child)
                    }
                } finally { child.recycle() }
            }
        }
        collect(bar, 0)
        return result.sortedBy { it.bounds().left }
    }

    private suspend fun performTap(x: Float, y: Float): Boolean =
        dispatchGesture(Path().apply { moveTo(x, y) }, 60L, x, y)

    private suspend fun performSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ): Boolean = dispatchGesture(Path().apply {
        moveTo(startX, startY)
        lineTo(endX, endY)
    }, durationMs, startX, startY)

    private suspend fun dispatchGesture(path: Path, durationMs: Long, startX: Float, startY: Float): Boolean {
        if (withRoot { it.bounds().contains(startX.toInt(), startY.toInt()) } != true) return false
        return suspendCancellableCoroutine { cont ->
            if (!cont.isActive) return@suspendCancellableCoroutine
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
                .build()
            val dispatched = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!dispatched && cont.isActive) cont.resume(false)
        }
    }

    private fun AccessibilityNodeInfo.hasClickableParent(): Boolean {
        val parent = parent ?: return false
        return try { parent.isClickable } finally { parent.recycle() }
    }

    private fun clickSelfOrParent(node: AccessibilityNodeInfo, slot: Rect? = null, bar: Rect? = null): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val parent = node.parent ?: return false
        return try {
            val bounds = parent.bounds()
            val withinTab = slot == null || (bar != null && bar.contains(bounds) &&
                bounds.width() <= slot.width() * 1.4 && bounds.contains(slot.centerX(), slot.centerY()))
            withinTab && parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } finally { parent.recycle() }
    }

    private fun clickDescendant(node: AccessibilityNodeInfo, slot: Rect, depth: Int = 0): Boolean {
        if (depth >= 4) return false
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            try {
                if (!child.isVisibleToUser || !Rect.intersects(slot, child.bounds())) continue
                if (child.isClickable && child.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                if (clickDescendant(child, slot, depth + 1)) return true
            } finally { child.recycle() }
        }
        return false
    }

    private fun extractNodeLabel(node: AccessibilityNodeInfo): String {
        node.contentDescription?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
        node.text?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val nested = extractNodeLabel(child)
                if (nested.isNotBlank()) return nested
            } finally {
                child.recycle()
            }
        }
        return ""
    }

    /**
     * Breadth-First collection of native UI nodes, skipping WebView DOM internals so ad/post
     * WebViews never exhaust the node budget before reaching the bottom comment bar or DCCon tray.
     */
    private fun collectVisibleNodes(
        root: AccessibilityNodeInfo,
        clipBounds: Rect? = null,
    ): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        val rootBounds = clipBounds ?: root.bounds()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(AccessibilityNodeInfo.obtain(root) to 0)
        var visited = 0
        try {
            while (queue.isNotEmpty() && visited < MAX_SCAN_NODES) {
                val (node, depth) = queue.removeFirst()
                visited++
                try {
                    val cls = node.className?.toString().orEmpty()
                    if (depth > 0 && "webview" in cls.lowercase()) {
                        // Native DCInside comment bar, 만두 button, pack tabs, and grid are never inside a WebView
                        continue
                    }
                    val b = node.bounds()
                    val horizontallyOffscreen = !rootBounds.isEmpty && !b.isEmpty &&
                        (b.right <= rootBounds.left || b.left >= rootBounds.right)
                    if (horizontallyOffscreen && depth > 0) continue

                    val onScreen = !b.isEmpty && (rootBounds.isEmpty || Rect.intersects(b, rootBounds))
                    if (onScreen && (node.isVisibleToUser || node.isClickable || node.isEditable || !node.text.isNullOrEmpty())) {
                        list += AccessibilityNodeInfo.obtain(node)
                    }
                    if (depth < MAX_SCAN_DEPTH) {
                        for (i in 0 until node.childCount) {
                            if (visited + queue.size >= MAX_SCAN_NODES) break
                            val child = node.getChild(i) ?: continue
                            queue.addLast(child to (depth + 1))
                        }
                    }
                } finally {
                    node.recycle()
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                queue.removeFirst().first.recycle()
            }
        }
        return list
    }

    private fun <T> withRoot(block: (AccessibilityNodeInfo) -> T): T? {
        return try {
            val root = rootProvider() ?: return null
            try {
                if (windowId == null || root.windowId == windowId) block(root) else null
            } finally { root.recycle() }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Accessibility query error", error)
            null
        }
    }

    private fun AccessibilityNodeInfo.bounds(): Rect = Rect().also { getBoundsInScreen(it) }

    private companion object {
        const val TAG = "DcConTrayLocator"
        const val MAX_SCAN_NODES = 1000
        const val MAX_SCAN_DEPTH = 24
        val KNOWN_DCCON_BUTTON_IDS = listOf(
            "com.dcinside.app.android:id/input_reply_type_dccon",
            "com.dcinside.app.android:id/reply_dccon",
            "com.dcinside.app.android:id/post_reply_dccon",
            "com.dcinside.app.android:id/read_reply_dccon",
        )
    }
}
