package com.dccon.aihelper.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dccon.aihelper.DCConApplication
import com.dccon.aihelper.ai.DcConContactSheetIndexer
import com.dccon.aihelper.data.DcconSyncSummary
import com.dccon.aihelper.data.OwnedDcconPack
import com.dccon.aihelper.model.AppSettings
import com.dccon.aihelper.model.ChatGptAuthState
import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.EmbeddingModelStatus
import com.dccon.aihelper.model.RecommendationResult
import com.dccon.aihelper.model.ScreenContext
import com.dccon.aihelper.service.DcInsideContextBus
import com.dccon.aihelper.service.PackOrderCache
import com.dccon.aihelper.service.PackThumbnailStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AccountPackPickerState(
    val cookieHeader: String,
    val packs: List<OwnedDcconPack>,
    val unavailablePackageCount: Int,
    val ownedPackageIds: Set<String>,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DCConApplication

    val icons: StateFlow<List<DcConItem>> = app.repository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val authState: StateFlow<ChatGptAuthState> = app.authManager.authState
    val settings: StateFlow<AppSettings> = app.tokenStore.settings
    val embeddingStatus: StateFlow<EmbeddingModelStatus> = app.embeddingEngine.status
    val mutedIconIds: StateFlow<Set<Long>> = app.tasteStore.mutedIconIds
    val mutedPackNames: StateFlow<Set<String>> = app.tasteStore.mutedPackNames
    val extAgentHostId: String get() = app.tokenStore.extAgentHostId

    val latestContext: StateFlow<ScreenContext> = DcInsideContextBus.latestContext
    val isDcInsideForeground: StateFlow<Boolean> = DcInsideContextBus.isDcInsideForeground
    val isAccessibilityConnected: StateFlow<Boolean> = DcInsideContextBus.isAccessibilityConnected
    val latestOverlayRecommendation = DcInsideContextBus.latestOverlayRecommendation
    val isOverlayRunning: StateFlow<Boolean> = DcInsideContextBus.isOverlayRunning

    private val _recommendationResult = MutableStateFlow<RecommendationResult?>(null)
    val recommendationResult: StateFlow<RecommendationResult?> = _recommendationResult.asStateFlow()

    private val _isRecommending = MutableStateFlow(false)
    val isRecommending: StateFlow<Boolean> = _isRecommending.asStateFlow()

    private val _libraryEmbeddingResults = MutableStateFlow<RecommendationResult?>(null)
    val libraryEmbeddingResults: StateFlow<RecommendationResult?> = _libraryEmbeddingResults.asStateFlow()

    private val _isLibraryEmbeddingSearching = MutableStateFlow(false)
    val isLibraryEmbeddingSearching: StateFlow<Boolean> = _isLibraryEmbeddingSearching.asStateFlow()

    private val _descriptionProgress = MutableStateFlow<String?>(null)
    val descriptionProgress: StateFlow<String?> = _descriptionProgress.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _accountSyncReport = MutableStateFlow<String?>(null)
    val accountSyncReport: StateFlow<String?> = _accountSyncReport.asStateFlow()

    private val _accountPackPicker = MutableStateFlow<AccountPackPickerState?>(null)
    val accountPackPicker: StateFlow<AccountPackPickerState?> = _accountPackPicker.asStateFlow()

    private val _queuedReanalyzeIds = MutableStateFlow<Set<Long>>(emptySet())
    val queuedReanalyzeIds: StateFlow<Set<Long>> = _queuedReanalyzeIds.asStateFlow()

    private var indexingJob: Job? = null
    private var reanalyzeQueueJob: Job? = null
    private val reanalyzeQueue = ArrayDeque<DcConItem>()
    private var activeReanalyzeId: Long? = null
    private var librarySearchJob: Job? = null

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun dismissAccountSyncReport() {
        _accountSyncReport.value = null
    }

    fun dismissAccountPackPicker() {
        _accountPackPicker.value = null
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun startChatGptSignIn(activityContext: Context) {
        app.authManager.startSignIn(activityContext)
    }

    fun cancelChatGptSignIn() {
        app.authManager.cancelInProgressAuth()
    }

    fun signOutChatGpt() {
        app.authManager.signOut()
        showMessage("ChatGPT 로그아웃 완료")
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val before = app.tokenStore.settings.value
        app.tokenStore.updateSettings(transform)
        val after = app.tokenStore.settings.value
        if (before.userPersona != after.userPersona ||
            before.modelName != after.modelName ||
            before.serviceTier != after.serviceTier || before.reasoningEffort != after.reasoningEffort
        ) {
            app.recommender.clearCache()
        }
    }

    fun downloadEmbeddingModel() {
        viewModelScope.launch {
            val ok = app.embeddingEngine.downloadAndInitializeModel()
            if (ok) {
                showMessage("온디바이스 임베딩 모델(EmbeddingGemma) 준비 완료! 이제 로컬 벡터 생성이 가능합니다.")
            } else {
                showMessage(app.embeddingEngine.status.value.errorMessage ?: "모델 다운로드 실패")
            }
        }
    }

    fun cancelIndexing() {
        indexingJob?.cancel()
        indexingJob = null
        reanalyzeQueueJob?.cancel()
        reanalyzeQueueJob = null
        reanalyzeQueue.clear()
        activeReanalyzeId = null
        _queuedReanalyzeIds.value = emptySet()
        _descriptionProgress.value = null
        showMessage("인덱싱을 중지했습니다. 완료된 항목은 캐시되어 유지됩니다.")
    }

    fun saveIcon(item: DcConItem) {
        viewModelScope.launch {
            val isNew = item.id == 0L
            val savedId = app.repository.save(item)
            var current = item.copy(id = savedId)

            if (!current.isSemanticallyIndexed && current.description.isBlank() && !current.imageUri.isNullOrBlank()) {
                val hasToken = app.authManager.getValidAccessToken()?.isNotBlank() == true
                if (hasToken) {
                    _descriptionProgress.value = "'${current.title}' 비전 시맨틱 분석 중..."
                    try {
                        val batchRes = app.contactSheetIndexer.indexBatch(listOf(current))
                        val enriched = batchRes.updatedItems.firstOrNull()
                        if (enriched != null && enriched.description.isNotBlank()) {
                            app.repository.save(enriched)
                            current = enriched
                        }
                    } finally {
                        _descriptionProgress.value = null
                    }
                }
            }

            _descriptionProgress.value = "'${current.title}' 임베딩 벡터 갱신 중..."
            val embedded = try {
                app.embeddingEngine.initializeIfModelExists()
                embedAndPersistIfReady(current)
            } finally {
                _descriptionProgress.value = null
            }
            app.recommender.clearCache()
            val baseMsg = if (isNew) "'${current.title}' 디시콘이 추가되었습니다." else "'${current.title}' 수정 완료"
            val suffix = if (embedded) " · 임베딩 벡터 갱신됨" else ""
            showMessage("$baseMsg$suffix")
        }
    }

    fun deleteIcon(item: DcConItem) {
        viewModelScope.launch {
            app.repository.delete(item.id)
            app.vectorStore.remove(item.id)
            app.embeddingEngine.updateIndexedCount(app.vectorStore.size)
            app.recommender.clearCache()
            showMessage("'${item.title}' 삭제됨")
        }
    }

    fun deleteIconsBatch(itemsToDelete: List<DcConItem>, packCount: Int) {
        val ids = itemsToDelete.map { it.id }.distinct()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            app.repository.deleteByIds(ids)
            for (id in ids) {
                app.vectorStore.remove(id)
            }
            app.embeddingEngine.updateIndexedCount(app.vectorStore.size)
            app.recommender.clearCache()
            val label = if (packCount == 1) {
                "'${itemsToDelete.first().packName}' 팩 (${ids.size}개) 삭제됨"
            } else {
                "${packCount}개 팩 (디시콘 ${ids.size}개) 삭제됨"
            }
            showMessage(label)
        }
    }

    fun toggleFavorite(item: DcConItem) {
        viewModelScope.launch {
            app.repository.toggleFavorite(item.id, !item.favorite)
        }
    }

    fun recordIconUsed(item: DcConItem, reactionLabel: String? = null) {
        viewModelScope.launch {
            app.repository.recordUsage(item.id)
            app.tasteStore.recordSelection(item, reactionLabel)
        }
    }

    fun muteIcon(item: DcConItem) {
        app.tasteStore.muteIcon(item.id)
        app.recommender.clearCache()
        showMessage("'${item.title}' 추천에서 제외했습니다.")
    }

    fun unmuteIcon(iconId: Long) {
        app.tasteStore.unmuteIcon(iconId)
        app.recommender.clearCache()
    }

    fun mutePack(packName: String) {
        app.tasteStore.mutePack(packName)
        app.recommender.clearCache()
        showMessage("'$packName' 팩을 추천에서 제외했습니다.")
    }

    fun unmutePack(packName: String) {
        app.tasteStore.unmutePack(packName)
        app.recommender.clearCache()
        showMessage("'$packName' 팩 제외 해제됨")
    }

    fun clearAllMutes() {
        app.tasteStore.clearAllMutes()
        app.recommender.clearCache()
        showMessage("모든 추천 제외 항목을 복구했습니다.")
    }

    fun clearTrayPositionCaches() {
        DcInsideContextBus.trayCacheClearer?.invoke() ?: run {
            PackOrderCache(app).clear()
            PackThumbnailStore(app).clear()
        }
        app.recommender.clearCache()
        showMessage("트레이 팩 위치·썸네일 캐시를 초기화했습니다. 다음 탐색 시 최신 위치로 다시 학습합니다.")
    }

    fun resyncPackPositions() {
        if (_descriptionProgress.value != null) return
        indexingJob = viewModelScope.launch {
            val allItems = app.repository.getAll()
            val packageIds = allItems
                .sortedBy { it.id }
                .mapNotNull { it.dcConPackageIdx?.trim()?.takeIf(String::isNotEmpty) }
                .distinct()
            if (packageIds.isEmpty()) {
                showMessage("재동기화할 디시콘 팩 번호가 없습니다.")
                return@launch
            }
            var refreshedPacks = 0
            var addedCount = 0
            try {
                packageIds.forEachIndexed { idx, pkgId ->
                    coroutineContext.ensureActive()
                    _descriptionProgress.value = "팩 순서 재동기화 중 (${idx + 1}/${packageIds.size})..."
                    runCatching {
                        val latest = app.dcconFetcher.fetchPackageByIdx(pkgId)
                        if (latest.isNotEmpty()) {
                            val merged = app.repository.mergeSyncedItems(latest, replaceExisting = false)
                            refreshedPacks++
                            addedCount += merged.addedIds.size
                        }
                    }
                }
                DcInsideContextBus.trayCacheClearer?.invoke() ?: run {
                    PackOrderCache(app).clear()
                    PackThumbnailStore(app).clear()
                }
                app.recommender.clearCache()
                val extra = if (addedCount > 0) " (신규 콘 ${addedCount}개 추가)" else ""
                showMessage("${refreshedPacks}/${packageIds.size}개 팩 순서·트레이 캐시를 최신화했습니다$extra.")
            } finally {
                _descriptionProgress.value = null
                indexingJob = null
            }
        }
    }

    fun exportIconsJson(onResult: (String) -> Unit) {
        viewModelScope.launch {
            val json = app.repository.exportJson()
            onResult(json)
        }
    }

    fun importIconsJson(json: String) {
        viewModelScope.launch {
            try {
                val count = app.repository.importJson(json)
                showMessage("${count}개의 디시콘을 가져왔습니다.")
            } catch (e: Exception) {
                showMessage("JSON 형식이 올바르지 않습니다: ${e.message}")
            }
        }
    }

    fun generateDescriptionForPreview(
        item: DcConItem,
        onComplete: (description: String?, error: String?) -> Unit,
    ) {
        viewModelScope.launch {
            val result = app.visionDescriber.generateDescription(item)
            onComplete(result.description, result.errorMessage)
        }
    }

    fun generateAndCacheSingleDescription(item: DcConItem) {
        reanalyzeSingleHighPrecision(item)
    }

    fun reanalyzeSingleHighPrecision(item: DcConItem) {
        if (item.id == activeReanalyzeId || item.id in _queuedReanalyzeIds.value) return
        reanalyzeQueue.addLast(item)
        _queuedReanalyzeIds.value = _queuedReanalyzeIds.value + item.id
        if (reanalyzeQueueJob?.isActive == true) {
            // Update live progress text immediately with new queue count
            val currentText = _descriptionProgress.value
            if (currentText != null) {
                val base = currentText.substringBefore(" · 대기 ")
                _descriptionProgress.value = "$base · 대기 ${reanalyzeQueue.size}개"
            }
            return
        }
        reanalyzeQueueJob = viewModelScope.launch {
            var completedCount = 0
            var lastCaptionPreview = ""
            var lastTitle = item.title
            var lastError: String? = null
            try {
                // Wait cleanly if another batch/sync job is running
                indexingJob?.let { activeJob ->
                    if (activeJob.isActive) {
                        _descriptionProgress.value = "진행 중인 작업 후 정밀 재인식 시작 (대기 ${reanalyzeQueue.size}개)..."
                        activeJob.join()
                    }
                }
                app.embeddingEngine.initializeIfModelExists()
                while (reanalyzeQueue.isNotEmpty()) {
                    coroutineContext.ensureActive()
                    val next = reanalyzeQueue.removeFirst()
                    activeReanalyzeId = next.id
                    lastTitle = next.title
                    val waitingSuffix = if (reanalyzeQueue.isNotEmpty()) " · 대기 ${reanalyzeQueue.size}개" else ""
                    _descriptionProgress.value =
                        "'${next.title}' PNG 고해상도 정밀 재인식 중 (${DcConContactSheetIndexer.HIGH_PRECISION_MODEL})$waitingSuffix"
                    try {
                        val batchRes = app.contactSheetIndexer.reanalyzeHighPrecision(next)
                        val updated = batchRes.updatedItems.firstOrNull()
                        if (updated != null && batchRes.errorMessage == null &&
                            (updated.description.isNotBlank() || updated.ocrCaption.isNotBlank())
                        ) {
                            app.repository.save(updated)
                            embedAndPersistIfReady(updated)
                            app.recommender.clearCache()
                            completedCount++
                            lastCaptionPreview = updated.ocrCaption.ifBlank { "(대사 없음)" }.take(24)
                        } else {
                            lastError = batchRes.errorMessage ?: "정밀 재인식에 실패했습니다."
                        }
                    } finally {
                        activeReanalyzeId = null
                        _queuedReanalyzeIds.value = _queuedReanalyzeIds.value - next.id
                    }
                }
                if (completedCount == 1) {
                    showMessage("'$lastTitle' 정밀 재인식 완료 · \"$lastCaptionPreview\" + 벡터 갱신")
                } else if (completedCount > 1) {
                    showMessage("정밀 재인식 ${completedCount}개 완료 + 벡터 갱신")
                } else if (lastError != null) {
                    showMessage(lastError)
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                activeReanalyzeId = null
                reanalyzeQueue.clear()
                _queuedReanalyzeIds.value = emptySet()
                _descriptionProgress.value = null
                reanalyzeQueueJob = null
            }
        }
    }

    fun reanalyzePackHighPrecision(packName: String, packItems: List<DcConItem>) {
        if (_descriptionProgress.value != null || packItems.isEmpty()) return
        indexingJob = viewModelScope.launch {
            app.embeddingEngine.initializeIfModelExists()
            var updatedCount = 0
            var embeddedCount = 0
            var firstError: String? = null
            try {
                packItems.forEachIndexed { idx, item ->
                    coroutineContext.ensureActive()
                    _descriptionProgress.value =
                        "'$packName' 정밀 재인식 중 (${idx + 1}/${packItems.size} · ${DcConContactSheetIndexer.HIGH_PRECISION_MODEL})..."
                    val res = app.contactSheetIndexer.reanalyzeHighPrecision(item)
                    if (res.errorMessage != null && firstError == null) {
                        firstError = res.errorMessage
                    }
                    val enriched = res.updatedItems.firstOrNull()
                    if (enriched != null && res.errorMessage == null &&
                        (enriched.description.isNotBlank() || enriched.ocrCaption.isNotBlank())
                    ) {
                        app.repository.save(enriched)
                        updatedCount++
                        if (embedAndPersistIfReady(enriched)) {
                            embeddedCount++
                        }
                    }
                }
                if (updatedCount > 0) {
                    app.recommender.clearCache()
                    val vecMsg = if (embeddedCount > 0) " + 벡터 ${embeddedCount}개 갱신" else ""
                    showMessage("'$packName' 정밀 재인식 완료 (${updatedCount}/${packItems.size}개$vecMsg)")
                } else {
                    showMessage(firstError ?: "'$packName' 정밀 재인식에 실패했습니다.")
                }
            } finally {
                _descriptionProgress.value = null
                indexingJob = null
            }
        }
    }

    /**
     * 4x4 Contact-Sheet Batch Vision Semantic Indexing (16 icons per API call!)
     * + automatic on-device EmbeddingGemma vector generation for each completed batch.
     * Supports filtering by search/pack query so the user can index favorite packs first!
     */
    fun generateAndCacheMissingDescriptions(filterQuery: String = "") =
        runBatchContactSheetIndexing(filterQuery = filterQuery, onlyIds = null, includeAlreadyIndexed = false)

    fun reanalyzeAllBatchDescriptions(filterQuery: String = "", onlyItems: List<DcConItem>? = null) =
        runBatchContactSheetIndexing(
            filterQuery = if (onlyItems != null) "" else filterQuery,
            onlyIds = onlyItems?.mapTo(mutableSetOf()) { it.id },
            includeAlreadyIndexed = true,
        )

    private fun generateAndCacheMissingDescriptions(filterQuery: String, onlyIds: Set<Long>?) =
        runBatchContactSheetIndexing(filterQuery = filterQuery, onlyIds = onlyIds, includeAlreadyIndexed = false)

    private fun runBatchContactSheetIndexing(
        filterQuery: String,
        onlyIds: Set<Long>?,
        includeAlreadyIndexed: Boolean,
    ) {
        if (_descriptionProgress.value != null) return
        indexingJob = viewModelScope.launch {
            val q = filterQuery.trim().lowercase()
            val allItems = app.repository.getAll().sortedBy { it.id }
            val targets = allItems.filter { item ->
                val matchesFilter = q.isEmpty() ||
                    item.packName.lowercase().contains(q) ||
                    item.title.lowercase().contains(q) ||
                    item.tags.any { it.lowercase().contains(q) }
                val matchesIndexState = includeAlreadyIndexed || !item.isSemanticallyIndexed
                matchesFilter && matchesIndexState && (onlyIds == null || item.id in onlyIds)
            }

            if (targets.isEmpty()) {
                showMessage(
                    if (includeAlreadyIndexed) "배치 재분석할 디시콘이 없습니다."
                    else "새로 시맨틱 분석할 디시콘이 없습니다.",
                )
                return@launch
            }

            app.embeddingEngine.initializeIfModelExists()
            val batches = targets.chunked(DcConContactSheetIndexer.BATCH_SIZE)
            var updatedCount = 0
            var embeddedCount = 0
            var firstError: String? = null
            val actionLabel = if (includeAlreadyIndexed) "4×4 PNG 고화질 재분석" else "4×4 격자 비전 분석"

            try {
                batches.forEachIndexed { batchIdx, batch ->
                    coroutineContext.ensureActive()
                    val doneSoFar = batchIdx * DcConContactSheetIndexer.BATCH_SIZE
                    _descriptionProgress.value =
                        "$actionLabel 중 (${batchIdx + 1}/${batches.size} 배치 · ${doneSoFar}/${targets.size}개)..."

                    val res = app.contactSheetIndexer.indexBatch(batch)
                    if (res.errorMessage != null && firstError == null) {
                        firstError = res.errorMessage
                    }
                    for ((idx, enriched) in res.updatedItems.withIndex()) {
                        coroutineContext.ensureActive()
                        val orig = batch[idx]
                        val changed = enriched.description != orig.description ||
                            enriched.exampleReplies != orig.exampleReplies ||
                            enriched.ocrCaption != orig.ocrCaption ||
                            enriched.reactionAxes != orig.reactionAxes
                        if (changed || (includeAlreadyIndexed && res.errorMessage == null && enriched.description.isNotBlank())) {
                            app.repository.save(enriched)
                            updatedCount++
                            if (embedAndPersistIfReady(enriched)) embeddedCount++
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _descriptionProgress.value = null
                indexingJob = null
            }

            if (updatedCount > 0) {
                app.recommender.clearCache()
                val vecSuffix = if (embeddedCount > 0) " (로컬 벡터 ${embeddedCount}개 갱신)" else ""
                showMessage("$actionLabel 완료: ${updatedCount}개 업데이트!$vecSuffix")
            } else {
                showMessage(firstError ?: "시맨틱 분석에 실패했습니다.")
            }
        }
    }

    /**
     * Embeds all icons missing local vectors using on-device EmbeddingGemma 2 Text-Vision 440M
     * (downloads model first if not yet downloaded). Works even before Vision indexing
     * using packName + title + original tags, and re-embeds richer cards after Vision indexing!
     */
    fun buildMissingLocalEmbeddings() {
        if (_descriptionProgress.value != null) return
        indexingJob = viewModelScope.launch {
            try {
                if (!app.embeddingEngine.status.value.isReady) {
                    _descriptionProgress.value = "EmbeddingGemma 모델 준비/다운로드 중..."
                    val ok = app.embeddingEngine.downloadAndInitializeModel()
                    if (!ok) {
                        showMessage(app.embeddingEngine.status.value.errorMessage ?: "임베딩 모델 준비 실패")
                        return@launch
                    }
                }

                val targets = app.repository.getAll().filter { !it.hasEmbedding }
                if (targets.isEmpty()) {
                    showMessage("모든 디시콘에 이미 로컬 임베딩 벡터가 생성되어 있습니다.")
                    return@launch
                }

                var count = 0
                targets.forEachIndexed { idx, item ->
                    coroutineContext.ensureActive()
                    if (idx % 5 == 0 || idx == targets.lastIndex) {
                        _descriptionProgress.value =
                            "온디바이스 로컬 벡터 생성 중 (${idx + 1}/${targets.size})..."
                    }
                    if (embedAndPersistIfReady(item)) count++
                }
                showMessage("${count}개 디시콘의 로컬 임베딩 벡터를 DB에 저장했습니다!")
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _descriptionProgress.value = null
                indexingJob = null
            }
        }
    }

    private suspend fun embedAndPersistIfReady(item: DcConItem): Boolean {
        if (item.id <= 0L || !app.embeddingEngine.status.value.isReady) return false
        val (vec, dim) = app.embeddingEngine.embedItem(item) ?: return false
        app.repository.saveEmbedding(item.id, vec, dim)
        app.vectorStore.upsert(item.id, vec)
        app.embeddingEngine.updateIndexedCount(app.vectorStore.size)
        return true
    }

    fun loadAccountPacksForSelection(cookieHeader: String) {
        if (_descriptionProgress.value != null) return
        indexingJob = viewModelScope.launch {
            _descriptionProgress.value = "내 디시콘 팩 목록을 조회하는 중..."
            try {
                val packList = app.dcconFetcher.fetchOwnedPackList(
                    cookieHeader = cookieHeader,
                    onProgress = { msg -> _descriptionProgress.value = msg },
                )
                if (packList.usablePacks.isEmpty()) {
                    showMessage(
                        if (packList.unavailablePackageCount > 0) {
                            "사용 가능한 디시콘 팩이 없습니다 (반려·사용 중지 ${packList.unavailablePackageCount}팩 제외)."
                        } else {
                            "가져올 수 있는 디시콘 팩을 찾지 못했습니다. 로그인 후 다시 시도해 주세요."
                        },
                    )
                    return@launch
                }
                val ownedIds = app.repository.getAll()
                    .mapNotNull { it.dcConPackageIdx?.trim()?.takeIf(String::isNotEmpty) }
                    .toSet()
                _accountPackPicker.value = AccountPackPickerState(
                    cookieHeader = cookieHeader,
                    packs = packList.usablePacks,
                    unavailablePackageCount = packList.unavailablePackageCount,
                    ownedPackageIds = ownedIds,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage("디시콘 목록 조회 실패: ${e.message ?: "오류"}")
            } finally {
                _descriptionProgress.value = null
                indexingJob = null
            }
        }
    }

    fun syncSelectedDcInsidePacks(
        cookieHeader: String,
        packageIds: List<String>,
        unavailablePackageCount: Int = 0,
        replaceExisting: Boolean = false,
        autoIndexNew: Boolean = false,
    ) {
        _accountPackPicker.value = null
        if (packageIds.isEmpty()) {
            showMessage("선택된 디시콘 팩이 없습니다.")
            return
        }
        runAccountSync(replaceExisting = replaceExisting, autoIndexNew = autoIndexNew) {
            app.dcconFetcher.fetchSelectedPackages(
                cookieHeader = cookieHeader,
                packageIds = packageIds,
                unavailablePackageCount = unavailablePackageCount,
                onProgress = { msg -> _descriptionProgress.value = msg },
            )
        }
    }

    fun syncFromDcInsideCookies(
        cookieHeader: String,
        replaceExisting: Boolean = false,
        autoIndexNew: Boolean = false,
    ) {
        runAccountSync(replaceExisting = replaceExisting, autoIndexNew = autoIndexNew) {
            app.dcconFetcher.fetchMyDccons(
                cookieHeader = cookieHeader,
                onProgress = { msg -> _descriptionProgress.value = msg },
            )
        }
    }

    private fun runAccountSync(
        replaceExisting: Boolean,
        autoIndexNew: Boolean,
        fetcher: suspend () -> DcconSyncSummary,
    ) {
        if (_descriptionProgress.value != null) return
        indexingJob = viewModelScope.launch {
            _descriptionProgress.value = "내 디시인사이드 계정 디시콘 동기화 중..."
            var newIconIds = emptySet<Long>()
            try {
                val summary = fetcher()
                val shouldReplace = replaceExisting && summary.items.isNotEmpty() && summary.failedPackageCount == 0
                val merged = app.repository.mergeSyncedItems(summary.items, replaceExisting = shouldReplace)
                if (shouldReplace) {
                    app.vectorStore.clear()
                    app.embeddingEngine.updateIndexedCount(0)
                }
                _accountSyncReport.value = buildString {
                    appendLine("가져온 콘 ${merged.addedIds.size + merged.existingCount}개 · ${summary.packageCount}팩")
                    appendLine("새로 추가 ${merged.addedIds.size}개 · 이미 저장됨 ${merged.existingCount}개")
                    if (summary.unavailablePackageCount > 0) {
                        appendLine("반려·사용 중지 등으로 제외 ${summary.unavailablePackageCount}팩")
                    }
                    if (summary.failedPackageCount > 0) {
                        appendLine("상세 조회 실패 ${summary.failedPackageCount}팩")
                    }
                    if (replaceExisting && !shouldReplace) appendLine("기존 목록을 유지했습니다.")
                    append("보관함 전체 ${merged.libraryCount}개")
                }
                newIconIds = merged.addedIds
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage("디시콘 동기화 실패: ${e.message ?: "오류"}")
            } finally {
                _descriptionProgress.value = null
                indexingJob = null
            }
            if (autoIndexNew && newIconIds.isNotEmpty()) {
                generateAndCacheMissingDescriptions("", onlyIds = newIconIds)
            }
        }
    }

    fun importDcConPacksByUrlOrId(rawInput: String, autoIndexNew: Boolean = true) {
        if (_descriptionProgress.value != null) return
        indexingJob = viewModelScope.launch {
            val ids = app.dcconFetcher.extractPackageIndices(rawInput)
            if (ids.isEmpty()) {
                showMessage("유효한 디시콘 URL 또는 팩 번호(숫자 4~9자리)를 찾지 못했습니다.")
                return@launch
            }
            var totalMerged = 0
            var successPacks = 0
            var lastErr: String? = null
            try {
                ids.forEachIndexed { idx, pkgId ->
                    _descriptionProgress.value = "디시콘 팩 #$pkgId 불러오는 중 (${idx + 1}/${ids.size})..."
                    try {
                        val items = app.dcconFetcher.fetchPackageByIdx(pkgId)
                        val merged = app.repository.mergeSyncedItems(items)
                        totalMerged += merged.addedIds.size + merged.existingCount
                        successPacks++
                    } catch (e: Exception) {
                        lastErr = e.message
                    }
                }
            } finally {
                _descriptionProgress.value = null
                indexingJob = null
            }
            if (totalMerged > 0) {
                showMessage("${successPacks}개 팩에서 디시콘 ${totalMerged}개를 가져왔습니다.")
                if (autoIndexNew) {
                    generateAndCacheMissingDescriptions("")
                }
            } else {
                showMessage("디시콘 팩 불러오기 실패: ${lastErr ?: "알 수 없는 오류"}")
            }
        }
    }

    fun recommendForContext(context: ScreenContext, topK: Int = 6) {
        viewModelScope.launch {
            _isRecommending.value = true
            try {
                val currentIcons = icons.value.ifEmpty { app.repository.getAll() }
                // Stage 1 (< 0.2s): Instant on-device vector preview
                _recommendationResult.value = app.recommender.recommendLocalOnly(context, currentIcons, topK)
                // Stage 2: Upgrade with ChatGPT context-aware reactions
                _recommendationResult.value = app.recommender.recommend(
                    context, currentIcons, topK, expandReactionVectors = 6,
                )
            } finally {
                _isRecommending.value = false
            }
        }
    }

    fun searchDirectByEmbedding(query: String, topK: Int = 80) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            showMessage("검색할 문장이나 키워드를 입력해 주세요.")
            return
        }
        viewModelScope.launch {
            _isRecommending.value = true
            try {
                app.embeddingEngine.initializeIfModelExists()
                val currentIcons = icons.value.ifEmpty { app.repository.getAll() }
                _recommendationResult.value = app.recommender.searchByDirectEmbedding(clean, currentIcons, topK)
            } finally {
                _isRecommending.value = false
            }
        }
    }

    fun findSimilarInLibrary(seedItem: DcConItem, topK: Int = 80) {
        librarySearchJob?.cancel()
        librarySearchJob = viewModelScope.launch {
            _isLibraryEmbeddingSearching.value = true
            try {
                app.embeddingEngine.initializeIfModelExists()
                val currentIcons = icons.value.ifEmpty { app.repository.getAll() }
                _libraryEmbeddingResults.value = app.recommender.findSimilarIcons(seedItem.id, currentIcons, topK)
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _isLibraryEmbeddingSearching.value = false
            }
        }
    }

    fun searchLibraryByEmbedding(query: String, topK: Int = 120) {
        librarySearchJob?.cancel()
        val clean = query.trim()
        if (clean.isEmpty()) {
            _libraryEmbeddingResults.value = null
            _isLibraryEmbeddingSearching.value = false
            return
        }
        librarySearchJob = viewModelScope.launch {
            _isLibraryEmbeddingSearching.value = true
            try {
                app.embeddingEngine.initializeIfModelExists()
                val currentIcons = icons.value.ifEmpty { app.repository.getAll() }
                _libraryEmbeddingResults.value = app.recommender.searchByDirectEmbedding(clean, currentIcons, topK)
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _isLibraryEmbeddingSearching.value = false
            }
        }
    }
}
