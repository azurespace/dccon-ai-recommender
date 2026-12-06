package com.dccon.aihelper.ai

import com.dccon.aihelper.model.DcConItem
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DcConVisionDescriberTest {

    @Test
    fun generatesDescriptionUsingVisionInputImage() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "output": [
                        {
                          "type": "message",
                          "content": [
                            {
                              "type": "output_text",
                              "text": "{\"description\":\"어이없는 말을 들었을 때 멍한 표정으로 쳐다보는 반응\"}"
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.start()

        try {
            val describer = DcConVisionDescriber(
                accessTokenProvider = { "test-oauth-token" },
                modelProvider = { "gpt-4o-mini" },
                imageUrlResolver = { uri -> uri },
                baseUrl = server.url("/v1/").toString(),
            )
            val item = DcConItem(
                id = 1L,
                packName = "케장콘",
                title = "어이없음",
                tags = listOf("당황", "황당"),
                imageUri = "https://dcimg5.dcinside.com/dccon.php?no=12345",
            )

            val result = describer.generateDescription(item)
            assertNull(result.errorMessage)
            assertTrue(result.usedVision)
            assertEquals("어이없는 말을 들었을 때 멍한 표정으로 쳐다보는 반응", result.description)

            val recorded = server.takeRequest()
            assertEquals("Bearer test-oauth-token", recorded.getHeader("Authorization"))
            val bodyStr = recorded.body.readUtf8()
            assertTrue(bodyStr.contains("\"input_image\""))
            assertTrue(bodyStr.contains("https://dcimg5.dcinside.com/dccon.php?no=12345"))
            assertTrue(bodyStr.contains("당황, 황당"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun returnsErrorWhenNotSignedIn() = runTest {
        val describer = DcConVisionDescriber(
            accessTokenProvider = { null },
            imageUrlResolver = { it },
        )
        val result = describer.generateDescription(
            DcConItem(packName = "테스트팩", title = "테스트", tags = listOf("웃김")),
        )
        assertNull(result.description)
        assertFalse(result.usedVision)
        assertNotNull(result.errorMessage)
    }
}
