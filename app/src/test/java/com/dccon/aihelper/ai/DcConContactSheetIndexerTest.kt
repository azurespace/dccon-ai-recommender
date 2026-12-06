package com.dccon.aihelper.ai

import com.dccon.aihelper.model.DcConItem
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DcConContactSheetIndexerTest {
    @Test
    fun sendsNumberedMetadataAndHighDetailSheetAndMapsResultsBySlot() = runTest {
        MockWebServer().use { server ->
            server.enqueue(semanticsResponse(
                """
                {"items":[
                  {"slot":2,"ocrCaption":" ","description":" 진심으로 고생한 상대를 격려할 때 쓰는 따뜻한 반응 ",
                   "reactionAxes":["위로","따봉"],"exampleReplies":[" 고생했다 ","이건 인정이지","잘 버텼네"]},
                  {"slot":1,"ocrCaption":" 아니 그게 됨? ","description":" 터무니없는 주장을 듣고 황당해서 되묻는 상황에 쓰는 반응 ",
                   "reactionAxes":["당황","잘못된 축"," 비꼼 ","당황"],
                   "exampleReplies":[" 아니 그게 말이 됨? ㅋㅋ ","누가 칼 들고 협박함?","진심으로 하는 말임?"]}
                ]}
                """.trimIndent(),
            ))
            val batch = listOf(
                DcConItem(id = 42, packName = "케장콘", title = "황당", tags = listOf("당황", "황당"), favorite = true),
                DcConItem(id = 7, packName = "응원콘", title = "고생했어", tags = listOf("수고")),
            )
            val dataUri = "data:image/jpeg;base64,dGVzdA=="
            val indexer = DcConContactSheetIndexer(
                accessTokenProvider = { "test-oauth-token" },
                modelProvider = { "gpt-4o-mini" },
                renderer = ContactSheetRenderer { items ->
                    assertEquals(batch, items)
                    dataUri
                },
                baseUrl = server.url("/v1/").toString(),
            )

            val result = indexer.indexBatch(batch)

            assertNull(result.errorMessage)
            assertTrue(result.usedVisionSheet)
            assertEquals(listOf(
                batch[0].copy(
                    ocrCaption = "아니 그게 됨?",
                    description = "터무니없는 주장을 듣고 황당해서 되묻는 상황에 쓰는 반응",
                    reactionAxes = listOf("당황", "비꼼"),
                    exampleReplies = listOf("아니 그게 말이 됨? ㅋㅋ", "누가 칼 들고 협박함?", "진심으로 하는 말임?"),
                ),
                batch[1].copy(
                    ocrCaption = "",
                    description = "진심으로 고생한 상대를 격려할 때 쓰는 따뜻한 반응",
                    reactionAxes = listOf("위로", "따봉"),
                    exampleReplies = listOf("고생했다", "이건 인정이지", "잘 버텼네"),
                ),
            ), result.updatedItems)

            val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertEquals("/v1/responses", request.path)
            assertEquals("Bearer test-oauth-token", request.getHeader("Authorization"))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            val content = body.getValue("input").jsonArray.single().jsonObject.getValue("content").jsonArray
            val inputText = content[0].jsonObject
            val inputImage = content[1].jsonObject
            assertEquals(JsonPrimitive("input_text"), inputText["type"])
            val prompt = inputText.getValue("text").jsonPrimitive.content
            assertTrue(prompt.contains("1. 팩 이름: 케장콘 | 제목: 황당 | 기존 태그: 당황, 황당"))
            assertTrue(prompt.contains("2. 팩 이름: 응원콘 | 제목: 고생했어 | 기존 태그: 수고"))
            assertEquals(JsonPrimitive("input_image"), inputImage["type"])
            assertEquals(JsonPrimitive("high"), inputImage["detail"])
            assertEquals(JsonPrimitive(dataUri), inputImage["image_url"])
            val format = body.getValue("text").jsonObject.getValue("format").jsonObject
            assertEquals(JsonPrimitive("json_schema"), format["type"])
            assertEquals(JsonPrimitive("dccon_batch_semantics"), format["name"])
            assertEquals(JsonPrimitive(true), format["strict"])
        }
    }

    @Test
    fun indexesFromMetadataWhenNoImageDecodes() = runTest {
        MockWebServer().use { server ->
            server.enqueue(semanticsResponse(
                """
                {"items":[{"slot":1,"ocrCaption":"","description":"상대가 뻔한 거짓말을 할 때 의심스러운 반응을 보이는 상황",
                  "reactionAxes":["의심"],"exampleReplies":["그걸 믿으라고?","출처 어디임?","뭔가 이상한데"]}]}
                """.trimIndent(),
            ))
            val indexer = DcConContactSheetIndexer(
                accessTokenProvider = { "test-token" },
                modelProvider = { "gpt-4o-mini" },
                renderer = ContactSheetRenderer { null },
                baseUrl = server.url("/").toString(),
            )

            val result = indexer.indexBatch(listOf(DcConItem(packName = "의심콘", title = "수상함")))

            assertNull(result.errorMessage)
            assertFalse(result.usedVisionSheet)
            assertTrue(result.updatedItems.single().isSemanticallyIndexed)
            assertEquals(listOf("의심"), result.updatedItems.single().reactionAxes)
            val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            val content = body.getValue("input").jsonArray.single().jsonObject.getValue("content").jsonArray
            assertEquals(JsonPrimitive("input_text"), content.single().jsonObject["type"])
        }
    }

    @Test
    fun returnsKoreanErrorWhenNotSignedIn() = runTest {
        val batch = listOf(DcConItem(packName = "테스트팩", title = "테스트"))
        val indexer = DcConContactSheetIndexer(
            accessTokenProvider = { null },
            modelProvider = { "gpt-4o-mini" },
            renderer = ContactSheetRenderer { error("Renderer should not run before authentication") },
        )

        val result = indexer.indexBatch(batch)

        assertEquals(batch, result.updatedItems)
        assertFalse(result.usedVisionSheet)
        assertEquals("ChatGPT에 먼저 로그인해 주세요.", result.errorMessage)
    }

    @Test
    fun reanalyzeHighPrecisionUsesSingleImageAndFlagshipModel() = runTest {
        val singleUri = "data:image/jpeg;base64,SINGLE_HI_RES"
        var singleCalled = false
        val renderer = object : ContactSheetRenderer {
            override suspend fun renderGridDataUri(items: List<DcConItem>): String? =
                error("Should use single high-res renderer, not 4x4 grid")

            override suspend fun renderSingleDataUri(item: DcConItem): String? {
                singleCalled = true
                return singleUri
            }
        }
        MockWebServer().use { server ->
            server.enqueue(semanticsResponse(
                """
                {"items":[{"slot":1,"ocrCaption":"진짜 개어이없네","description":"어이없고 황당한 글을 보고 정색하며 받아칠 때",
                  "reactionAxes":["당황","비꼼"],"exampleReplies":["진짜 개어이없네 ㅋㅋ","이게 말이 되냐"]}]}
                """.trimIndent(),
            ))
            val indexer = DcConContactSheetIndexer(
                accessTokenProvider = { "test-token" },
                modelProvider = { "gpt-4o-mini" },
                renderer = renderer,
                baseUrl = server.url("/").toString(),
            )
            val original = DcConItem(id = 7, packName = "테스트팩", title = "7", ocrCaption = "오인식된 글자")
            val result = indexer.reanalyzeHighPrecision(original)

            assertTrue(singleCalled)
            assertNull(result.errorMessage)
            assertTrue(result.usedVisionSheet)
            assertEquals("진짜 개어이없네", result.updatedItems.single().ocrCaption)

            val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(JsonPrimitive(DcConContactSheetIndexer.HIGH_PRECISION_MODEL), body["model"])
            assertEquals(JsonPrimitive("high"), body.getValue("reasoning").jsonObject["effort"])
            val content = body.getValue("input").jsonArray.single().jsonObject.getValue("content").jsonArray
            assertEquals(JsonPrimitive(singleUri), content[1].jsonObject["image_url"])
        }
    }

    private fun semanticsResponse(semantics: String): MockResponse = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody("""{"output":[{"type":"message","content":[{"type":"output_text","text":${JsonPrimitive(semantics)}}]}]}""")
}
