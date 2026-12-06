package com.dccon.aihelper

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.dccon.aihelper.ai.DcConContactSheetIndexer
import com.dccon.aihelper.ai.DcConVisionDescriber
import com.dccon.aihelper.ai.InMemoryVectorStore
import com.dccon.aihelper.ai.LocalEmbeddingEngine
import com.dccon.aihelper.ai.OpenAiIconRecommender
import com.dccon.aihelper.ai.UserTasteStore
import com.dccon.aihelper.auth.ChatGptTokenStore
import com.dccon.aihelper.auth.SignInWithChatGptManager
import com.dccon.aihelper.data.DcConDatabase
import com.dccon.aihelper.data.DcConRepository
import com.dccon.aihelper.data.DcInsideDcconFetcher
import com.dccon.aihelper.model.DcConRecommendationBridge
import com.dccon.aihelper.model.RecommendationResult
import com.dccon.aihelper.model.ScreenContext
import com.dccon.aihelper.service.DcInsideContextBus
import com.dccon.aihelper.service.PackCatalogEntry
import com.dccon.aihelper.service.normalizePackName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class DCConApplication : Application(), ImageLoaderFactory {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var repository: DcConRepository
        private set
    lateinit var tokenStore: ChatGptTokenStore
        private set
    lateinit var authManager: SignInWithChatGptManager
        private set
    lateinit var vectorStore: InMemoryVectorStore
        private set
    lateinit var embeddingEngine: LocalEmbeddingEngine
        private set
    lateinit var tasteStore: UserTasteStore
        private set
    lateinit var recommender: OpenAiIconRecommender
        private set
    lateinit var visionDescriber: DcConVisionDescriber
        private set
    lateinit var contactSheetIndexer: DcConContactSheetIndexer
        private set
    lateinit var dcconFetcher: DcInsideDcconFetcher
        private set

    @Volatile
    private var cachedIcons: List<com.dccon.aihelper.model.DcConItem> = emptyList()

    override fun onCreate() {
        super.onCreate()

        val db = DcConDatabase.getInstance(this)
        repository = DcConRepository(db)
        tokenStore = ChatGptTokenStore(this)
        authManager = SignInWithChatGptManager(tokenStore)
        vectorStore = InMemoryVectorStore()
        embeddingEngine = LocalEmbeddingEngine(this)
        tasteStore = UserTasteStore(this)
        recommender = OpenAiIconRecommender(
            authManager = authManager,
            tokenStore = tokenStore,
            embeddingEngine = embeddingEngine,
            vectorStore = vectorStore,
            tasteStore = tasteStore,
        )
        visionDescriber = DcConVisionDescriber(this, authManager, tokenStore)
        contactSheetIndexer = DcConContactSheetIndexer(this, authManager, tokenStore)
        dcconFetcher = DcInsideDcconFetcher()

        appScope.launch {
            repository.seedDefaultsIfEmpty()
            val storedEmbeddings = repository.getAllEmbeddings()
            vectorStore.loadAll(storedEmbeddings)
            embeddingEngine.updateIndexedCount(vectorStore.size)
            embeddingEngine.initializeIfModelExists()
        }

        appScope.launch {
            repository.observeAll().collectLatest { list ->
                cachedIcons = list
                publishPackCatalog(list)
            }
        }

        appScope.launch {
            tokenStore.settings.collectLatest { settings ->
                DcInsideContextBus.autoShowOverlayEnabled = settings.autoShowOverlayInDcInside
                DcInsideContextBus.autoRecommendEnabled = settings.autoRecommendOnOpen
                DcInsideContextBus.backgroundPrefetchEnabled = settings.backgroundPrefetchEnabled
            }
        }

        DcInsideContextBus.recommendationBridge = object : DcConRecommendationBridge {
            override suspend fun recommendLocalFast(
                context: ScreenContext,
                topK: Int,
            ): RecommendationResult {
                val icons = cachedIcons.ifEmpty { repository.getAll().also { cachedIcons = it } }
                return recommender.recommendLocalOnly(context, icons, topK)
            }

            override suspend fun recommendForContext(
                context: ScreenContext,
                topK: Int,
                screenshotsBase64: List<String>,
            ): RecommendationResult {
                val icons = cachedIcons.ifEmpty { repository.getAll().also { cachedIcons = it; publishPackCatalog(it) } }
                return recommender.recommend(
                    context = context,
                    items = icons,
                    topK = topK,
                    screenshotsBase64 = screenshotsBase64,
                    expandReactionVectors = REACTION_VECTOR_EXPANSION,
                )
            }

            override fun getCachedRecommendation(
                context: ScreenContext,
                topK: Int,
            ): RecommendationResult? {
                val icons = cachedIcons
                if (icons.isEmpty()) return null
                return recommender.getCachedRecommendation(
                    context = context,
                    items = icons,
                    topK = topK,
                    expandReactionVectors = REACTION_VECTOR_EXPANSION,
                )
            }

            override suspend fun prefetchForContext(
                context: ScreenContext,
                topK: Int,
            ): RecommendationResult? {
                if (!context.hasContent()) return null
                val icons = cachedIcons.ifEmpty { repository.getAll().also { cachedIcons = it; publishPackCatalog(it) } }
                if (icons.isEmpty()) return null
                return recommender.recommend(
                    context = context,
                    items = icons,
                    topK = topK,
                    expandReactionVectors = REACTION_VECTOR_EXPANSION,
                )
            }

            override suspend fun searchByEmbedding(
                query: String,
                topK: Int,
            ): RecommendationResult {
                val icons = cachedIcons.ifEmpty { repository.getAll().also { cachedIcons = it } }
                return recommender.searchByDirectEmbedding(query, icons, topK)
            }

            override suspend fun findSimilarIcons(
                seedIconId: Long,
                topK: Int,
            ): RecommendationResult {
                val icons = cachedIcons.ifEmpty { repository.getAll().also { cachedIcons = it } }
                return recommender.findSimilarIcons(seedIconId, icons, topK)
            }

            override suspend fun recordIconUsed(iconId: Long, reactionLabel: String?) {
                repository.recordUsage(iconId)
                val item = cachedIcons.firstOrNull { it.id == iconId }
                    ?: repository.getAll().firstOrNull { it.id == iconId }
                if (item != null) {
                    tasteStore.recordSelection(item, reactionLabel)
                }
            }

            override suspend fun muteIcon(iconId: Long) {
                tasteStore.muteIcon(iconId)
                recommender.clearCache()
            }

            override suspend fun mutePack(packName: String) {
                tasteStore.mutePack(packName)
                recommender.clearCache()
            }
        }
    }

    private fun publishPackCatalog(icons: List<com.dccon.aihelper.model.DcConItem>) {
        val seen = LinkedHashSet<String>()
        val entries = mutableListOf<PackCatalogEntry>()
        for (item in icons.sortedBy { it.id }) {
            val normalized = normalizePackName(item.packName)
            if (normalized.isEmpty() || !seen.add(normalized)) continue
            entries += PackCatalogEntry(
                packName = item.packName,
                packageIdx = item.dcConPackageIdx?.takeIf(String::isNotBlank),
                firstIconUri = item.imageUri?.takeIf(String::isNotBlank),
            )
        }
        DcInsideContextBus.packCatalog = entries
    }

    override fun newImageLoader(): ImageLoader {
        val dcImageClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val updated = if (req.url.host.contains("dcinside.com", ignoreCase = true)) {
                    req.newBuilder()
                        .header("Referer", "https://dccon.dcinside.com/")
                        .header("User-Agent", DcInsideDcconFetcher.USER_AGENT)
                        .build()
                } else {
                    req
                }
                chain.proceed(updated)
            }
            .build()
        return ImageLoader.Builder(this)
            .okHttpClient(dcImageClient)
            .crossfade(true)
            .build()
    }

    private companion object {
        const val REACTION_VECTOR_EXPANSION = 40
    }
}
