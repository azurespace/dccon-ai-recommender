package com.dccon.aihelper.service

import android.graphics.Rect
import com.dccon.aihelper.model.DcConRecommendationBridge
import com.dccon.aihelper.model.IconRecommendation
import com.dccon.aihelper.model.RecommendationResult
import com.dccon.aihelper.model.ScreenContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class TrayLocateRequest(
    val packName: String,
    val indexInPack: Int,
    val title: String,
    val locationLabel: String,
    val packageIdx: String? = null,
)

data class PackCatalogEntry(
    val packName: String,
    val packageIdx: String? = null,
    val firstIconUri: String? = null,
)

class TrayHighlight(
    val bounds: Rect,
    val motionVersion: Long,
    val isCurrent: () -> Boolean,
)

data class TrayLocateOutcome(
    val foundPack: Boolean,
    val highlight: TrayHighlight? = null,
    val message: String,
)

fun interface DcConTrayNavigator {
    suspend fun locateInTray(request: TrayLocateRequest): TrayLocateOutcome
}

fun interface DcInsideContextCapturer {
    suspend fun captureNow(): ScreenContext
}

fun interface DcInsideScreenCapturer {
    suspend fun captureScreenshotsBase64(): List<String>
}

fun interface DcInsideDraftInserter {
    suspend fun insertCommentText(text: String): Boolean
}

data class OverlayRecommendation(val title: String, val result: RecommendationResult)

object DcInsideContextBus {
    private val trayMotion = MutableStateFlow(0L)
    val trayMotionVersion = trayMotion.asStateFlow()

    fun invalidateTrayPosition() {
        trayMotion.update { it + 1 }
    }

    private val overlayRecommendation = MutableStateFlow<OverlayRecommendation?>(null)
    val latestOverlayRecommendation = overlayRecommendation.asStateFlow()

    fun recordOverlayRecommendation(context: ScreenContext, result: RecommendationResult) {
        overlayRecommendation.value = OverlayRecommendation(context.postTitle, result)
    }

    private val context = MutableStateFlow(ScreenContext())
    private val dcInsideForeground = MutableStateFlow(false)
    private val accessibilityConnected = MutableStateFlow(false)
    private val overlayRunning = MutableStateFlow(false)
    private val prefetchedTop = MutableStateFlow<IconRecommendation?>(null)

    val latestContext = context.asStateFlow()
    val isDcInsideForeground = dcInsideForeground.asStateFlow()
    val isAccessibilityConnected = accessibilityConnected.asStateFlow()
    val isOverlayRunning = overlayRunning.asStateFlow()
    val prefetchedTopIcon = prefetchedTop.asStateFlow()

    @Volatile var recommendationBridge: DcConRecommendationBridge? = null
    @Volatile var trayNavigator: DcConTrayNavigator? = null
    @Volatile var contextCapturer: DcInsideContextCapturer? = null
    @Volatile var screenCapturer: DcInsideScreenCapturer? = null
    @Volatile var draftInserter: DcInsideDraftInserter? = null
    @Volatile var trayCacheClearer: (() -> Unit)? = null
    @Volatile var autoShowOverlayEnabled: Boolean = true
    @Volatile var autoRecommendEnabled: Boolean = true
    @Volatile var backgroundPrefetchEnabled: Boolean = false
    @Volatile var packCatalog: List<PackCatalogEntry> = emptyList()

    fun updateContext(value: ScreenContext) {
        context.value = value
    }

    fun setDcInsideForeground(value: Boolean) {
        dcInsideForeground.value = value
    }

    fun setAccessibilityConnected(value: Boolean) {
        accessibilityConnected.value = value
    }

    fun setOverlayRunning(value: Boolean) {
        overlayRunning.value = value
    }

    fun setPrefetchedTopIcon(value: IconRecommendation?) {
        prefetchedTop.value = value
    }
}
