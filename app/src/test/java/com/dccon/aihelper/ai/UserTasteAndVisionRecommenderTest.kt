package com.dccon.aihelper.ai

import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.ScreenContext
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserTasteAndVisionRecommenderTest {
    private val seed = DcConItem(1, "동물", "고양이", reactionAxes = listOf("폭소"))
    private val peer = DcConItem(2, "동물", "강아지", reactionAxes = listOf("폭소"))
    private val unrelated = DcConItem(3, "감정", "당황", reactionAxes = listOf("당황"))
    private val context = ScreenContext(postTitle = "오늘 본 짤", postBodySnippet = "고양이가 뛰어오름")

    @Test
    fun mutesAndUnmutesIconsAndNormalizedPacks() {
        val taste = UserTasteStore()
        val mixedCasePack = peer.copy(packName = " Cats ")
        taste.muteIcon(seed.id)
        taste.mutePack("  CATS  ")
        taste.mutePack("   ")
        assertEquals(setOf(seed.id), taste.mutedIconIds.value)
        assertEquals(setOf("cats"), taste.mutedPackNames.value)
        assertTrue(taste.isMuted(seed))
        assertTrue(taste.isMuted(mixedCasePack))
        assertFalse(taste.isMuted(peer))

        taste.unmuteIcon(seed.id)
        taste.unmutePack(" Cats ")
        assertFalse(taste.isMuted(seed))
        assertFalse(taste.isMuted(mixedCasePack))

        taste.muteIcon(seed.id)
        taste.mutePack(peer.packName)
        taste.clearAllMutes()
        assertTrue(taste.mutedIconIds.value.isEmpty())
        assertTrue(taste.mutedPackNames.value.isEmpty())
    }

    @Test
    fun scoresIconPackAxesAndReactionLabelWithCapAndDecay() {
        val taste = UserTasteStore()
        assertEquals(0f, taste.affinityBoost(seed), 0f)
        taste.recordSelection(seed, "  인정  ")
        val samePack = peer.copy(reactionAxes = emptyList())
        val sameAxis = unrelated.copy(reactionAxes = listOf("폭소"))
        val sameLabel = unrelated.copy(reactionAxes = listOf("인정"))
        assertTrue(taste.affinityBoost(samePack) > 0f)
        assertTrue(taste.affinityBoost(sameAxis) > 0f)
        assertTrue(taste.affinityBoost(sameLabel) > 0f)
        assertTrue(taste.affinityBoost(seed) > taste.affinityBoost(peer))
        assertEquals(0f, taste.affinityBoost(unrelated), 0f)
        assertEquals(listOf("동물"), taste.topPreferredPacks(limit = 1))
        assertEquals(setOf("폭소", "인정"), taste.topPreferredAxes().toSet())

        repeat(100) { taste.recordSelection(seed, "인정") }
        val cappedBoost = taste.affinityBoost(seed)
        assertTrue(cappedBoost in 0.10f..0.14f)
        repeat(100) { taste.recordSelection(seed, "인정") }
        assertEquals(cappedBoost, taste.affinityBoost(seed), 0f)
        repeat(100) { taste.recordSelection(unrelated) }
        assertTrue(taste.affinityBoost(seed) < cappedBoost)
        assertEquals(listOf("감정"), taste.topPreferredPacks(limit = 1))
    }

    @Test
    fun similarSearchCopiesSeedVectorAndRanksByCosineAndSharedAxis() = runBlocking {
        val vectorStore = InMemoryVectorStore()
        val seedVector = byteArrayOf(127, 0)
        val muted = seed.copy(id = 4, title = "숨긴 콘")
        val unindexed = seed.copy(id = 5, title = "미색인 콘")
        vectorStore.upsert(seed.id, seedVector)
        vectorStore.upsert(peer.id, byteArrayOf(110, 20))
        vectorStore.upsert(unrelated.id, seedVector)
        vectorStore.upsert(muted.id, seedVector)
        requireNotNull(vectorStore.getVector(seed.id)).fill(0)
        assertArrayEquals(seedVector, vectorStore.getVector(seed.id))
        assertNull(vectorStore.getVector(unindexed.id))

        val taste = UserTasteStore().apply { muteIcon(muted.id) }
        val recommender = OpenAiIconRecommender(accessTokenProvider = { null }, vectorStore = vectorStore, tasteStore = taste)
        val result = recommender.findSimilarIcons(seed.id, listOf(seed, peer, unrelated, muted, unindexed))
        assertEquals(listOf(peer, unrelated), result.recommendations.map { it.item })
        assertEquals(1, result.recommendations.first().indexInPack)
        assertEquals("🔍 '고양이'와 비슷한 콘 · 2개 벡터 비교", result.retrievalStats)
    }

    @Test
    fun usesSeedTextWhenSeedVectorIsMissing() = runBlocking {
        val vectorStore = InMemoryVectorStore().apply { upsert(peer.id, byteArrayOf(127, 0)) }
        val recommender = OpenAiIconRecommender(
            accessTokenProvider = { null },
            queryEmbedder = { text ->
                assertEquals(seed.buildEmbeddingText(), text)
                byteArrayOf(127, 0)
            },
            vectorStore = vectorStore,
        )
        val result = recommender.findSimilarIcons(seed.id, listOf(seed, peer), topK = 1)
        assertEquals(peer, result.recommendations.single().item)
    }

    @Test
    fun ranksPersonalTasteLocallyAndOnlyRestoresMutedIconsWhenAllAreMuted() = runBlocking {
        val taste = UserTasteStore().apply { recordSelection(peer) }
        val recommender = OpenAiIconRecommender(accessTokenProvider = { null }, tasteStore = taste)
        val items = listOf(seed, peer, unrelated)
        assertEquals(peer, recommender.recommendLocalOnly(ScreenContext(), items, topK = 1).recommendations.single().item)

        taste.muteIcon(seed.id)
        var result = recommender.recommendLocalOnly(ScreenContext(), items)
        assertEquals(listOf(peer, unrelated), result.recommendations.map { it.item })
        assertEquals(1, result.recommendations.first().indexInPack)
        assertEquals(listOf(peer, unrelated), recommender.searchByDirectEmbedding("검색", items).recommendations.map { it.item })

        taste.mutePack(peer.packName)
        taste.muteIcon(unrelated.id)
        result = recommender.recommendLocalOnly(ScreenContext(), items)
        assertEquals(items.toSet(), result.recommendations.map { it.item }.toSet())
    }

    @Test
    fun sendsScreenshotAndParsesOneLinerWithoutUsingTextCache() = runBlocking {
        MockWebServer().use { server ->
            val taste = UserTasteStore().apply { recordSelection(seed) }
            val recommender = recommender(server, taste)
            enqueueDirectSelection(server, peer.id)
            enqueueDirectSelection(server, seed.id, suggestedReply = "  개웃기네  ")
            val items = listOf(seed, peer)
            val textResult = recommender.recommend(context, items, topK = 1)
            assertEquals("", textResult.reactionOptions.single().suggestedReply)
            val vision = recommender.recommend(context, items, topK = 1, screenshotsBase64 = listOf("abc123", "secondFrame"))
            assertEquals(seed, vision.recommendations.single().item)
            assertEquals("개웃기네", vision.reactionOptions.single().suggestedReply)
            assertEquals(peer, recommender.getCachedRecommendation(context, items, topK = 1)?.recommendations?.single()?.item)
            assertEquals(4, server.requestCount)

            repeat(2) { requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            val content = body.getValue("input").jsonArray.single().jsonObject.getValue("content").jsonArray
            assertEquals(3, content.size)
            assertTrue(content.first().jsonObject.getValue("text").jsonPrimitive.content.contains("사용자 평소 선호 성향"))
            val image = content[1].jsonObject
            assertEquals("input_image", image.getValue("type").jsonPrimitive.content)
            assertEquals("data:image/jpeg;base64,abc123", image.getValue("image_url").jsonPrimitive.content)
            assertEquals("data:image/jpeg;base64,secondFrame", content[2].jsonObject.getValue("image_url").jsonPrimitive.content)
            assertTrue(body.getValue("instructions").jsonPrimitive.content.contains("상대방이 단 디시콘 이미지"))
            val schema = body.getValue("text").jsonObject.getValue("format").jsonObject.getValue("schema").jsonObject
            val reaction = schema.getValue("properties").jsonObject.getValue("reactionOptions").jsonObject
                .getValue("items").jsonObject
            assertTrue(reaction.getValue("required").jsonArray.any { it.jsonPrimitive.content == "suggestedReply" })
        }
    }

    @Test
    fun looksUpSuccessfulTextRecommendationWithoutAnApiCall() = runBlocking {
        MockWebServer().use { server ->
            val taste = UserTasteStore()
            val recommender = recommender(server, taste)
            val items = listOf(seed, peer)
            assertNull(recommender.getCachedRecommendation(context, items))
            enqueueDirectSelection(server, seed.id)
            val first = recommender.recommend(context, items, topK = 6)
            val recaptured = context.copy(capturedAt = context.capturedAt + 100)
            val cached = requireNotNull(recommender.getCachedRecommendation(recaptured, items))
            assertEquals(first.recommendations, cached.recommendations)
            assertEquals(first.reactionOptions, cached.reactionOptions)
            assertEquals("${first.retrievalStats} · 프리페치 즉시 표시", cached.retrievalStats)
            assertEquals(cached, recommender.getCachedRecommendation(context, items))
            assertNull(recommender.getCachedRecommendation(context.copy(postBodySnippet = "새 본문"), items))
            assertNull(recommender.getCachedRecommendation(context, listOf(unrelated, peer)))

            taste.muteIcon(seed.id)
            assertNull(recommender.getCachedRecommendation(context, items))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun expandsReactionOptionsWithTailoredVectorCandidatesWithoutDuplicates() = runBlocking {
        MockWebServer().use { server ->
            val store = InMemoryVectorStore().apply {
                upsert(seed.id, byteArrayOf(127, 0))
                upsert(peer.id, byteArrayOf(120, 15))
                upsert(unrelated.id, byteArrayOf(20, 120))
            }
            val recommender = OpenAiIconRecommender(
                accessTokenProvider = { "test-token" },
                rankReactionsLocallyProvider = { false },
                queryEmbedder = { byteArrayOf(127, 0) },
                vectorStore = store,
                httpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
                baseUrl = server.url("/").toString(),
            )
            enqueueDirectSelection(server, seed.id, suggestedReply = "개웃기네")
            val items = listOf(seed, peer, unrelated)
            val result = recommender.recommend(context, items, topK = 1, expandReactionVectors = 10)
            val recs = result.reactionOptions.single().recommendations
            assertEquals(3, recs.size)
            assertEquals(seed.id, recs[0].item.id)
            assertTrue(recs[0].isAiPowered)
            assertEquals(peer.id, recs[1].item.id)
            assertFalse(recs[1].isAiPowered)
            assertEquals(unrelated.id, recs[2].item.id)
            assertFalse(recs[2].isAiPowered)
        }
    }

    @Test
    fun gridLocatorPreservesServerInsertionOrderWhenDetailIdxIsDescending() {
        val a1 = DcConItem(id = 10, packName = "얀르콘", title = "a1", dcConPackageIdx = "148254", dcConDetailIdx = "4768991")
        val a2 = DcConItem(id = 11, packName = "얀르콘", title = "a2", dcConPackageIdx = "148254", dcConDetailIdx = "4768990")
        val a3 = DcConItem(id = 12, packName = "얀르콘", title = "a3", dcConPackageIdx = "148254", dcConDetailIdx = "4768989")

        val positions = com.dccon.aihelper.model.DcConGridLocator.buildPositions(listOf(a3, a1, a2))
        assertEquals(0, positions[a1.id]?.indexInPack)
        assertEquals(1, positions[a2.id]?.indexInPack)
        assertEquals(2, positions[a3.id]?.indexInPack)
    }

    @Test
    fun includesPostBodyAndKeepsGptPicksAheadOfLocalCandidates() = runBlocking {
        MockWebServer().use { server ->
            val queries = mutableListOf<String>()
            val store = InMemoryVectorStore().apply {
                upsert(seed.id, byteArrayOf(127, 0))
                upsert(peer.id, byteArrayOf(120, 15))
                upsert(unrelated.id, byteArrayOf(20, 120))
            }
            val recommender = OpenAiIconRecommender(
                accessTokenProvider = { "test-token" },
                rankReactionsLocallyProvider = { false },
                queryEmbedder = { queries.add(it); byteArrayOf(127, 0) },
                vectorStore = store,
                httpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
                baseUrl = server.url("/").toString(),
            )
            enqueueDirectSelection(server, seed.id, suggestedReply = "개웃기네")
            val result = recommender.recommend(context, listOf(seed, peer, unrelated),
                topK = 1, expandReactionVectors = 2)
            assertTrue(queries.first().contains(context.postTitle))
            assertTrue(queries.first().contains(context.postBodySnippet))
            assertEquals(listOf(seed, peer, unrelated), result.reactionOptions.single().recommendations.map { it.item })
        }
    }

    private fun recommender(server: MockWebServer, taste: UserTasteStore) = OpenAiIconRecommender(
        accessTokenProvider = { "test-token" },
        rankReactionsLocallyProvider = { false },
        httpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
        baseUrl = server.url("/").toString(),
        tasteStore = taste,
    )

    private fun enqueueDirectSelection(server: MockWebServer, id: Long, suggestedReply: String? = null) {
        val reply = JsonPrimitive(suggestedReply.orEmpty())
        val reactions = """{"reactionOptions":[{"label":"폭소","subtitle":"웃길 때","suggestedReply":$reply}]}"""
        val selection = """{"reactionOptions":[{"reactionId":"ai_0","items":[{"id":$id,"score":0.95}]}]}"""
        for (output in listOf(reactions, selection)) {
            server.enqueue(MockResponse().setBody(buildJsonObject {
                put("status", "completed")
                put("output_text", output)
            }.toString()))
        }
    }
}
