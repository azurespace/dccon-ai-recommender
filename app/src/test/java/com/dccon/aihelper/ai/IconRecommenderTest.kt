package com.dccon.aihelper.ai

import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.ScreenContext
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IconRecommenderTest {
    private val context = ScreenContext(postTitle = "고양이가 너무 귀엽다")
    private val cat = DcConItem(1L, "동물", "고양이")
    private val happy = DcConItem(2L, "감정", "기쁨", favorite = true, useCount = 10)
    private val items = listOf(happy, cat)

    @Test
    fun defaultModeRequestsOnlyReactionsAndRanksCandidatesByLocalSimilarity() = runBlocking {
        MockWebServer().use { server ->
            val other = DcConItem(3L, "다른 팩", "세 번째 콘")
            val catalog = listOf(cat, happy, other)
            val store = InMemoryVectorStore().apply {
                upsert(cat.id, byteArrayOf(127, 0))
                upsert(happy.id, byteArrayOf(0, 127))
                upsert(other.id, byteArrayOf(90, 90))
            }
            val recommender = OpenAiIconRecommender(
                accessTokenProvider = { "test-token" },
                queryEmbedder = { query ->
                    when {
                        query.startsWith("같이 웃기") -> byteArrayOf(127, 0)
                        query.startsWith("위로하기") -> byteArrayOf(0, 127)
                        else -> byteArrayOf(90, 90)
                    }
                },
                vectorStore = store,
                baseUrl = server.url("/").toString(),
            )
            val reactions = """{"reactionOptions":[
                {"label":"같이 웃기","subtitle":"가볍게 웃기","suggestedReply":"ㅋㅋ"},
                {"label":"위로하기","subtitle":"다정하게 위로","suggestedReply":"힘내"},
                {"label":"놀라기","subtitle":"뜻밖이라 놀람","suggestedReply":"엥"},
                {"label":"칭찬하기","subtitle":"귀여움에 감탄","suggestedReply":"귀엽네"},
                {"label":"경험 공유","subtitle":"비슷한 경험 떠올림","suggestedReply":"우리집도 그럼"},
                {"label":"여섯째","subtitle":"반응 수 초과","suggestedReply":""}]}"""
            server.enqueue(MockResponse().setBody(
                """{"status":"completed","output_text":${JsonPrimitive(reactions)}}""",
            ))
            val result = recommender.recommend(context, catalog, topK = 2, screenshotsBase64 = listOf("abc123"))
            assertEquals(listOf("같이 웃기", "위로하기", "놀라기", "칭찬하기", "경험 공유"), result.reactionOptions.map { it.label })
            assertEquals(listOf(cat, other), result.reactionOptions[0].recommendations.map { it.item })
            assertEquals(listOf(happy, other), result.reactionOptions[1].recommendations.map { it.item })
            assertTrue(result.reactionOptions.flatMap { it.recommendations }.none { it.isAiPowered })

            val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            val content = body.getValue("input").jsonArray.single().jsonObject.getValue("content").jsonArray
            assertFalse(content.first().jsonObject.getValue("text").jsonPrimitive.content.contains("디시콘 후보 카탈로그"))
            assertFalse(content.first().jsonObject.getValue("text").jsonPrimitive.content.contains(other.title))
            assertEquals("data:image/jpeg;base64,abc123", content[1].jsonObject.getValue("image_url").jsonPrimitive.content)
            val format = body.getValue("text").jsonObject.getValue("format").jsonObject
            assertTrue(body.getValue("instructions").jsonPrimitive.content.contains("서로 다른 예상 반응을 5개 제시하세요"))
            assertEquals("expected_reactions", format.getValue("name").jsonPrimitive.content)
            val fields = format.getValue("schema").jsonObject.getValue("properties").jsonObject
                .getValue("reactionOptions").jsonObject.getValue("items").jsonObject.getValue("properties").jsonObject
            assertEquals(setOf("label", "subtitle", "suggestedReply"), fields.keys)
        }
    }

    @Test
    fun sendsSelectedEffortAndKeysCachedResultsByEffort() = runBlocking {
        MockWebServer().use { server ->
            var model = "gpt-6.2-sol"
            var effort = "high"
            val recommender = OpenAiIconRecommender(
                accessTokenProvider = { "test-token" },
                rankReactionsLocallyProvider = { false },
                modelProvider = { model },
                effortProvider = { effort },
                baseUrl = server.url("/v1/").toString(),
            )
            for (choice in listOf("high", "ultra", "auto", "none")) {
                if (choice == "none") model = "gpt-6-sol"
                effort = choice
                server.enqueue(oneReaction())
                server.enqueue(responsesBody("""{"reactionOptions":[{"reactionId":"ai_0","items":[{"id":1,"score":1}]}]}"""))
                assertNull(recommender.getCachedRecommendation(context, items, 1))
                assertTrue(recommender.recommend(context, items, 1).recommendations.single().isAiPowered)
                repeat(2) {
                    val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    assertEquals(model, body.getValue("model").jsonPrimitive.content)
                    assertEquals(choice.takeUnless { it == "auto" }, body["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)
                }
                assertNotNull(recommender.getCachedRecommendation(context, items, 1))
            }
            assertNull(ReasoningEffort.effective("gpt-4o-mini", "high"))
            assertNull(ReasoningEffort.effective("gpt-6-luna", "ultra"))
        }
    }

    @Test
    fun ranksKoreanContextBeforeFavoriteAndUseCount() {
        val recommender = LocalKeywordRecommender()
        val result = recommender.recommend(context, items, topK = 1)
        assertEquals(cat, result.single().item)
        assertTrue(result.single().reason.contains("고양이"))
        assertFalse(result.single().isAiPowered)
        assertEquals(happy, recommender.recommend(ScreenContext(), items, 1).single().item)
        assertTrue(recommender.recommend(context, items, 0).isEmpty())
    }

    @Test
    fun readsCompletedResponsesStream() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(oneReaction())
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                """
                    event: response.output_text.delta
                    data: {"type":"response.output_text.delta","delta":"{"}

                    event: response.completed
                    data: {"type":"response.completed","response":{"status":"completed","output_text":"{\"reactionOptions\":[{\"reactionId\":\"ai_0\",\"items\":[{\"id\":1,\"score\":1}]}]}"}}

                """.trimIndent(),
            ))
            val result = recommender(server).recommend(context, items, topK = 1)
            assertEquals(cat, result.recommendations.single().item)
            assertTrue(result.recommendations.single().isAiPowered)
        }
    }

    @Test
    fun sendsResponsesRequestAndMapsKnownUniqueIds() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(oneReaction())
            server.enqueue(MockResponse().setBody("""
                {"status":"completed","output":[
                  {"type":"reasoning"},
                  {"type":"message","content":[{"type":"output_text","text":
                    "{\"reactionOptions\":[{\"reactionId\":\"ai_0\",\"items\":[
                    {\"id\":99,\"score\":1},{\"id\":2,\"score\":0.95},
                    {\"id\":2,\"score\":0.9},{\"id\":1,\"score\":0.8}]}]}"
                  }]}
                ]}
            """.trimIndent().replace("\n", "")))

            val result = recommender(server).recommend(context, items, topK = 2)
            assertEquals(listOf(happy, cat), result.recommendations.map { it.item })
            assertTrue(result.recommendations.all { it.isAiPowered })
            assertEquals("gpt-4o-mini", result.modelUsed)
            assertNull(result.fallbackNotice)

            requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertEquals("/v1/responses", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            val format = body.getValue("text").jsonObject.getValue("format").jsonObject
            assertEquals("json_schema", format.getValue("type").jsonPrimitive.content)
            val input = body.getValue("input").jsonArray
                .single().jsonObject
                .getValue("content").jsonArray
                .single().jsonObject
                .getValue("text").jsonPrimitive.content
            assertTrue(input.contains(context.postTitle))
            assertTrue(input.contains(happy.title))
        }
    }

    @Test
    fun fallsBackOnApiErrorOrMissingCredentials() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Rate limit"}}"""))
            val failed = recommender(server).recommend(context, items, topK = 1)
            assertEquals(cat, failed.recommendations.single().item)
            assertFalse(failed.recommendations.single().isAiPowered)
            assertNotNull(failed.fallbackNotice)

            val missingToken = recommender(server, token = null).recommend(context, items, topK = 1)
            assertEquals(cat, missingToken.recommendations.single().item)
            assertTrue(requireNotNull(missingToken.fallbackNotice).contains("로그인"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun sendsSeparateCatalogsAndAcceptsPicksFromTheMatchingReactionOnly() = runBlocking {
        val largeCatalog = (1L..1_200L).map { DcConItem(it, "팩${it % 20}", "콘$it") }
        val store = InMemoryVectorStore().apply {
            for (item in largeCatalog) {
                val vector = when {
                    item.id == 888L -> byteArrayOf(127, 0)
                    item.id == 777L -> byteArrayOf(0, 127)
                    item.id % 2L == 0L -> byteArrayOf(120, -127)
                    else -> byteArrayOf(-127, 120)
                }
                upsert(item.id, vector)
            }
        }

        MockWebServer().use { server ->
            server.enqueue(responsesBody("""{"reactionOptions":[
                {"label":"위로·공감","subtitle":"따뜻하게 달랠 때","suggestedReply":"힘내라"},
                {"label":"비꼼·놀리기","subtitle":"유쾌하게 놀릴 때","suggestedReply":""},
                {"label":"격려하기","subtitle":"다음 시험을 응원","suggestedReply":""},
                {"label":"함께 아쉬워하기","subtitle":"아쉬움 공유","suggestedReply":""},
                {"label":"경험 떠올리기","subtitle":"비슷한 상황 언급","suggestedReply":""},
                {"label":"여섯째","subtitle":"반응 수 초과","suggestedReply":""}]}"""))
            server.enqueue(responsesBody("""{"reactionOptions":[
                {"reactionId":"ai_1","items":[{"id":888,"score":0.99},{"id":777,"score":0.91}]},
                {"reactionId":"ai_0","items":[{"id":777,"score":0.99},{"id":888,"score":0.96}]},
                {"reactionId":"ai_2","items":[{"id":888,"score":0.85}]},
                {"reactionId":"ai_3","items":[{"id":888,"score":0.8}]},
                {"reactionId":"ai_4","items":[{"id":777,"score":0.75}]}]}"""))
            val recommender = OpenAiIconRecommender(
                accessTokenProvider = { "test-token" },
                rankReactionsLocallyProvider = { false },
                queryEmbedder = { query ->
                    when {
                        query.startsWith("비꼼") || query.startsWith("경험") -> byteArrayOf(0, 127)
                        query.startsWith("오늘 시험") -> byteArrayOf(90, 90)
                        else -> byteArrayOf(127, 0)
                    }
                },
                vectorStore = store,
                httpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
                baseUrl = server.url("/").toString(),
            )
            val result = recommender.recommend(ScreenContext(postTitle = "오늘 시험 망했다"), largeCatalog, topK = 2)
            assertEquals(listOf("위로·공감", "비꼼·놀리기", "격려하기", "함께 아쉬워하기", "경험 떠올리기"), result.reactionOptions.map { it.label })
            assertEquals("힘내라", result.reactionOptions.first().suggestedReply)
            assertTrue(result.reactionOptions.flatMap { it.recommendations }.all { it.isAiPowered && it.reason.isEmpty() })
            assertEquals(listOf(888L, 777L, 888L, 888L, 777L), result.reactionOptions.map { it.recommendations.single().item.id })

            val reactionRequest = Json.parseToJsonElement(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()).jsonObject
            val selectionRequest = Json.parseToJsonElement(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()).jsonObject
            assertTrue(reactionRequest.getValue("instructions").jsonPrimitive.content.contains("서로 다른 예상 반응을 5개 제시하세요"))
            assertFalse(reactionRequest.toString().contains("후보 카탈로그"))
            assertFalse(selectionRequest.getValue("instructions").jsonPrimitive.content.contains("reason"))
            val iconSchema = selectionRequest.getValue("text").jsonObject.getValue("format").jsonObject.getValue("schema").jsonObject
                .getValue("properties").jsonObject.getValue("reactionOptions").jsonObject
                .getValue("items").jsonObject.getValue("properties").jsonObject.getValue("items").jsonObject
                .getValue("items").jsonObject
            assertEquals(setOf("id", "score"), iconSchema.getValue("properties").jsonObject.keys)
            assertEquals(listOf("id", "score"), iconSchema.getValue("required").jsonArray.map { it.jsonPrimitive.content })
            val input = selectionRequest.getValue("input").jsonArray.single().jsonObject
                .getValue("content").jsonArray.single().jsonObject.getValue("text").jsonPrimitive.content
            val comfort = input.substringAfter("reactionId: ai_0").substringBefore("reactionId: ai_1")
            val teasing = input.substringAfter("reactionId: ai_1").substringBefore("reactionId: ai_2")
            assertTrue(comfort.contains("888|"))
            assertFalse(comfort.contains("777|"))
            assertTrue(teasing.contains("777|"))
            assertFalse(teasing.contains("888|"))
            assertEquals(12, comfort.lineSequence().count { it.firstOrNull()?.isDigit() == true })
            assertFalse(input.contains("reactionId: ai_5"))
        }
    }

    @Test
    fun keepsExpectedReactionsAndLocalCandidatesWhenSelectionFails() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(oneReaction())
            server.enqueue(MockResponse().setResponseCode(429))
            val recommender = recommender(server)
            val result = recommender.recommend(context, items, topK = 1)
            assertEquals("같이 웃기", result.reactionOptions.single().label)
            assertEquals(cat, result.recommendations.single().item)
            assertFalse(result.recommendations.single().isAiPowered)
            assertNotNull(result.fallbackNotice)
            assertNull(recommender.getCachedRecommendation(context, items, topK = 1))
        }
    }

    private fun responsesBody(output: String) = MockResponse().setBody(
        """{"status":"completed","output_text":${JsonPrimitive(output)}}""",
    )

    private fun oneReaction() = responsesBody(
        """{"reactionOptions":[{"label":"같이 웃기","subtitle":"재미있는 글","suggestedReply":"ㅋㅋ"}]}""",
    )

    private fun recommender(server: MockWebServer, token: String? = "test-token") =
        OpenAiIconRecommender(
            accessTokenProvider = { token },
            rankReactionsLocallyProvider = { false },
            httpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
            baseUrl = server.url("/").toString(),
        )
}
