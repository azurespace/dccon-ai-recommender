package com.dccon.aihelper.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import coil.imageLoader
import coil.request.ImageRequest
import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.DcConRecommendationBridge
import com.dccon.aihelper.model.IconRecommendation
import com.dccon.aihelper.model.ReactionOption
import com.dccon.aihelper.model.RecommendationResult
import com.dccon.aihelper.model.ScreenContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingOverlayService : Service() {
    private data class PrefetchedRecommendation(
        val context: ScreenContext,
        val settings: com.dccon.aihelper.model.AppSettings,
        val result: RecommendationResult,
    )
    private val settings get() = (application as com.dccon.aihelper.DCConApplication).tokenStore.settings.value

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }
    private lateinit var windowParams: WindowManager.LayoutParams
    private var overlay: FrameLayout? = null
    private var highlightOverlay: FrameLayout? = null
    private var highlightJob: Job? = null
    private var pillHiddenByHighlight: View? = null
    private var locateJob: Job? = null
    private var pillThumbnail: FrameLayout? = null
    private var contextLabel: TextView? = null
    private var searchInput: EditText? = null
    private var clearSearchButton: View? = null
    private var reactionRow: LinearLayout? = null
    private var reactionSubtitleLabel: TextView? = null
    private var suggestedReplyView: TextView? = null
    private var resultsScroll: ScrollView? = null
    private var resultsPanel: LinearLayout? = null
    private var openCardActions: View? = null
    private var request: Job? = null
    private var postSwitchJob: Job? = null
    private var prefetchJob: Job? = null
    private var prefetchedRecommendation: PrefetchedRecommendation? = null
    private var observedContextKey = ""
    private var lastRecommendedPostKey: String = ""
    private var directSearchQuery: String = ""
    private var overlayFocusable = false
    private var foregroundStarted = false
    private var expanded = false
    private var rightEdge = true
    private var verticalFraction = 0.35f
    private var mood = ""
    private var status = ""
    private var reactionOptions = emptyList<ReactionOption>()
    private var selectedReactionIndex = 0
    private var recommendations = emptyList<IconRecommendation>()
    private var visibleResultLimit = INITIAL_RESULT_PAGE
    private var recommendationNotice: String? = null
    private var screenshotNotice: String? = null
    private var retrievalStats: String? = null
    private val mutedIconIds = mutableSetOf<Long>()
    private val mutedPackNames = mutableSetOf<String>()

    private fun contextSwitchKey(context: ScreenContext): String = buildString {
        append(context.postTitle.trim())
        if (context.replyTargetAuthor.isNotBlank() || context.replyTargetComment.isNotBlank()) {
            append("|reply:").append(context.replyTargetAuthor.trim()).append(':').append(context.replyTargetComment.trim().take(80))
        }
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            DcInsideContextBus.latestContext.collect { context ->
                contextLabel?.text = context.summaryText()
                val nextPostKey = contextSwitchKey(context)
                if (nextPostKey == observedContextKey) return@collect
                observedContextKey = nextPostKey
                prefetchJob?.cancel()
                prefetchJob = null
                prefetchedRecommendation = null
                setPrefetchedIcon(null)
                postSwitchJob?.cancel()
                if (!context.hasContent() && directSearchQuery.isBlank()) {
                    request?.cancel()
                    lastRecommendedPostKey = ""
                    clearResults()
                    status = OPEN_POST_PROMPT
                    renderReactionChips()
                    renderResults()
                    return@collect
                }
                if (!expanded) {
                    if (lastRecommendedPostKey != nextPostKey) {
                        clearResults()
                        status = ""
                    }
                    schedulePrefetch(context)
                    return@collect
                }
                if (directSearchQuery.isBlank() && nextPostKey.isNotBlank() &&
                    lastRecommendedPostKey.isNotBlank() &&
                    nextPostKey != lastRecommendedPostKey
                ) {
                    postSwitchJob = scope.launch {
                        delay(350)
                        if (expanded && directSearchQuery.isBlank() && lastRecommendedPostKey != nextPostKey &&
                            contextSwitchKey(DcInsideContextBus.latestContext.value) == nextPostKey
                        ) {
                            if (DcInsideContextBus.autoRecommendEnabled) {
                                recommend()
                            } else {
                                request?.cancel()
                                clearResults()
                                status = "새 글 또는 답글 대상이 감지되었습니다. '다시 추천'을 눌러주세요."
                                lastRecommendedPostKey = nextPostKey
                                renderReactionChips()
                                renderResults()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun schedulePrefetch(context: ScreenContext = DcInsideContextBus.latestContext.value) {
        val key = contextSwitchKey(context)
        if (overlay == null || expanded || key.isBlank() || !DcInsideContextBus.backgroundPrefetchEnabled ||
            prefetchJob?.isActive == true || DcInsideContextBus.prefetchedTopIcon.value != null
        ) return

        prefetchJob = scope.launch {
            delay(1500)
            val latest = DcInsideContextBus.latestContext.value
            if (expanded || !DcInsideContextBus.backgroundPrefetchEnabled || contextSwitchKey(latest) != key) {
                return@launch
            }
            val bridge = DcInsideContextBus.recommendationBridge ?: return@launch
            val prefetchSettings = settings
            val prefetchContext = latest.copy(userMoodHint = "")
            try {
                val result = withContext(Dispatchers.Default) {
                    bridge.prefetchForContext(prefetchContext, topK = AI_RECOMMENDATION_TOP_K)
                } ?: return@launch
                if (!expanded && DcInsideContextBus.backgroundPrefetchEnabled &&
                    contextSwitchKey(DcInsideContextBus.latestContext.value) == key
                ) {
                    val top = result.recommendations.firstOrNull { !isMuted(it) }
                        ?: result.reactionOptions.firstNotNullOfOrNull { option ->
                            option.recommendations.firstOrNull { !isMuted(it) }
                        }
                    if (top != null) prefetchedRecommendation = PrefetchedRecommendation(prefetchContext, prefetchSettings, result)
                    setPrefetchedIcon(top)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Recommendation prefetch failed", error)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundStarted) {
            @Suppress("DEPRECATION")
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE
            }
            startForeground(NOTIFICATION_ID, createNotification(), type)
            foregroundStarted = true
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        DcInsideContextBus.setOverlayRunning(true)
        when (intent?.action) {
            ACTION_HIDE -> hideOverlay()
            ACTION_AUTO_SHOW -> if (shouldAutoShow()) showOverlay() else hideOverlay()
            else -> showOverlay()
        }
        return START_NOT_STICKY
    }

    private fun createNotification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "디시콘 추천 오버레이", NotificationManager.IMPORTANCE_LOW),
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("디시콘 추천")
            .setContentText("추천 오버레이가 실행 중입니다")
            .setOngoing(true)
            .build()
    }

    private fun showOverlay() {
        if (overlay != null || !Settings.canDrawOverlays(this)) return
        val root = object : FrameLayout(this) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE && overlayFocusable) {
                    releaseKeyboardFocus()
                }
                return super.onTouchEvent(event)
            }
        }
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) reposition(bottom - top)
        }
        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            title = "디시콘 추천"
        }
        overlay = root
        renderOverlay()
        try {
            windowManager.addView(root, windowParams)
            schedulePrefetch()
        } catch (error: WindowManager.BadTokenException) {
            overlay = null
            hideOverlay()
            Log.w(TAG, "Could not attach recommendation overlay", error)
            stopSelf()
        } catch (error: SecurityException) {
            overlay = null
            hideOverlay()
            Log.w(TAG, "Overlay permission unavailable", error)
            stopSelf()
        }
    }

    private fun hideOverlay() {
        request?.cancel()
        request = null
        postSwitchJob?.cancel()
        postSwitchJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchedRecommendation = null
        locateJob?.cancel()
        locateJob = null
        releaseKeyboardFocus()
        clearHighlight()
        overlay?.let(windowManager::removeView)
        overlay = null
        DcInsideContextBus.setPrefetchedTopIcon(null)
        clearOverlayViews()
        expanded = false
        directSearchQuery = ""
        lastRecommendedPostKey = ""
        clearResults()
        status = ""
    }

    private fun clearOverlayViews() {
        pillThumbnail = null
        contextLabel = null
        searchInput = null
        clearSearchButton = null
        reactionRow = null
        reactionSubtitleLabel = null
        suggestedReplyView = null
        resultsScroll = null
        resultsPanel = null
        openCardActions = null
    }

    private fun clearResults() {
        reactionOptions = emptyList()
        selectedReactionIndex = 0
        recommendations = emptyList()
        recommendationNotice = null
        screenshotNotice = null
        retrievalStats = null
        status = ""
    }

    private fun renderOverlay() {
        val root = overlay ?: return
        if (!expanded && overlayFocusable) {
            setOverlayFocusable(false)
        }
        root.removeAllViews()
        clearOverlayViews()
        val content = if (expanded) buildPanel() else buildPill()
        root.addView(content)
        windowParams.width = if (expanded) panelWidth() else pillWidth()
        val contentHeight = if (expanded) panelHeightLimit() else dp(48)
        content.measure(
            View.MeasureSpec.makeMeasureSpec(windowParams.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(contentHeight.coerceAtLeast(1), View.MeasureSpec.AT_MOST),
        )
        reposition(content.measuredHeight)
    }

    private fun buildPill(): LinearLayout {
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(ACCENT_COLOR, 24)
            elevation = dp(4).toFloat()
        }
        val title = button("콘 추천", selected = true) {
            clearHighlight()
            prefetchJob?.cancel()
            prefetchJob = null
            expanded = true
            renderOverlay()
            if (DcInsideContextBus.autoRecommendEnabled) {
                recommend()
            } else {
                request = scope.launch { captureContext() }
            }
        }.apply { background = null }
        pill.addView(title, LinearLayout.LayoutParams(0, dp(48), 1f))
        pillThumbnail = FrameLayout(this).also { thumbnail ->
            pill.addView(thumbnail, LinearLayout.LayoutParams(dp(44), dp(48)))
        }
        bindPillThumbnail(DcInsideContextBus.prefetchedTopIcon.value)
        title.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var dragging = false
            private val slop = ViewConfiguration.get(this@FloatingOverlayService).scaledTouchSlop

            override fun onTouch(view: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = windowParams.x
                        startY = windowParams.y
                        dragging = false
                        view.isPressed = true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (abs(dx) > slop || abs(dy) > slop) dragging = true
                        if (dragging) {
                            val available = availableSize()
                            windowParams.x = (startX + dx.roundToInt())
                                .coerceIn(0, (available.x - windowParams.width).coerceAtLeast(0))
                            windowParams.y = (startY + dy.roundToInt())
                                .coerceIn(0, (available.y - view.height).coerceAtLeast(0))
                            updatePosition()
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.isPressed = false
                        if (dragging) {
                            val available = availableSize()
                            rightEdge = windowParams.x + windowParams.width / 2 >= available.x / 2
                            val range = (available.y - view.height - dp(16)).coerceAtLeast(1)
                            verticalFraction = ((windowParams.y - dp(8)).toFloat() / range)
                                .coerceIn(0f, 1f)
                            reposition(view.height)
                        } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                            view.performClick()
                        }
                    }
                }
                return true
            }
        })
        return pill
    }

    private fun pillWidth(): Int = dp(if (pillThumbnail?.visibility == View.VISIBLE) 136 else 104)

    private fun setPrefetchedIcon(recommendation: IconRecommendation?) {
        DcInsideContextBus.setPrefetchedTopIcon(recommendation)
        if (pillThumbnail == null) return
        bindPillThumbnail(recommendation)
        val width = pillWidth()
        if (windowParams.width != width) {
            windowParams.width = width
            reposition(dp(48))
        }
    }

    private fun bindPillThumbnail(recommendation: IconRecommendation?) {
        val target = pillThumbnail ?: return
        target.removeAllViews()
        if (recommendation == null || !DcInsideContextBus.backgroundPrefetchEnabled) {
            target.visibility = View.GONE
            target.contentDescription = null
            target.setOnClickListener(null)
            return
        }
        target.visibility = View.VISIBLE
        target.isFocusable = true
        target.contentDescription = "${recommendation.item.title} 바로 찾기"
        target.addView(buildThumbnail(recommendation.item, 32), FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
        target.setOnClickListener {
            if (DcInsideContextBus.backgroundPrefetchEnabled &&
                contextSwitchKey(DcInsideContextBus.latestContext.value) == observedContextKey
            ) copyRecommendation(recommendation)
        }
    }

    private fun buildPanel(): View {
        val maxHeight = panelHeightLimit()
        val header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(label("디시콘 추천", 18, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(button("👁️ 짤 보고 추천", click = ::recommendFromScreenshot).apply {
            minimumHeight = dp(36)
            setTextColor(ACCENT_TEXT)
        })
        header.addView(titleRow)
        contextLabel = label(DcInsideContextBus.latestContext.value.summaryText(), 13, MUTED_COLOR).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        contextLabel?.let { header.addSpaced(it, 6) }

        // Direct text -> on-device EmbeddingGemma 2 semantic search bar
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val queryField = EditText(this).apply {
            hint = "직접 입력 임베딩 검색 (예: 현타, 어이없음)"
            setText(directSearchQuery)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(142, 154, 174))
            textSize = 13f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(CARD_COLOR, 12)
            setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    setOverlayFocusable(true)
                    view.requestFocus()
                    view.post {
                        if (view === searchInput && overlayFocusable && view.hasFocus()) {
                            getSystemService(InputMethodManager::class.java)
                                ?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                }
                false
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    submitDirectSearch(text?.toString().orEmpty())
                    true
                } else {
                    false
                }
            }
        }
        searchInput = queryField
        searchRow.addView(queryField, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
        searchRow.addView(button("검색", selected = directSearchQuery.isNotBlank()) {
            submitDirectSearch(queryField.text?.toString().orEmpty())
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) })
        val clearBtn = button("✕") {
            directSearchQuery = ""
            queryField.setText("")
            releaseKeyboardFocus()
            recommend()
        }.apply {
            visibility = if (directSearchQuery.isNotBlank()) View.VISIBLE else View.GONE
        }
        clearSearchButton = clearBtn
        searchRow.addView(clearBtn)
        header.addSpaced(searchRow, 8)

        val moodScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val moods = LinearLayout(this)
        moodScroll.addView(moods)
        fun updateChips() {
            moods.removeAllViews()
            for (option in listOf("", "ㅋㅋㅋ", "당황", "비꼼", "팩폭", "위로")) {
                moods.addView(button(option.ifEmpty { "AI 자동" }, selected = directSearchQuery.isBlank() && option == mood) {
                    directSearchQuery = ""
                    searchInput?.setText("")
                    releaseKeyboardFocus()
                    mood = option
                    updateChips()
                    recommend()
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) })
            }
        }
        updateChips()
        header.addSpaced(moodScroll, 8)

        val rxScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        reactionRow = LinearLayout(this).also { rxScroll.addView(it) }
        header.addSpaced(rxScroll, 6)
        reactionSubtitleLabel = label("", 12, ACCENT_TEXT).apply {
            visibility = View.GONE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }.also { header.addSpaced(it, 4) }
        suggestedReplyView = button("") {
            reactionOptions.getOrNull(selectedReactionIndex)?.suggestedReply
                ?.takeIf(String::isNotBlank)?.let(::insertSuggestedReply)
        }.apply {
            visibility = View.GONE
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(36)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ACCENT_TEXT)
            background = rounded(REPLY_COLOR, 12)
        }.also { header.addSpaced(it, 6) }

        var maxListHeight = maxHeight
        val listScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    maxListHeight
                } else {
                    minOf(maxListHeight, View.MeasureSpec.getSize(heightMeasureSpec))
                }
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
        }
        resultsScroll = listScroll
        resultsPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            .also { listScroll.addView(it) }
        renderReactionChips()
        renderResults()
        val actions = LinearLayout(this)
        actions.addView(button("다시 추천", click = { recommend() }), LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button("접기", click = ::collapsePanel), LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = dp(6)
        })
        actions.addView(button("닫기") {
            hideOverlay()
            stopSelf()
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })

        return object : LinearLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    maxHeight
                } else {
                    minOf(maxHeight, View.MeasureSpec.getSize(heightMeasureSpec))
                }
                val innerWidth = getChildMeasureSpec(widthMeasureSpec, paddingLeft + paddingRight, LayoutParams.MATCH_PARENT)
                val wrapHeight = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                header.measure(innerWidth, wrapHeight)
                actions.measure(innerWidth, wrapHeight)
                maxListHeight = (limit - paddingTop - paddingBottom - header.measuredHeight -
                    actions.measuredHeight - dp(8) * 2).coerceAtLeast(0)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(PANEL_COLOR, 20)
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addSpaced(listScroll, 8)
            addSpaced(actions, 8)
        }
    }

    private fun collapsePanel() {
        request?.cancel()
        postSwitchJob?.cancel()
        releaseKeyboardFocus()
        status = ""
        if (expanded) {
            expanded = false
            renderOverlay()
        }
        schedulePrefetch()
    }

    private fun insertSuggestedReply(reply: String) {
        releaseKeyboardFocus()
        scope.launch {
            val inserted = try {
                withContext(Dispatchers.Default) { DcInsideContextBus.draftInserter?.insertCommentText(reply) == true }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not insert a reply draft", error)
                false
            }
            if (inserted) {
                Toast.makeText(this@FloatingOverlayService, "✍️ 댓글창에 입력됨: $reply", Toast.LENGTH_SHORT).show()
            } else {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("한 줄 드립", reply))
                Toast.makeText(this@FloatingOverlayService, "📋 한 줄 드립 복사됨: $reply", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderReactionChips() {
        val row = reactionRow ?: return
        val sub = reactionSubtitleLabel
        row.removeAllViews()
        reactionOptions.forEachIndexed { idx, opt ->
            val chipLabel = if (opt.id == "local_more") "🔎 ${opt.label}" else "💬 ${opt.label}"
            val chip = button(chipLabel, selected = idx == selectedReactionIndex) {
                selectedReactionIndex = idx
                visibleResultLimit = INITIAL_RESULT_PAGE
                recommendations = opt.recommendations
                if (status == EMPTY_CANDIDATES && recommendations.isNotEmpty()) status = ""
                renderReactionChips()
                renderResults()
                resultsScroll?.scrollTo(0, 0)
            }
            row.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        val active = reactionOptions.getOrNull(selectedReactionIndex)
        val reply = active?.suggestedReply.orEmpty()
        suggestedReplyView?.apply {
            visibility = if (reply.isBlank()) View.GONE else View.VISIBLE
            text = if (reply.isBlank()) "" else "✍️ \"$reply\"  [입력]"
        }
        if (active != null && active.subtitle.isNotBlank()) {
            sub?.text = active.subtitle
            sub?.visibility = View.VISIBLE
        } else {
            sub?.visibility = View.GONE
        }
    }

    private fun renderResults() {
        val column = resultsPanel ?: return
        openCardActions = null
        column.removeAllViews()
        screenshotNotice?.let { column.addView(label(it, 13, MUTED_COLOR)) }
        if (status.isNotEmpty()) column.addView(label(status, 13, MUTED_COLOR))
        val shown = recommendations.take(visibleResultLimit)
        val wide = isWideDisplay()
        val aiPicks = shown.filter { it.isAiPowered }
        val vectorPicks = shown.filterNot { it.isAiPowered }

        fun appendCards(itemsToRender: List<IconRecommendation>) {
            if (wide) {
                for (pair in itemsToRender.chunked(2)) {
                    val row = LinearLayout(this)
                    pair.forEachIndexed { index, recommendation ->
                        row.addView(buildCandidateCard(recommendation, wide), LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (index == 0) marginEnd = dp(6)
                        })
                    }
                    if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
                    column.addSpaced(row, 6)
                }
            } else {
                for (recommendation in itemsToRender) column.addSpaced(buildCandidateCard(recommendation, wide), 6)
            }
        }

        if (aiPicks.isNotEmpty() && vectorPicks.isNotEmpty()) {
            appendCards(aiPicks)
            val totalExtra = recommendations.count { !it.isAiPowered }
            column.addSpaced(
                label("🔎 이 반응 맞춤 벡터 후보 (${totalExtra}개)", 12, ACCENT_TEXT, bold = true),
                10,
            )
            appendCards(vectorPicks)
        } else {
            appendCards(shown)
        }
        val remaining = recommendations.size - shown.size
        if (remaining > 0) {
            val step = minOf(RESULT_PAGE_STEP, remaining)
            column.addSpaced(
                button("➕ 후보 ${step}개 더 보기 (${shown.size}/${recommendations.size})") {
                    visibleResultLimit += RESULT_PAGE_STEP
                    renderResults()
                },
                8,
            )
        }
        retrievalStats?.let { column.addSpaced(label(it, 11, MUTED_COLOR), 6) }
        recommendationNotice?.let { column.addSpaced(label(it, 12, MUTED_COLOR), 4) }
    }

    private fun buildCandidateCard(recommendation: IconRecommendation, wide: Boolean): View {
        val item = recommendation.item
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD_COLOR, 12)
        }
        val face = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(if (wide) 4 else 8), dp(8), dp(if (wide) 4 else 8))
            isFocusable = true
            setOnClickListener {
                copyRecommendation(recommendation, reactionOptions.getOrNull(selectedReactionIndex)?.label)
            }
        }
        val thumbSize = if (wide) 64 else 60
        face.addView(buildThumbnail(item, thumbSize), LinearLayout.LayoutParams(dp(thumbSize), dp(thumbSize)).apply {
            marginEnd = dp(8)
        })
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = if (item.ocrCaption.isBlank()) item.title else "${item.title} · \"${item.ocrCaption}\""
        details.addView(label(title, if (wide) 13 else 14, bold = true).apply {
            maxLines = if (wide) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
        })
        val location = buildString {
            if (!wide) append("📍 ")
            append(item.packName)
            if (!wide && recommendation.gridLocationLabel.isNotBlank()) append(" · ${recommendation.gridLocationLabel}")
        }
        details.addSpaced(label(location, 12, ACCENT_TEXT, bold = true).apply {
            maxLines = if (wide) 1 else 2
            ellipsize = TextUtils.TruncateAt.END
        }, 2)
        val score = "${(recommendation.score * 100).roundToInt()}%"
        val badge = if (recommendation.isAiPowered) "AI" else "Vector"
        val reason = if (wide || recommendation.reason.isBlank()) "" else " · ${recommendation.reason}"
        details.addSpaced(label("$badge $score$reason", 12, MUTED_COLOR), 2)
        face.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(face, LinearLayout.LayoutParams(-1, -2))

        face.setOnLongClickListener {
            val wasOpen = openCardActions?.parent === card
            closeCardActions()
            if (!wasOpen) {
                val actions = buildCardActions(item)
                card.addView(actions, LinearLayout.LayoutParams(-1, -2))
                openCardActions = actions
                actions.post { actions.requestRectangleOnScreen(Rect(0, 0, actions.width, actions.height)) }
            }
            true
        }
        return card
    }

    private fun buildThumbnail(item: DcConItem, size: Int): ImageView = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = rounded(PANEL_COLOR, if (size == 32) 7 else 10)
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        this@FloatingOverlayService.imageLoader.enqueue(
            ImageRequest.Builder(this@FloatingOverlayService)
                .data(item.imageUri)
                .size(dp(size))
                .fallback(android.R.drawable.ic_menu_gallery)
                .error(android.R.drawable.ic_menu_gallery)
                .target(this)
                .build(),
        )
    }

    private fun buildCardActions(item: DcConItem): LinearLayout = LinearLayout(this).apply {
        setPadding(dp(4), 0, dp(4), dp(4))
        fun addAction(title: String, weight: Float, action: () -> Unit) {
            val view = button(title) {
                closeCardActions()
                action()
            }.apply {
                minimumHeight = dp(36)
                textSize = 11f
                setPadding(dp(2), 0, dp(2), 0)
                background = rounded(PANEL_COLOR, 8)
            }
            addView(view, LinearLayout.LayoutParams(0, -2, weight).apply { marginEnd = dp(3) })
        }
        addAction("🔍 비슷한 콘", 1.2f) { findSimilarToIcon(item) }
        addAction("🙈 콘 제외", 1f) { muteRecommendation(item, entirePack = false) }
        addAction("🚫 팩 제외", 1f) { muteRecommendation(item, entirePack = true) }
        addView(button("✕", click = ::closeCardActions).apply {
            minimumHeight = dp(36)
            setPadding(0, 0, 0, 0)
            contentDescription = "후보 메뉴 닫기"
            background = rounded(PANEL_COLOR, 8)
        }, LinearLayout.LayoutParams(dp(30), -2))
    }

    private fun closeCardActions() {
        openCardActions?.let { (it.parent as? LinearLayout)?.removeView(it) }
        openCardActions = null
    }

    private fun setOverlayFocusable(focusable: Boolean) {
        if (overlayFocusable == focusable) return
        overlayFocusable = focusable
        val root = overlay ?: return
        windowParams.flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (root.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(root, windowParams) }
        }
    }

    private fun releaseKeyboardFocus() {
        searchInput?.let { field ->
            getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
        }
        setOverlayFocusable(false)
    }

    private fun submitDirectSearch(raw: String) {
        val trimmed = raw.trim()
        releaseKeyboardFocus()
        if (trimmed.isEmpty()) {
            directSearchQuery = ""
            recommend()
            return
        }
        directSearchQuery = trimmed
        clearSearchButton?.visibility = View.VISIBLE
        searchDirectEmbedding(trimmed)
    }

    private fun searchDirectEmbedding(query: String) {
        request?.cancel()
        postSwitchJob?.cancel()
        clearResults()
        val bridge = DcInsideContextBus.recommendationBridge
        if (bridge == null) {
            status = "검색 기능을 준비 중입니다"
            renderReactionChips()
            renderResults()
            return
        }
        status = "⚡ '${query.take(24)}' 임베딩 검색 중…"
        renderReactionChips()
        renderResults()
        request = scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    bridge.searchByEmbedding(query, topK = VECTOR_POOL_LIMIT)
                }
                visibleResultLimit = INITIAL_RESULT_PAGE
                recommendations = result.recommendations.filterNot(::isMuted)
                retrievalStats = result.retrievalStats
                recommendationNotice = result.fallbackNotice
                status = if (recommendations.isEmpty()) "'$query'와 일치하는 디시콘이 없습니다" else ""
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Direct embedding search failed", error)
                status = "임베딩 검색에 실패했습니다"
            }
            renderReactionChips()
            renderResults()
            resultsScroll?.scrollTo(0, 0)
        }
    }

    private fun findSimilarToIcon(item: DcConItem) {
        val bridge = DcInsideContextBus.recommendationBridge ?: return
        request?.cancel()
        postSwitchJob?.cancel()
        releaseKeyboardFocus()
        clearResults()
        status = "🔍 '${item.title}'와 비슷한 콘 찾는 중…"
        renderReactionChips()
        renderResults()
        resultsScroll?.scrollTo(0, 0)

        request = scope.launch {
            try {
                val result = withContext(Dispatchers.Default) { bridge.findSimilarIcons(item.id, topK = VECTOR_POOL_LIMIT) }
                visibleResultLimit = INITIAL_RESULT_PAGE
                recommendations = result.recommendations.filterNot(::isMuted)
                recommendationNotice = result.fallbackNotice
                retrievalStats = result.retrievalStats
                status = result.errorMessage ?: if (recommendations.isEmpty()) {
                    "'${item.title}'와 비슷한 콘을 찾지 못했습니다"
                } else {
                    "🔍 '${item.title}'와 비슷한 콘"
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Similar DCCon search failed", error)
                status = "비슷한 콘을 불러오지 못했습니다"
            }
            renderResults()
        }
    }

    private fun isMuted(recommendation: IconRecommendation): Boolean =
        recommendation.item.id in mutedIconIds || recommendation.item.packName.trim().lowercase() in mutedPackNames

    private fun muteRecommendation(item: DcConItem, entirePack: Boolean) {
        val bridge = DcInsideContextBus.recommendationBridge ?: return
        val packKey = item.packName.trim().lowercase()
        if (entirePack) mutedPackNames.add(packKey) else mutedIconIds.add(item.id)
        val activeId = reactionOptions.getOrNull(selectedReactionIndex)?.id
        prefetchedRecommendation = null
        reactionOptions = visibleReactionOptions(reactionOptions)
        selectedReactionIndex = reactionOptions.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
        recommendations = reactionOptions.getOrNull(selectedReactionIndex)?.recommendations
            ?: recommendations.filterNot(::isMuted)
        if (recommendations.isEmpty() && status.isBlank()) status = EMPTY_CANDIDATES
        if (DcInsideContextBus.prefetchedTopIcon.value?.let(::isMuted) == true) setPrefetchedIcon(null)
        renderReactionChips()
        renderResults()

        scope.launch {
            try {
                withContext(Dispatchers.Default) {
                    if (entirePack) bridge.mutePack(item.packName) else bridge.muteIcon(item.id)
                }
                val message = if (entirePack) "'${item.packName}' 팩 추천에서 제외됨" else "'${item.title}' 추천에서 제외됨"
                Toast.makeText(this@FloatingOverlayService, message, Toast.LENGTH_SHORT).show()
                val activePrefetch = prefetchJob
                request?.join()
                activePrefetch?.join()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not mute DCCon candidates", error)
                Toast.makeText(this@FloatingOverlayService, "추천 제외를 저장하지 못했습니다", Toast.LENGTH_SHORT).show()
            } finally {
                if (entirePack) mutedPackNames.remove(packKey) else mutedIconIds.remove(item.id)
            }
        }
    }

    private fun recommendFromScreenshot() {
        val root = overlay ?: return
        val previousRequest = request
        previousRequest?.cancel()
        postSwitchJob?.cancel()
        releaseKeyboardFocus()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            recommend(captureFallback = "화면 캡처에는 Android 11 이상이 필요해요. 텍스트로 추천합니다.")
            return
        }
        val capturer = DcInsideContextBus.screenCapturer
        if (capturer == null) {
            recommend(captureFallback = "접근성 서비스가 연결되지 않아 텍스트로 추천합니다. 접근성 → 설치된 앱에서 디시콘 AI 추천을 켜 주세요. 이미 켜져 있으면 껐다가 다시 켜 주세요.")
            return
        }
        request = scope.launch {
            previousRequest?.join()
            root.visibility = View.INVISIBLE
            val screenshot = try {
                delay(140)
                capturer.captureScreenshotsBase64()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not capture the DCInside screenshot", error)
                emptyList()
            } finally {
                root.visibility = View.VISIBLE
            }
            request = null
            if (screenshot.isEmpty()) {
                recommend(captureFallback = "디시 화면을 캡처하지 못해 텍스트로 추천합니다. 게시글을 화면에 띄운 뒤 다시 시도해 주세요.")
            } else {
                Log.d(TAG, "Captured ${screenshot.size} frame(s) for recommendation")
                recommend(screenshotsBase64 = screenshot)
            }
        }
    }

    private suspend fun captureContext(): ScreenContext = try {
        DcInsideContextBus.contextCapturer?.captureNow() ?: DcInsideContextBus.latestContext.value
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(TAG, "Could not refresh the screen context", error)
        DcInsideContextBus.latestContext.value
    }

    private fun recommend(screenshotsBase64: List<String> = emptyList(), captureFallback: String? = null) {
        request?.cancel()
        postSwitchJob?.cancel()
        releaseKeyboardFocus()
        if (directSearchQuery.isNotBlank()) searchInput?.setText("")
        directSearchQuery = ""
        clearSearchButton?.visibility = View.GONE
        clearResults()
        screenshotNotice = captureFallback
        val bridge = DcInsideContextBus.recommendationBridge
        if (bridge == null) {
            status = "추천 기능을 준비 중입니다"
            renderReactionChips()
            renderResults()
            return
        }
        val moodHint = mood
        val visionStatus = "👁️ 화면 짤·상대 콘 분석 중…"
        status = if (screenshotsBase64.isEmpty()) "⚡ 화면 맥락 확인 중…" else visionStatus
        renderReactionChips()
        renderResults()
        request = scope.launch {
            val captured = captureContext()
            if (!captured.hasContent() && screenshotsBase64.isEmpty()) {
                lastRecommendedPostKey = ""
                status = OPEN_POST_PROMPT
                renderResults()
                return@launch
            }
            val context = captured.copy(userMoodHint = moodHint)
            contextLabel?.text = context.summaryText()
            lastRecommendedPostKey = contextSwitchKey(context)

            if (screenshotsBase64.isEmpty() && moodHint.isBlank()) {
                val cached = bridge.getCachedRecommendation(context, topK = AI_RECOMMENDATION_TOP_K)
                    ?: prefetchedRecommendation?.takeIf {
                        DcInsideContextBus.backgroundPrefetchEnabled && it.settings == settings &&
                            it.context.copy(capturedAt = context.capturedAt) == context
                    }?.result
                if (cached != null) {
                    DcInsideContextBus.recordOverlayRecommendation(context, cached)
                    displayRecommendations(cached)
                    val local = loadLocalRecommendations(bridge, context)
                    if (local != null) {
                        addVectorCandidates(local.recommendations)
                        if (status == EMPTY_CANDIDATES && recommendations.isNotEmpty()) status = ""
                        renderReactionChips()
                        renderResults()
                    }
                    return@launch
                }
            }

            status = if (screenshotsBase64.isEmpty()) "⚡ 로컬 디시콘 찾는 중…" else visionStatus
            renderResults()
            val fast = loadLocalRecommendations(bridge, context)
            val localVectorPool = fast?.recommendations.orEmpty()
            val refining = if (screenshotsBase64.isEmpty()) "✨ ChatGPT 정밀 예상 반응 분석 중…" else visionStatus
            if (fast != null && (fast.reactionOptions.isNotEmpty() || localVectorPool.isNotEmpty())) {
                displayRecommendations(fast, localVectorPool.takeIf { it.size > 3 }.orEmpty(), refining)
            } else {
                status = refining
                renderResults()
            }

            try {
                val result = withContext(Dispatchers.Default) {
                    bridge.recommendForContext(
                        context,
                        topK = AI_RECOMMENDATION_TOP_K,
                        screenshotsBase64 = screenshotsBase64,
                    )
                }
                DcInsideContextBus.recordOverlayRecommendation(context, result)
                displayRecommendations(result, localVectorPool)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Recommendation failed", error)
                if (recommendations.isEmpty()) status = "추천을 불러오지 못했습니다" else status = ""
                renderResults()
            }
        }
    }

    private suspend fun loadLocalRecommendations(bridge: DcConRecommendationBridge, context: ScreenContext): RecommendationResult? =
        try {
            val started = SystemClock.uptimeMillis()
            withContext(Dispatchers.Default) { bridge.recommendLocalFast(context, topK = VECTOR_POOL_LIMIT) }.also {
                Log.d(TAG, "Local recommendation took ${SystemClock.uptimeMillis() - started}ms")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Local recommendation failed", error)
            null
        }

    private fun displayRecommendations(
        result: RecommendationResult,
        localVectorPool: List<IconRecommendation> = emptyList(),
        loadingStatus: String? = null,
    ) {
        selectedReactionIndex = 0
        visibleResultLimit = INITIAL_RESULT_PAGE
        reactionOptions = visibleReactionOptions(result.reactionOptions)
        recommendations = reactionOptions.firstOrNull()?.recommendations ?: result.recommendations.filterNot(::isMuted)
        addVectorCandidates(localVectorPool)
        recommendationNotice = result.fallbackNotice
        retrievalStats = result.retrievalStats
        status = loadingStatus ?: result.errorMessage ?: if (recommendations.isEmpty()) EMPTY_CANDIDATES else ""
        renderReactionChips()
        renderResults()
        resultsScroll?.scrollTo(0, 0)
    }

    private fun visibleReactionOptions(options: List<ReactionOption>): List<ReactionOption> = options.mapNotNull { option ->
        val visible = option.recommendations.filterNot(::isMuted)
        if (visible.isEmpty() && option.suggestedReply.isBlank()) null else option.copy(recommendations = visible)
    }

    private fun addVectorCandidates(pool: List<IconRecommendation>) {
        val visible = pool.filterNot(::isMuted)
        if (visible.isEmpty() || reactionOptions.any { it.id == "local_more" }) return
        if (reactionOptions.isEmpty() && recommendations.isNotEmpty()) {
            reactionOptions = listOf(ReactionOption("recommended", "추천", "", recommendations))
        }
        reactionOptions = reactionOptions + ReactionOption(
            id = "local_more",
            label = "벡터 후보 ${visible.size}",
            subtitle = "온디바이스 임베딩 유사도 상위 ${visible.size}개",
            recommendations = visible,
        )
        if (reactionOptions.size == 1) recommendations = visible
    }

    private fun copyRecommendation(recommendation: IconRecommendation, reactionLabel: String? = null) {
        val item = recommendation.item
        val location = recommendation.gridLocationLabel.ifBlank { item.title }
        prefetchedRecommendation = null
        clearHighlight()
        collapsePanel()

        scope.launch {
            try {
                DcInsideContextBus.recommendationBridge?.recordIconUsed(item.id, reactionLabel)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not record DCCon usage", error)
            }
        }

        val navigator = DcInsideContextBus.trayNavigator
        if (navigator == null) {
            Toast.makeText(
                this,
                "📍 ${item.packName} — $location (접근성 활성화 시 자동 탐색 가능)",
                Toast.LENGTH_LONG,
            ).show()
            return
        }

        locateJob?.cancel()
        Toast.makeText(this, "🔎 '${item.packName}' 팩 찾는 중…", Toast.LENGTH_SHORT).show()
        locateJob = scope.launch {
            val pill = overlay
            pill?.visibility = View.INVISIBLE
            try {
                val outcome = navigator.locateInTray(
                    TrayLocateRequest(
                        packName = item.packName,
                        indexInPack = recommendation.indexInPack,
                        title = item.title,
                        locationLabel = location,
                        packageIdx = item.dcConPackageIdx,
                    ),
                )
                val highlight = outcome.highlight
                val shown = highlight != null && showIconHighlight(highlight, recommendation.indexInPack + 1)
                Log.d(TAG, "Highlight selection index=${recommendation.indexInPack} located=${highlight != null} shown=$shown")
                if (!shown) Toast.makeText(this@FloatingOverlayService, outcome.message, Toast.LENGTH_LONG).show()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Tray navigation failed", error)
                Toast.makeText(
                    this@FloatingOverlayService,
                    "📍 ${item.packName} — $location",
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                if (pillHiddenByHighlight !== pill) pill?.visibility = View.VISIBLE
            }
        }
    }

    private suspend fun showIconHighlight(highlight: TrayHighlight, stickerNumber: Int): Boolean {
        clearHighlight()
        val targetRect = highlight.bounds
        if (!Settings.canDrawOverlays(this) || targetRect.isEmpty) return false
        val checkedVersion = DcInsideContextBus.trayMotionVersion.value
        if (!withContext(Dispatchers.Default) { highlight.isCurrent() }) return false

        val badgeHeight = dp(24)
        val pad = dp(4)
        val container = FrameLayout(this)

        val borderView = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.argb(44, 0, 229, 255))
                setStroke(dp(4), Color.rgb(0, 229, 255))
                cornerRadius = dp(12).toFloat()
            }
        }
        container.addView(
            borderView,
            FrameLayout.LayoutParams(targetRect.width() + pad * 2, targetRect.height() + pad * 2).apply {
                topMargin = badgeHeight
            },
        )

        val badge = TextView(this).apply {
            text = "추천 · ${stickerNumber}번"
            textSize = 11f
            setTextColor(Color.rgb(12, 24, 36))
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = rounded(Color.rgb(0, 229, 255), 10)
        }
        container.addView(
            badge,
            FrameLayout.LayoutParams(-2, badgeHeight).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            },
        )

        val params = WindowManager.LayoutParams(
            targetRect.width() + pad * 2,
            targetRect.height() + pad * 2 + badgeHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = (targetRect.left - pad).coerceAtLeast(0)
            y = (targetRect.top - pad - badgeHeight).coerceAtLeast(0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                alpha = getSystemService(android.hardware.input.InputManager::class.java)
                    .maximumObscuringOpacityForTouch
            }
            title = "디시콘 위치 표시"
        }

        return try {
            windowManager.addView(container, params)
            highlightOverlay = container
            overlay?.let { pill ->
                val origin = IntArray(2)
                pill.getLocationOnScreen(origin)
                val pillBounds = Rect(origin[0], origin[1], origin[0] + pill.width, origin[1] + pill.height)
                val highlightBounds = Rect(params.x, params.y, params.x + params.width, params.y + params.height)
                if (Rect.intersects(pillBounds, highlightBounds)) {
                    pill.visibility = View.INVISIBLE
                    pillHiddenByHighlight = pill
                }
            }
            highlightJob = scope.launch {
                val motionWatcher = launch {
                    // RecyclerView can deliver a final scroll event after the cells have stopped.
                    DcInsideContextBus.trayMotionVersion.first { version ->
                        version != checkedVersion && !withContext(Dispatchers.Default) { highlight.isCurrent() }
                    }
                    Log.d(TAG, "Highlight target moved from $targetRect")
                    clearHighlight()
                }
                for (step in 0 until 13) {
                    delay(500L)
                    // Closing the picker or changing layout can also invalidate a box without scrolling.
                    if (!withContext(Dispatchers.Default) { highlight.isCurrent() }) {
                        Log.d(TAG, "Highlight target no longer visible at $targetRect")
                        break
                    }
                }
                motionWatcher.cancel()
                clearHighlight()
            }
            true
        } catch (error: Exception) {
            Log.w(TAG, "Could not show highlight overlay", error)
            false
        }
    }

    private fun clearHighlight() {
        highlightJob?.cancel()
        highlightJob = null
        highlightOverlay?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        highlightOverlay = null
        pillHiddenByHighlight?.visibility = View.VISIBLE
        pillHiddenByHighlight = null
    }

    private fun isWideDisplay(): Boolean = availableSize().x >= dp(540)

    private fun panelWidth(): Int {
        val width = availableSize().x
        val wide = width >= dp(540)
        return minOf(dp(if (wide) 540 else 350), width - dp(if (wide) 24 else 16)).coerceAtLeast(1)
    }

    private fun panelHeightLimit(): Int = minOf(
        dp(if (isWideDisplay()) 640 else 580),
        availableSize().y - dp(16),
    ).coerceAtLeast(1)

    private fun reposition(height: Int) {
        val available = availableSize()
        val margin = dp(8)
        windowParams.x = if (rightEdge) (available.x - windowParams.width - margin).coerceAtLeast(0) else margin
        val range = (available.y - height - margin * 2).coerceAtLeast(0)
        windowParams.y = margin + (range * verticalFraction).roundToInt()
        updatePosition()
    }

    private fun updatePosition() {
        val root = overlay ?: return
        if (root.isAttachedToWindow) windowManager.updateViewLayout(root, windowParams)
    }

    private fun availableSize(): Point {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            return Point(
                metrics.bounds.width() - insets.left - insets.right,
                metrics.bounds.height() - insets.top - insets.bottom,
            )
        }
        @Suppress("DEPRECATION")
        return Point().also { windowManager.defaultDisplay.getSize(it) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        locateJob?.cancel()
        releaseKeyboardFocus()
        clearHighlight()
        overlay?.post { renderOverlay() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun label(value: String, size: Int, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(value: String, selected: Boolean = false, click: () -> Unit): TextView =
        label(value, 13, if (selected) ACCENT_INK else Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(10), 0, dp(10), 0)
            background = rounded(if (selected) ACCENT_COLOR else CARD_COLOR, 20)
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: android.view.accessibility.AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                }
            }
            setOnClickListener { click() }
        }

    private fun LinearLayout.addSpaced(view: View, margin: Int) {
        addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(margin) })
    }

    override fun onBind(intent: Intent?): IBinder = AutomaticStartBinder()

    private inner class AutomaticStartBinder : Binder() {
        fun startWhenVisible(finish: () -> Unit) {
            scope.launch {
                try {
                    if (!shouldAutoShow()) return@launch
                    showOverlay()
                    // Android 15 counts the overlay once WindowManager has drawn it.
                    repeat(10) {
                        delay(100)
                        val root = overlay ?: return@launch
                        if (!shouldAutoShow()) {
                            hideOverlay()
                            return@launch
                        }
                        if (foregroundStarted ||
                            (root.isShown && root.width > 0 && requestStart(this@FloatingOverlayService, ACTION_AUTO_SHOW))
                        ) return@launch
                    }
                    hideOverlay()
                    Log.w(TAG, "Could not start a foreground overlay from DCInside")
                } finally {
                    finish()
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        hideOverlay()
        DcInsideContextBus.setOverlayRunning(false)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DcConOverlay"
        private const val OPEN_POST_PROMPT = "디시인사이드에서 글을 열어 주세요."
        private const val AI_RECOMMENDATION_TOP_K = 8
        private const val INITIAL_RESULT_PAGE = 24
        private const val RESULT_PAGE_STEP = 24
        private const val VECTOR_POOL_LIMIT = 80
        private const val CHANNEL_ID = "dccon_overlay_channel"
        private const val NOTIFICATION_ID = 901
        private const val ACTION_SHOW = "com.dccon.aihelper.overlay.SHOW"
        private const val ACTION_HIDE = "com.dccon.aihelper.overlay.HIDE"
        private const val ACTION_AUTO_SHOW = "com.dccon.aihelper.overlay.AUTO_SHOW"
        private const val EMPTY_CANDIDATES = "표시할 후보가 없습니다"
        private val PANEL_COLOR = Color.rgb(23, 27, 36)
        private val CARD_COLOR = Color.rgb(39, 46, 59)
        private val REPLY_COLOR = Color.rgb(42, 61, 84)
        private val MUTED_COLOR = Color.rgb(193, 202, 217)
        private val ACCENT_TEXT = Color.rgb(186, 218, 255)
        private val ACCENT_COLOR = Color.rgb(165, 208, 255)
        private val ACCENT_INK = Color.rgb(17, 35, 58)
        private var automaticConnection: ServiceConnection? = null

        fun start(context: Context) {
            if (Settings.canDrawOverlays(context) && !requestStart(context, ACTION_SHOW)) {
                Log.w(TAG, "Foreground overlay start was denied")
            }
        }

        fun stop(context: Context) {
            cancelAutomaticStart(context)
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }

        fun setVisible(context: Context, visible: Boolean) {
            if (visible) {
                start(context)
            } else {
                cancelAutomaticStart(context)
                if (DcInsideContextBus.isOverlayRunning.value) {
                    context.startService(Intent(context, FloatingOverlayService::class.java).setAction(ACTION_HIDE))
                }
            }
        }

        private fun cancelAutomaticStart(context: Context) {
            val connection = automaticConnection ?: return
            automaticConnection = null
            context.applicationContext.unbindService(connection)
        }

        internal fun showAutomatically(context: Context) {
            if (automaticConnection != null || requestStart(context, ACTION_AUTO_SHOW)) return
            val app = context.applicationContext
            val intent = Intent(app, FloatingOverlayService::class.java)
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (automaticConnection !== this) return
                    (service as AutomaticStartBinder).startWhenVisible {
                        // Let the binder coroutine finish before unbinding its service.
                        Handler(Looper.getMainLooper()).post {
                            if (automaticConnection === this) cancelAutomaticStart(app)
                        }
                    }
                }

                override fun onServiceDisconnected(name: ComponentName) = Unit

                override fun onBindingDied(name: ComponentName) {
                    if (automaticConnection === this) cancelAutomaticStart(app)
                }
            }
            if (app.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                automaticConnection = connection
            }
        }

        private fun shouldAutoShow() = DcInsideContextBus.autoShowOverlayEnabled &&
            DcInsideContextBus.isDcInsideForeground.value

        private fun requestStart(context: Context, action: String): Boolean = try {
            context.startForegroundService(Intent(context, FloatingOverlayService::class.java).setAction(action))
            true
        } catch (_: IllegalStateException) {
            false
        } catch (error: SecurityException) {
            Log.w(TAG, "Foreground overlay permission unavailable", error)
            false
        }
    }
}
