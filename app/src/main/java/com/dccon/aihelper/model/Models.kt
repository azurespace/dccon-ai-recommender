package com.dccon.aihelper.model

import kotlinx.serialization.Serializable

object StandardReactionAxes {
    val ALL = listOf(
        "폭소", "당황", "비꼼", "팩폭", "위로", "분노",
        "따봉", "팝콘", "의심", "무시", "인정", "뇌정지",
    )
}

@Serializable
data class DcConItem(
    val id: Long = 0L,
    val packName: String,
    val title: String,
    val tags: List<String> = emptyList(),
    val description: String = "",
    val ocrCaption: String = "",
    val reactionAxes: List<String> = emptyList(),
    val exampleReplies: List<String> = emptyList(),
    val hasEmbedding: Boolean = false,
    val dcConPackageIdx: String? = null,
    val dcConDetailIdx: String? = null,
    val imageUri: String? = null,
    val favorite: Boolean = false,
    val useCount: Int = 0,
    val lastUsedAt: Long = 0L,
) {
    val isSemanticallyIndexed: Boolean
        get() = description.isNotBlank() && (exampleReplies.isNotEmpty() || reactionAxes.isNotEmpty())

    fun buildEmbeddingText(): String = buildString {
        append("디시콘: ").append(title).append(" (").append(packName).append(")")
        if (ocrCaption.isNotBlank()) append(" | 대사: ").append(ocrCaption)
        if (reactionAxes.isNotEmpty()) append(" | 반응: ").append(reactionAxes.joinToString(", "))
        if (tags.isNotEmpty()) append(" | 태그: ").append(tags.joinToString(", "))
        if (description.isNotBlank()) append(" | 설명: ").append(description)
        if (exampleReplies.isNotEmpty()) {
            append(" | 예시 댓글: ").append(exampleReplies.joinToString(" / "))
        }
    }
}

@Serializable
data class ScreenContext(
    val sourceApp: String = "com.dcinside.app.android",
    val postTitle: String = "",
    val postBodySnippet: String = "",
    val recentComments: List<String> = emptyList(),
    val replyTargetAuthor: String = "",
    val replyTargetComment: String = "",
    val draftInput: String = "",
    val userMoodHint: String = "",
    val capturedAt: Long = System.currentTimeMillis(),
) {
    val isReplyingToComment: Boolean
        get() = replyTargetComment.isNotBlank() || replyTargetAuthor.isNotBlank()

    fun hasContent(): Boolean =
        postTitle.isNotBlank() ||
            postBodySnippet.isNotBlank() ||
            recentComments.any { it.isNotBlank() } ||
            replyTargetAuthor.isNotBlank() ||
            replyTargetComment.isNotBlank() ||
            draftInput.isNotBlank() ||
            userMoodHint.isNotBlank()

    fun summaryText(): String = buildString {
        if (replyTargetComment.isNotBlank()) {
            if (replyTargetAuthor.isNotBlank()) {
                append("답글(@").append(replyTargetAuthor.take(20)).append("): ")
            } else {
                append("답글 대상: ")
            }
            append(replyTargetComment.take(65))
            if (postTitle.isNotBlank()) {
                append(" · 글: ").append(postTitle.take(36))
            }
        } else if (replyTargetAuthor.isNotBlank()) {
            append("답글 대상: @").append(replyTargetAuthor.take(24))
            if (postTitle.isNotBlank()) {
                append(" · ").append(postTitle.take(55))
            }
        } else if (postTitle.isNotBlank()) {
            append("제목: ").append(postTitle.take(80))
        }
        if (draftInput.isNotBlank()) {
            if (isNotEmpty()) append(" · ")
            append("작성중: ").append(draftInput.take(60))
        }
        if (isEmpty() && postBodySnippet.isNotBlank()) {
            append(postBodySnippet.take(100))
        }
        if (isEmpty() && recentComments.isNotEmpty()) {
            append("댓글: ").append(recentComments.first().take(80))
        }
        if (isEmpty()) append("감지된 디시인사이드 맥락 없음")
    }
}

data class IconRecommendation(
    val item: DcConItem,
    val score: Float,
    val reason: String,
    val isAiPowered: Boolean,
    val gridLocationLabel: String = "",
    val indexInPack: Int = -1,
)

data class DcConGridPosition(
    val indexInPack: Int,
    val label: String,
)

object DcConGridLocator {
    internal fun locationLabel(index: Int, columns: Int): String =
        "${index / columns + 1}번째 줄 ${index % columns + 1}번 (#${index + 1})"

    /**
     * Computes 0-based index and formatted 4-column tray coordinates ("3번째 줄 2번 (#10)")
     * inside each pack in DCInside's native display order (`package_detail` array insertion
     * order stored as ascending Room `id`, NOT numeric `dcConDetailIdx` which can be descending).
     */
    fun buildPositions(catalog: List<DcConItem>, columns: Int = 4): Map<Long, DcConGridPosition> {
        if (catalog.isEmpty() || columns <= 0) return emptyMap()
        val result = HashMap<Long, DcConGridPosition>(catalog.size)
        val grouped = catalog.groupBy { item ->
            item.dcConPackageIdx?.takeIf(String::isNotBlank) ?: item.packName
        }
        for ((_, packItems) in grouped) {
            val ordered = packItems.sortedWith(
                compareBy<DcConItem>(
                    { if (it.id > 0L) 0 else 1 },
                    { it.id },
                ),
            )
            ordered.forEachIndexed { idx, item ->
                result[item.id] = DcConGridPosition(idx, locationLabel(idx, columns))
            }
        }
        return result
    }
}

data class ReactionOption(
    val id: String,
    val label: String,
    val subtitle: String,
    val recommendations: List<IconRecommendation>,
    val suggestedReply: String = "",
)

data class RecommendationResult(
    val recommendations: List<IconRecommendation>,
    val reactionOptions: List<ReactionOption> = emptyList(),
    val modelUsed: String? = null,
    val retrievalStats: String? = null,
    val fallbackNotice: String? = null,
    val errorMessage: String? = null,
)

data class EmbeddingModelStatus(
    val isDownloaded: Boolean = false,
    val isReady: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgressPercent: Int = 0,
    val indexedVectorCount: Int = 0,
    val errorMessage: String? = null,
)

data class ChatGptAuthState(
    val isSignedIn: Boolean = false,
    val displayName: String? = null,
    val email: String? = null,
    val clientId: String? = null,
    val expiresAtEpochSec: Long? = null,
    val isAuthInProgress: Boolean = false,
    val lastError: String? = null,
)

data class AppSettings(
    val modelName: String = "gpt-4o-mini",
    val serviceTier: String = "",
    val reasoningEffort: String = "low",
    val customClientId: String = "",
    val autoShowOverlayInDcInside: Boolean = true,
    val autoRecommendOnOpen: Boolean = true,
    val backgroundPrefetchEnabled: Boolean = false,
    val preferOfflineLocalOnly: Boolean = false,
    val rankReactionsLocally: Boolean = true,
    val userPersona: String = DEFAULT_USER_PERSONA,
    val fallbackApiKey: String = "",
) {
    companion object {
        const val DEFAULT_USER_PERSONA = ""
    }
}

interface DcConRecommendationBridge {
    suspend fun recommendLocalFast(context: ScreenContext, topK: Int = 6): RecommendationResult
    suspend fun recommendForContext(
        context: ScreenContext,
        topK: Int = 6,
        screenshotsBase64: List<String> = emptyList(),
    ): RecommendationResult
    fun getCachedRecommendation(context: ScreenContext, topK: Int = 6): RecommendationResult? = null
    suspend fun prefetchForContext(context: ScreenContext, topK: Int = 6): RecommendationResult? = null
    suspend fun searchByEmbedding(query: String, topK: Int = 20): RecommendationResult
    suspend fun findSimilarIcons(seedIconId: Long, topK: Int = 16): RecommendationResult
    suspend fun recordIconUsed(iconId: Long, reactionLabel: String? = null)
    suspend fun muteIcon(iconId: Long)
    suspend fun mutePack(packName: String)
}
