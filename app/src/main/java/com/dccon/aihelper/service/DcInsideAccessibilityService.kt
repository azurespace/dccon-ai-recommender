package com.dccon.aihelper.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import com.dccon.aihelper.model.ScreenContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt

@Suppress("DEPRECATION")
class DcInsideAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val capture = Runnable { captureJob = scope.launch { captureContextNow() } }
    private val captureLock = Mutex()
    private val navigationLock = Mutex()
    private lateinit var packOrderCache: PackOrderCache
    private lateinit var packThumbnailStore: PackThumbnailStore
    private var captureJob: Job? = null
    private var lastCapture = -CAPTURE_INTERVAL_MS
    private var lastCompletedCapture = -1L
    private var lastCompletedGeneration = -1
    private val screenParser = DcInsideScreenParser()
    private var captureGeneration = 0
    private var parserGeneration = -1
    private var lastActivityClass = ""
    private var navigatingTray = false

    @Volatile private var trayScroll: TrayScrollWindow? = null
    @Volatile private var packScroll: TrayScrollWindow? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply {
            packageNames = null
            eventTypes = eventTypes or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED
            flags = flags or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        packOrderCache = PackOrderCache(this)
        packThumbnailStore = PackThumbnailStore(this)
        DcInsideContextBus.trayNavigator = DcConTrayNavigator { request ->
            navigationLock.withLock {
                DcInsideContextBus.invalidateTrayPosition()
                trayScroll = null
                packScroll = null
                navigatingTray = true
                handler.removeCallbacks(capture)
                captureJob?.cancel()
                try {
                    withContext(Dispatchers.Default) {
                        DcConTrayLocator(
                            this@DcInsideAccessibilityService,
                            ::dcInsideRoot,
                            lastGridScroll = { trayScroll },
                            lastPackScroll = { packScroll },
                            packOrderCache = packOrderCache,
                            packThumbnailStore = packThumbnailStore,
                            screenshotProvider = ::captureDisplayBitmap,
                            packCatalogProvider = { DcInsideContextBus.packCatalog },
                        ).locate(request)
                    }
                } finally {
                    navigatingTray = false
                }
            }
        }
        DcInsideContextBus.contextCapturer = DcInsideContextCapturer {
            captureContextNow()
        }
        DcInsideContextBus.screenCapturer = DcInsideScreenCapturer { captureDcInsideScreenshotsBase64() }
        DcInsideContextBus.draftInserter = DcInsideDraftInserter { text -> insertDraftIntoDcInside(text) }
        DcInsideContextBus.trayCacheClearer = {
            if (::packOrderCache.isInitialized) packOrderCache.clear()
            if (::packThumbnailStore.isInitialized) packThumbnailStore.clear()
        }
        DcInsideContextBus.setAccessibilityConnected(true)
        updateForeground(isDcInsideVisible())
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val eventPackage = event.packageName?.toString()
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            if (eventPackage == DCINSIDE_PACKAGE) {
                recordTrayScroll(event)
                if (!navigatingTray) scheduleCapture()
            }
            return
        }

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && eventPackage == DCINSIDE_PACKAGE) {
            val cls = event.className?.toString().orEmpty()
            if (cls.contains("Activity") && cls != lastActivityClass) {
                Log.d(TAG, "DCInside activity transition: '$lastActivityClass' -> '$cls'")
                lastActivityClass = cls
                captureGeneration++
            }
        }

        val windowChanged = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (windowChanged || !DcInsideContextBus.isDcInsideForeground.value) {
            if (!windowChanged && eventPackage != DCINSIDE_PACKAGE) return
            // Ignore transient events from our own overlay or SystemUI while DCInside is visible behind it
            val visibleNow = if (eventPackage == packageName || eventPackage == SYSTEM_UI_PACKAGE) {
                isDcInsideVisible()
            } else {
                foregroundPackage() == DCINSIDE_PACKAGE || isDcInsideVisible()
            }
            updateForeground(visibleNow)
        }
        if (eventPackage == DCINSIDE_PACKAGE || windowChanged) scheduleCapture()
    }

    private fun isDcInsideVisible(): Boolean {
        val root = dcInsideRoot() ?: return false
        root.recycle()
        return true
    }

    private fun foregroundPackage(): String? {
        val root = applicationRoot() ?: rootInActiveWindow ?: return null
        return try {
            root.packageName?.toString()
        } finally {
            root.recycle()
        }
    }

    private fun applicationRoot(): AccessibilityNodeInfo? {
        val currentWindows = windows
        try {
            val applications = currentWindows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val window = applications.firstOrNull { it.isActive }
                ?: applications.firstOrNull { it.isFocused }
                ?: applications.maxByOrNull { it.layer }
            return window?.root
        } finally {
            currentWindows.forEach { it.recycle() }
        }
    }

    private fun updateForeground(inDcInside: Boolean) {
        val wasInDcInside = DcInsideContextBus.isDcInsideForeground.value
        if (wasInDcInside == inDcInside) return
        DcInsideContextBus.setDcInsideForeground(inDcInside)
        if (inDcInside) {
            lastCapture = -CAPTURE_INTERVAL_MS
            scheduleCapture()
            if (DcInsideContextBus.autoShowOverlayEnabled && Settings.canDrawOverlays(this)) {
                FloatingOverlayService.showAutomatically(this)
            }
        } else {
            DcInsideContextBus.invalidateTrayPosition()
            handler.removeCallbacks(capture)
            captureJob?.cancel()
            captureGeneration++
            lastActivityClass = ""
            DcInsideContextBus.updateContext(ScreenContext())
            if (DcInsideContextBus.autoShowOverlayEnabled) {
                FloatingOverlayService.setVisible(this, false)
            }
        }
    }

    private fun scheduleCapture() {
        if (!navigatingTray && DcInsideContextBus.isDcInsideForeground.value &&
            captureJob?.isActive != true && !handler.hasCallbacks(capture)
        ) {
            val delay = (lastCapture + CAPTURE_INTERVAL_MS - SystemClock.uptimeMillis()).coerceAtLeast(0)
            handler.postDelayed(capture, delay)
        }
    }

    private fun recordTrayScroll(event: AccessibilityEvent) {
        val source = event.source ?: return
        try {
            val id = source.viewIdResourceName.orEmpty()
            val snapshot = TrayScrollWindow(event.eventTime, event.fromIndex, event.toIndex, source.windowId, event.scrollX)
            if (id == DCConGridViewId) {
                trayScroll = snapshot
                DcInsideContextBus.invalidateTrayPosition()
            } else if (id.endsWith("/dccon_picker_new_list")) {
                DcInsideContextBus.invalidateTrayPosition()
            } else if (id.endsWith("/tab_list") || id.endsWith("/dccon_picker_new_tab") ||
                source.className?.contains("HorizontalScrollView") == true ||
                (event.scrollDeltaX != 0 && source.collectionInfo?.rowCount == 1)
            ) {
                packScroll = snapshot
                DcInsideContextBus.invalidateTrayPosition()
            }
        } finally { source.recycle() }
    }

    private suspend fun captureContextNow(): ScreenContext {
        val requested = SystemClock.uptimeMillis()
        return captureLock.withLock {
            val previous = DcInsideContextBus.latestContext.value
            val generation = captureGeneration
            if (navigatingTray || !DcInsideContextBus.isDcInsideForeground.value ||
                (lastCompletedGeneration == generation && lastCompletedCapture >= requested)
            ) return@withLock previous
            handler.removeCallbacks(capture)
            val started = SystemClock.uptimeMillis()
            lastCapture = started
            val context = try {
                withContext(Dispatchers.Default) {
                    val root = dcInsideRoot() ?: return@withContext null
                    try {
                        if (parserGeneration != generation) {
                            screenParser.reset()
                            parserGeneration = generation
                        }
                        readScreen(root)
                    } finally { root.recycle() }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not capture DCInside context", error)
                null
            } ?: return@withLock previous
            if (captureGeneration != generation || navigatingTray) return@withLock DcInsideContextBus.latestContext.value
            lastCompletedCapture = SystemClock.uptimeMillis()
            lastCompletedGeneration = generation
            Log.d(TAG, "Context capture took ${lastCompletedCapture - started}ms")
            if (context.copy(capturedAt = previous.capturedAt) != previous) {
                DcInsideContextBus.updateContext(context)
                Log.d(
                    TAG,
                    "Captured title='${context.postTitle.take(40)}' reply='${context.replyTargetAuthor}' bodyLen=${context.postBodySnippet.length} comments=${context.recentComments.size}",
                )
            }
            context
        }
    }

    private suspend fun captureDisplayBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(1200L) {
                    val screenshot = awaitDisplayScreenshot() ?: return@withTimeoutOrNull null
                    var hardwareBitmap: Bitmap? = null
                    try {
                        screenshot.hardwareBuffer.use { buffer ->
                            val bitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return@withTimeoutOrNull null
                            hardwareBitmap = bitmap
                            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        }
                    } finally {
                        hardwareBitmap?.recycle()
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.d(TAG, "Display bitmap capture unavailable: ${error.message}")
            null
        }
    }

    private suspend fun captureDcInsideScreenshotsBase64(): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return navigationLock.withLock {
            val frames = mutableListOf<String>()
            val generation = captureGeneration
            val post = findVisiblePostList() ?: return@withLock emptyList()
            var pagesMoved = 0
            try {
                for (page in 0 until MAX_SCREENSHOT_FRAMES) {
                    if (generation != captureGeneration || foregroundPackage() != DCINSIDE_PACKAGE) break
                    if (!post.refresh()) break
                    val viewport = withContext(Dispatchers.Default) { postScreenshotViewport(post) }
                    if (viewport.bounds.isEmpty) break
                    val frame = withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
                        val screenshot = awaitDisplayScreenshot() ?: return@withTimeoutOrNull null
                        encodeScreenshot(screenshot, viewport.bounds)
                    } ?: break
                    if (frame in frames) break
                    frames += frame
                    if (viewport.endsAtOtherPosts || page == MAX_SCREENSHOT_FRAMES - 1 ||
                        !post.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    ) break
                    pagesMoved++
                    delay(SCREENSHOT_SCROLL_SETTLE_MS)
                }
            } finally {
                withContext(NonCancellable) {
                    try {
                        repeat(pagesMoved) {
                            if (generation != captureGeneration || foregroundPackage() != DCINSIDE_PACKAGE ||
                                !post.refresh() || !post.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                            ) return@withContext
                            delay(SCREENSHOT_SCROLL_SETTLE_MS)
                        }
                    } finally {
                        post.recycle()
                    }
                }
            }
            frames
        }
    }

    private fun findVisiblePostList(): AccessibilityNodeInfo? {
        val root = dcInsideRoot() ?: return null
        try {
            val reader = findPostReader(root) ?: return null
            try {
                return findVisibleNode(reader, POST_RECYCLER_ID)
            } finally {
                reader.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    private data class PostViewport(val bounds: Rect, val endsAtOtherPosts: Boolean)

    private fun postScreenshotViewport(post: AccessibilityNodeInfo): PostViewport {
        val bounds = Rect().also(post::getBoundsInScreen)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(AccessibilityNodeInfo.obtain(post))
        var bottom = bounds.bottom
        var visited = 0
        try {
            while (queue.isNotEmpty() && visited < MAX_NODES) {
                val node = queue.removeFirst()
                visited++
                try {
                    val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
                    val rect = Rect().also(node::getBoundsInScreen)
                    if (!node.isVisibleToUser || !Rect.intersects(bounds, rect)) continue
                    if (id == "dc_content_root" || DcInsideScreenParser.adViewIdPattern.containsMatchIn(id)) continue
                    val label = node.text?.toString().orEmpty().trim()
                    if (DcInsideScreenParser.isOtherPostViewId(id) ||
                        (id.isBlank() && DcInsideScreenParser.otherPostLabel.matches(label))
                    ) {
                        bottom = minOf(bottom, rect.top.coerceAtLeast(bounds.top))
                        continue
                    }
                    for (index in 0 until node.childCount) {
                        if (visited + queue.size >= MAX_NODES) break
                        node.getChild(index)?.let(queue::addLast)
                    }
                } finally {
                    node.recycle()
                }
            }
        } finally {
            queue.forEach { it.recycle() }
        }
        return PostViewport(Rect(bounds.left, bounds.top, bounds.right, bottom), bottom < bounds.bottom)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun awaitDisplayScreenshot(): ScreenshotResult? = suspendCancellableCoroutine { continuation ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                continuation.resume(screenshot) { _, discarded, _ -> discarded.hardwareBuffer.close() }
            }

            override fun onFailure(errorCode: Int) {
                Log.d(TAG, "DCInside screenshot unavailable (error $errorCode)")
                continuation.resume(null)
            }
        })
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun encodeScreenshot(screenshot: ScreenshotResult, bounds: Rect): String? {
        var hardwareBitmap: Bitmap? = null
        val softwareBitmap = try {
            screenshot.hardwareBuffer.use { buffer ->
                if (foregroundPackage() != DCINSIDE_PACKAGE) return null
                val bitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return null
                hardwareBitmap = bitmap
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
        } finally {
            hardwareBitmap?.recycle()
        } ?: return null

        try {
            val crop = Rect(bounds)
            if (!crop.intersect(0, 0, softwareBitmap.width, softwareBitmap.height)) return null
            val content = Bitmap.createBitmap(softwareBitmap, crop.left, crop.top, crop.width(), crop.height())
            try {
                val bitmap = if (content.width > MAX_SCREENSHOT_WIDTH) {
                    val height = (content.height * MAX_SCREENSHOT_WIDTH.toFloat() / content.width)
                        .roundToInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(content, MAX_SCREENSHOT_WIDTH, height, true)
                } else content
                try {
                    val png = ByteArrayOutputStream()
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)) return null
                    return Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP)
                } finally {
                    if (bitmap !== content) bitmap.recycle()
                }
            } finally {
                if (content !== softwareBitmap) content.recycle()
            }
        } finally {
            softwareBitmap.recycle()
        }
    }

    private suspend fun insertDraftIntoDcInside(text: String): Boolean = withContext(Dispatchers.Default) {
        try {
            val root = dcInsideRoot() ?: return@withContext false
            try {
                val editor = findCommentEditor(root) ?: return@withContext false
                try {
                    if (!editor.isFocused) editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                    })
                } finally {
                    editor.recycle()
                }
            } finally {
                root.recycle()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Could not set DCInside comment draft", error)
            false
        }
    }

    private fun findCommentEditor(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val matches = root.findAccessibilityNodeInfosByViewId(COMMENT_EDITOR_ID)
        try {
            val editors = matches.filter { it.isDraftEditor() }
            val editor = editors.filter { it.isVisibleToUser }.maxByOrNull { it.isFocused } ?: editors.singleOrNull()
            if (editor != null) return AccessibilityNodeInfo.obtain(editor)
        } finally {
            matches.forEach { it.recycle() }
        }

        val window = screenBounds(root)
        val minY = window.top + (window.height() * 0.35f).toInt()
        val bounds = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(AccessibilityNodeInfo.obtain(root))
        var visited = 0
        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        try {
            while (queue.isNotEmpty() && visited < MAX_NODES) {
                val node = queue.removeFirst()
                visited++
                try {
                    if (node.isVisibleToUser && node.isDraftEditor() && node.className?.endsWith("EditText") == true) {
                        node.getBoundsInScreen(bounds)
                        if (bounds.centerY() >= minY && Rect.intersects(window, bounds)) {
                            val hint = node.hintText?.toString().orEmpty()
                            val commentHint = "댓글" in hint || "답글" in hint
                            val score = bounds.centerY() - window.top + if (commentHint) window.height() else 0
                            if (score > bestScore) {
                                val candidate = AccessibilityNodeInfo.obtain(node)
                                best?.recycle()
                                best = candidate
                                bestScore = score
                            }
                        }
                    }
                    for (index in 0 until node.childCount) {
                        if (visited + queue.size >= MAX_NODES) break
                        node.getChild(index)?.let(queue::addLast)
                    }
                } finally {
                    node.recycle()
                }
            }
            val editor = best
            best = null
            return editor
        } finally {
            best?.recycle()
            queue.forEach { it.recycle() }
        }
    }

    private fun AccessibilityNodeInfo.isDraftEditor(): Boolean =
        isEnabled && isEditable && !isPassword

    /**
     * Finds the active DCInside application root across all visible windows.
     * On unfolded Fold / tablet two-pane layouts (Activity Embedding), two DCInside windows
     * exist side-by-side (left = gallery list, right = post viewer). Prioritize the window
     * containing post-viewer controls so scrolling/tapping the left list never hijacks context.
     */
    private fun dcInsideRoot(): AccessibilityNodeInfo? {
        val currentWindows = windows
        try {
            data class DcWindowCandidate(
                val window: AccessibilityWindowInfo,
                val hasPostMarker: Boolean,
                val bounds: Rect,
            )
            val candidates = currentWindows.mapNotNull { window ->
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@mapNotNull null
                val r = window.root ?: return@mapNotNull null
                try {
                    if (r.packageName?.toString() != DCINSIDE_PACKAGE) return@mapNotNull null
                    val bounds = Rect().also { window.getBoundsInScreen(it) }
                    DcWindowCandidate(window, hasPostViewerMarker(r), bounds)
                } finally {
                    r.recycle()
                }
            }
            if (candidates.isNotEmpty()) {
                val chosen = candidates.maxWithOrNull(
                    compareBy<DcWindowCandidate>(
                        { if (it.hasPostMarker) 1 else 0 },
                        { if (it.window.isActive) 1 else 0 },
                        { if (it.window.isFocused) 1 else 0 },
                        { it.window.layer },
                        { it.bounds.left },
                        { it.bounds.width().toLong() * it.bounds.height().toLong() },
                    ),
                )
                return chosen?.window?.root
            }
        } finally {
            currentWindows.forEach { it.recycle() }
        }
        rootInActiveWindow?.let { root ->
            if (root.packageName?.toString() == DCINSIDE_PACKAGE) return root
            root.recycle()
        }
        return null
    }

    private fun hasPostViewerMarker(root: AccessibilityNodeInfo): Boolean {
        for (id in POST_PANE_ANCHOR_IDS) {
            val matches = root.findAccessibilityNodeInfosByViewId(id)
            try {
                if (matches.isNotEmpty()) return true
            } finally {
                matches.forEach { it.recycle() }
            }
        }
        return false
    }

    // A hidden gallery list can still report visible nodes behind the reader on a folded screen.
    private fun findPostReader(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        findVisibleNode(root, POST_READER_ID) ?: findVisibleNode(root, POST_COORDINATOR_ID)

    private fun findVisibleNode(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? {
        val matches = root.findAccessibilityNodeInfosByViewId(id)
        return try {
            matches.firstOrNull { it.isVisibleToUser && !Rect().also(it::getBoundsInScreen).isEmpty }
                ?.let(AccessibilityNodeInfo::obtain)
        } finally {
            matches.forEach(AccessibilityNodeInfo::recycle)
        }
    }

    private data class BfsEntry(
        val node: AccessibilityNodeInfo,
        val depth: Int,
        val insidePostBody: Boolean = false,
        val insideSelected: Boolean = false,
    )

    private fun screenBounds(root: AccessibilityNodeInfo): Rect {
        val rootBounds = Rect()
        root.getBoundsInScreen(rootBounds)
        if (rootBounds.isEmpty) {
            val metrics = resources.displayMetrics
            rootBounds.set(0, 0, metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1))
        }
        return rootBounds
    }

    private fun learnActiveTrayPackPassively(root: AccessibilityNodeInfo) {
        if (!::packOrderCache.isInitialized) return
        val titles = root.findAccessibilityNodeInfosByViewId("$DCINSIDE_PACKAGE:id/dccon_picker_title_name")
        val activeName = try {
            titles.firstOrNull { it.isVisibleToUser && !it.text.isNullOrBlank() }
                ?.text?.toString()?.let(::cleanPackHeader)
        } finally {
            titles.forEach { it.recycle() }
        } ?: return
        if (isUtilityTab("", activeName)) return

        val bars = root.findAccessibilityNodeInfosByViewId("$DCINSIDE_PACKAGE:id/tab_list")
        try {
            val bar = bars.firstOrNull { it.isVisibleToUser && it.childCount > 0 } ?: return
            var selectedIdx: Int? = null
            var selectedCount = 0
            for (i in 0 until bar.childCount) {
                val child = bar.getChild(i) ?: continue
                try {
                    if (!child.isVisibleToUser) continue
                    val isSel = child.isSelected || child.isChecked
                    if (!isSel) continue
                    val colIdx = child.collectionItemInfo?.columnIndex?.takeIf { it >= 0 } ?: continue
                    val id = child.viewIdResourceName.orEmpty()
                    val label = child.contentDescription?.toString()?.trim().orEmpty()
                    if (isUtilityTab(id, label, firstAtStart = colIdx == 0)) continue
                    selectedIdx = colIdx
                    selectedCount++
                } finally {
                    child.recycle()
                }
            }
            if (selectedCount == 1 && selectedIdx != null) {
                packOrderCache.record(activeName, selectedIdx)
            }
        } finally {
            bars.forEach { it.recycle() }
        }
    }

    private fun readScreen(root: AccessibilityNodeInfo): ScreenContext {
        runCatching { learnActiveTrayPackPassively(root) }
        val reader = findPostReader(root)
        if (reader == null) {
            screenParser.reset()
            return ScreenContext()
        }
        return try {
            readPost(reader)
        } finally {
            reader.recycle()
        }
    }

    private fun readPost(reader: AccessibilityNodeInfo): ScreenContext {
        val texts = mutableListOf<RawScreenText>()
        var toolbarTitle = ""
        var draft = ""
        var inputHint = ""
        var focusedDraft = false
        var visited = 0

        val contentBounds = screenBounds(reader)
        val queue = ArrayDeque<BfsEntry>()
        queue.addLast(BfsEntry(AccessibilityNodeInfo.obtain(reader), 0))

        try {
            while (queue.isNotEmpty() && visited < MAX_NODES) {
                val entry = queue.removeFirst()
                val node = entry.node
                visited++
                try {
                    if (node.isPassword) continue
                    val className = node.className?.toString().orEmpty()
                    val id = node.viewIdResourceName.orEmpty().substringAfterLast('/').lowercase()
                    if (id.startsWith("dccon_picker_") || DcInsideScreenParser.isOtherPostViewId(id) ||
                        DcInsideScreenParser.adViewIdPattern.containsMatchIn(id)
                    ) continue
                    val isPostBody = entry.insidePostBody || id == "dc_content_root"
                    val isSelected = entry.insideSelected || node.isSelected

                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    val horizontallyOffscreen = !bounds.isEmpty &&
                        (bounds.right <= contentBounds.left + 8 || bounds.left >= contentBounds.right - 8)
                    if (horizontallyOffscreen && entry.depth > 0) {
                        continue
                    }
                    val onScreen = node.isVisibleToUser && !bounds.isEmpty && Rect.intersects(bounds, contentBounds)

                    val rawText = DcInsideScreenParser.normalizeSpaces(node.text?.toString().orEmpty())
                    val webDesc = if (rawText.isEmpty() && isPostBody && !node.isClickable) {
                        DcInsideScreenParser.normalizeSpaces(node.contentDescription?.toString().orEmpty())
                    } else {
                        ""
                    }
                    val value = rawText.ifEmpty { webDesc }

                    if (onScreen && (node.isEditable || className.endsWith("EditText"))) {
                        val hint = DcInsideScreenParser.normalizeSpaces(node.hintText?.toString().orEmpty())
                        val effectiveHint = hint.ifBlank {
                            if (node.isShowingHintText || rawText.endsWith("댓글 입력") || rawText.endsWith("답글 입력") ||
                                DcInsideScreenParser.isReplyPromptText(rawText)
                            ) {
                                rawText
                            } else {
                                ""
                            }
                        }
                        if (effectiveHint.isNotBlank() && (inputHint.isEmpty() || node.isFocused || "답글" in effectiveHint)) {
                            inputHint = effectiveHint.take(120)
                        }
                        if (rawText.isNotBlank() && !node.isShowingHintText && rawText != hint &&
                            !DcInsideScreenParser.placeholder.matches(rawText) &&
                            !rawText.endsWith("댓글 입력") &&
                            !rawText.endsWith("답글 입력") &&
                            (!focusedDraft && (node.isFocused || draft.isEmpty()))
                        ) {
                            draft = rawText.take(500)
                            focusedDraft = node.isFocused
                        }
                    } else if (value.isNotBlank() && onScreen && !className.endsWith("Button")) {
                        val candidate = RawScreenText(
                            value = value.take(600),
                            id = id,
                            top = bounds.top,
                            left = bounds.left,
                            heading = node.isHeading,
                            selected = isSelected,
                            postBody = isPostBody,
                        )
                        if (id == "toolbar_title") {
                            toolbarTitle = value.take(180)
                        } else if (isPostBody || DcInsideScreenParser.isPostTitleViewId(id) ||
                            candidate.isComment || candidate.isReplyBanner ||
                            (candidate.isAuthor && (id.startsWith("reply_") || id.startsWith("comment_"))) ||
                            DcInsideScreenParser.isReplyPromptText(value) ||
                            (id.contains("reply") && DcInsideScreenParser.commentLabel.matches(value))
                        ) {
                            texts += candidate
                        }
                    }

                    if (entry.depth < MAX_DEPTH) {
                        val childCount = node.childCount
                        for (index in 0 until childCount) {
                            if (visited + queue.size >= MAX_NODES) break
                            val child = node.getChild(index) ?: continue
                            queue.addLast(BfsEntry(child, entry.depth + 1, isPostBody, isSelected))
                        }
                    }
                } finally {
                    node.recycle()
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                queue.removeFirst().node.recycle()
            }
        }

        return screenParser.parse(
            rawTexts = texts,
            rawToolbarTitle = toolbarTitle,
            draft = draft,
            windowTop = contentBounds.top,
            windowHeight = contentBounds.height(),
            inputHint = inputHint,
        )
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        scope.cancel()
        super.onDestroy()
    }

    private fun disconnect() {
        handler.removeCallbacksAndMessages(null)
        DcInsideContextBus.trayNavigator = null
        DcInsideContextBus.contextCapturer = null
        DcInsideContextBus.screenCapturer = null
        DcInsideContextBus.draftInserter = null
        DcInsideContextBus.trayCacheClearer = null
        updateForeground(false)
        DcInsideContextBus.setAccessibilityConnected(false)
    }

    private companion object {
        const val TAG = "DcInsideA11y"
        const val DCINSIDE_PACKAGE = "com.dcinside.app.android"
        const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        const val COMMENT_EDITOR_ID = "$DCINSIDE_PACKAGE:id/input_reply_text"
        const val POST_READER_ID = "$DCINSIDE_PACKAGE:id/post_container_fragment_read"
        const val POST_COORDINATOR_ID = "$DCINSIDE_PACKAGE:id/post_read_coordinator"
        const val POST_RECYCLER_ID = "$DCINSIDE_PACKAGE:id/post_read_recycler"
        val POST_PANE_ANCHOR_IDS = listOf(
            POST_READER_ID,
            COMMENT_EDITOR_ID,
            "$DCINSIDE_PACKAGE:id/input_reply_type_dccon",
            "$DCINSIDE_PACKAGE:id/dccon_picker_item_list",
            "$DCINSIDE_PACKAGE:id/read_subject",
        )
        const val CAPTURE_INTERVAL_MS = 300L
        const val SCREENSHOT_TIMEOUT_MS = 3_000L
        const val MAX_SCREENSHOT_WIDTH = 1080
        const val MAX_SCREENSHOT_FRAMES = 4
        const val SCREENSHOT_SCROLL_SETTLE_MS = 550L
        const val MAX_NODES = 1200
        const val MAX_DEPTH = 32
    }
}
