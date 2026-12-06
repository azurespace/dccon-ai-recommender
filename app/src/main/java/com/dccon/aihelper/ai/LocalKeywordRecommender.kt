package com.dccon.aihelper.ai

import com.dccon.aihelper.model.DcConGridLocator
import com.dccon.aihelper.model.DcConGridPosition
import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.IconRecommendation
import com.dccon.aihelper.model.ReactionOption
import com.dccon.aihelper.model.ScreenContext
import java.util.Locale

class LocalKeywordRecommender {
    fun recommend(
        context: ScreenContext,
        items: List<DcConItem>,
        topK: Int = 3,
        vectorScores: Map<Long, Float> = emptyMap(),
        tasteBoost: (DcConItem) -> Float = { 0f },
    ): List<IconRecommendation> {
        if (topK <= 0 || items.isEmpty()) return emptyList()
        val uniqueItems = items.distinctBy { it.id }
        return rank(context, uniqueItems, topK, vectorScores, tasteBoost, DcConGridLocator.buildPositions(uniqueItems))
    }

    internal fun rank(
        context: ScreenContext,
        items: List<DcConItem>,
        topK: Int,
        vectorScores: Map<Long, Float>,
        tasteBoost: (DcConItem) -> Float,
        positions: Map<Long, DcConGridPosition>,
    ): List<IconRecommendation> {
        val contextWords = words(
            listOf(
                context.postTitle,
                context.postBodySnippet,
                context.replyTargetComment,
                context.draftInput,
                context.userMoodHint,
            ) + context.recentComments,
        )
        val draftWords = words(listOf(context.draftInput, context.userMoodHint, context.replyTargetComment))

        return items.map { item ->
            val keywords = words(
                listOf(item.title, item.packName, item.description, item.ocrCaption) +
                    item.tags + item.reactionAxes + item.exampleReplies,
            )
            val replyKeywords = words(item.exampleReplies + item.reactionAxes + listOf(item.ocrCaption))
            val matches = keywords.filter { keyword ->
                keyword in contextWords || (keyword.length >= 2 && contextWords.any { it.startsWith(keyword) })
            }
            val draftMatches = replyKeywords.count { keyword ->
                keyword in draftWords || (keyword.length >= 2 && draftWords.any { it.contains(keyword) })
            }

            val lexicalScore = matches.size.coerceAtMost(6) * 0.12f +
                draftMatches.coerceAtMost(4) * 0.10f +
                (if (item.favorite) 0.06f else 0f) +
                item.useCount.coerceIn(0, 20) * 0.002f

            val vecSim = vectorScores[item.id]
            val combinedScore = if (vecSim != null) {
                vecSim.coerceIn(0f, 1f) * 0.68f + lexicalScore * 0.32f
            } else {
                lexicalScore
            }

            val reason = when {
                vecSim != null && vecSim >= 0.20f && item.ocrCaption.isNotBlank() ->
                    "로컬 임베딩 유사도 ${(vecSim * 100).toInt()}% · \"${item.ocrCaption}\""
                vecSim != null && vecSim >= 0.20f ->
                    "로컬 임베딩 유사도 ${(vecSim * 100).toInt()}% (${item.description.ifBlank { item.packName }.take(36)})"
                matches.isNotEmpty() ->
                    "맥락 키워드 일치 (${matches.take(3).joinToString()})"
                item.favorite -> "즐겨찾기에 추가한 디시콘이에요."
                item.useCount > 0 -> "자주 사용한 디시콘이에요."
                else -> "보유한 디시콘 중에서 골랐어요."
            }
            IconRecommendation(
                item = item,
                score = (combinedScore + tasteBoost(item)).coerceIn(0f, 1f),
                reason = reason,
                isAiPowered = false,
                gridLocationLabel = positions[item.id]?.label.orEmpty(),
                indexInPack = positions[item.id]?.indexInPack ?: -1,
            )
        }.sortedByDescending { it.score }.take(topK)
    }

    /**
     * Groups local/vector recommendations by `reactionAxes` so even offline mode
     * gives reaction-based selection chips!
     */
    fun buildLocalReactionOptions(
        context: ScreenContext,
        items: List<DcConItem>,
        vectorScores: Map<Long, Float>,
        perReactionTopK: Int = 3,
    ): List<ReactionOption> = buildLocalReactionOptions(
        recommend(context, items, topK = LOCAL_REACTION_CANDIDATES, vectorScores = vectorScores),
        perReactionTopK,
    )

    internal fun buildLocalReactionOptions(
        ranked: List<IconRecommendation>,
        perReactionTopK: Int,
    ): List<ReactionOption> {
        val byAxis = linkedMapOf<String, MutableList<IconRecommendation>>()
        for (rec in ranked.take(LOCAL_REACTION_CANDIDATES)) {
            val axes = rec.item.reactionAxes.ifEmpty {
                rec.item.tags.filter { it.length >= 2 && !it.all(Char::isDigit) }.take(1)
            }
            for (axis in axes.take(2)) {
                if (axis.isBlank() || axis.all(Char::isDigit)) continue
                byAxis.getOrPut(axis) { mutableListOf() }.add(rec)
            }
        }

        return byAxis.entries
            .filter { it.value.isNotEmpty() }
            .sortedByDescending { entry -> entry.value.maxOf { it.score } }
            .take(4)
            .mapIndexed { idx, (axis, recs) ->
                ReactionOption(
                    id = "local_$idx",
                    label = axis,
                    subtitle = "$axis 계열 추천 디시콘",
                    recommendations = recs.distinctBy { it.item.id }.take(perReactionTopK),
                )
            }
    }

    private fun words(texts: List<String>): Set<String> =
        texts.flatMap { text ->
            wordPattern.findAll(text.lowercase(Locale.ROOT))
                .map { it.value }
                .filter { token -> !token.all(Char::isDigit) }
                .toList()
        }.toSet()

    companion object {
        internal const val LOCAL_REACTION_CANDIDATES = 100
        private val wordPattern = Regex("[\\p{L}\\p{N}]+")
    }
}
