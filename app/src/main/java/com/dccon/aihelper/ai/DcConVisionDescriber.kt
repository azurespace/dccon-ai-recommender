package com.dccon.aihelper.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.dccon.aihelper.auth.ChatGptTokenStore
import com.dccon.aihelper.auth.SignInWithChatGptManager
import com.dccon.aihelper.auth.awaitSuccessfulBody
import com.dccon.aihelper.model.DcConItem
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class DescriptionGenerationResult(
    val description: String? = null,
    val usedVision: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Generates a concise Korean usage description for a DCCon icon by analyzing its image
 * (via OpenAI Responses API `input_image`) together with its pack name, title, and original tags.
 * Results are intended to be cached in Room DB so each icon is only analyzed once.
 */
class DcConVisionDescriber(
    private val accessTokenProvider: suspend () -> String?,
    private val modelProvider: () -> String = { "gpt-4o-mini" },
    private val imageUrlResolver: suspend (String) -> String?,
    httpClient: OkHttpClient = OkHttpClient(),
    baseUrl: String = "https://api.openai.com/v1/",
    private val effortProvider: () -> String = { "low" },
) {
    constructor(
        context: Context,
        authManager: SignInWithChatGptManager,
        tokenStore: ChatGptTokenStore,
        httpClient: OkHttpClient = OkHttpClient(),
        baseUrl: String = "https://api.openai.com/v1/",
    ) : this(
        accessTokenProvider = authManager::getValidAccessToken,
        modelProvider = { tokenStore.settings.value.modelName },
        effortProvider = { tokenStore.settings.value.reasoningEffort },
        imageUrlResolver = { uri -> resolveImageForApi(context.applicationContext, uri) },
        httpClient = httpClient,
        baseUrl = baseUrl,
    )

    private val http = httpClient.newBuilder()
        .followRedirects(false)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    private val endpoint = (baseUrl.trimEnd('/').toHttpUrl()).let { url ->
        url.newBuilder().apply {
            if (url.encodedPath == "/") addPathSegment("v1")
            addPathSegment("responses")
        }.build()
    }

    suspend fun generateDescription(item: DcConItem): DescriptionGenerationResult {
        return try {
            val token = accessTokenProvider()?.takeIf(String::isNotBlank)
                ?: return DescriptionGenerationResult(
                    errorMessage = "ChatGPT에 먼저 로그인해 주세요.",
                )

            val rawUri = item.imageUri?.trim()?.takeIf(String::isNotEmpty)
            val resolvedImageUrl = if (rawUri != null) imageUrlResolver(rawUri) else null
            val usedVision = resolvedImageUrl != null

            val model = modelProvider().trim().ifEmpty { "gpt-4o-mini" }
            val body = buildRequest(model, item, resolvedImageUrl)
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val payload = http.newCall(request).awaitSuccessfulBody()
            val description = parseDescription(payload)?.trim()?.takeIf(String::isNotEmpty)
                ?: return DescriptionGenerationResult(
                    usedVision = usedVision,
                    errorMessage = "AI 응답에서 설명을 추출하지 못했습니다.",
                )

            DescriptionGenerationResult(
                description = description,
                usedVision = usedVision,
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            DescriptionGenerationResult(
                errorMessage = "설명 생성에 실패했습니다: ${exception.message ?: "네트워크 오류"}",
            )
        }
    }

    private fun buildRequest(model: String, item: DcConItem, imageUrl: String?): JsonObject {
        val tagsText = if (item.tags.isEmpty()) "(없음)" else item.tags.joinToString(", ")
        val promptText = buildString {
            appendLine("다음 디시인사이드 디시콘을 언제 쓰면 가장 자연스러운지 한국어로 1~2문장(최대 70자)으로 요약해 주세요.")
            if (imageUrl != null) {
                appendLine("이미지의 표정, 분위기, 그림 안 대사/텍스트를 중심으로 설명하세요.")
            } else {
                appendLine("이미지가 없으므로 팩 이름, 아이콘 이름, 기존 태그를 바탕으로 사용 상황을 요약하세요.")
            }
            appendLine("디시콘 팩: ${item.packName}")
            appendLine("아이콘 이름: ${item.title}")
            appendLine("기존 태그: $tagsText")
            append("응답은 반드시 {\"description\":\"...\"} JSON 형식으로만 반환하세요.")
        }

        val userContent = buildJsonArray {
            add(buildJsonObject {
                put("type", "input_text")
                put("text", promptText)
            })
            if (imageUrl != null) {
                add(buildJsonObject {
                    put("type", "input_image")
                    put("image_url", imageUrl)
                    put("detail", "low")
                })
            }
        }

        return buildJsonObject {
            put("model", model)
            putReasoningEffort(ReasoningEffort.effective(model, effortProvider()))
            put("instructions", SYSTEM_INSTRUCTIONS)
            put("input", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userContent)
                })
            })
            put("store", false)
            put("stream", true)
            put("text", buildJsonObject {
                put("format", buildJsonObject {
                    put("type", "json_schema")
                    put("name", "dccon_description")
                    put("strict", true)
                    put("schema", buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", false)
                        put("required", buildJsonArray { add(JsonPrimitive("description")) })
                        put("properties", buildJsonObject {
                            put("description", buildJsonObject {
                                put("type", "string")
                                put("description", "Concise Korean usage description (1-2 sentences, max 70 chars)")
                            })
                        })
                    })
                })
            })
        }
    }

    private fun parseDescription(payload: String): String? {
        val root = if (payload.trimStart().startsWith("{")) {
            json.parseToJsonElement(payload) as? JsonObject ?: return null
        } else {
            extractCompletedStreamResponse(payload) ?: return null
        }
        val text = (root["output_text"] as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
            ?: extractOutputText(root["output"] as? JsonArray)
            ?: return null

        val cleaned = text.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        return runCatching {
            json.decodeFromString(DescriptionPayload.serializer(), cleaned).description
        }.getOrElse {
            cleaned.takeIf { it.isNotBlank() && !it.startsWith("{") }
        }
    }

    private fun extractOutputText(output: JsonArray?): String? {
        if (output == null) return null
        val parts = buildList {
            for (element in output) {
                val obj = element as? JsonObject ?: continue
                val content = obj["content"] as? JsonArray ?: continue
                for (item in content) {
                    val itemObj = item as? JsonObject ?: continue
                    val type = (itemObj["type"] as? JsonPrimitive)?.content
                    if (type == "output_text" || type == "text") {
                        val value = (itemObj["text"] as? JsonPrimitive)?.content
                        if (!value.isNullOrBlank()) add(value)
                    }
                }
            }
        }
        return parts.joinToString("\n").takeIf(String::isNotBlank)
    }

    private fun extractCompletedStreamResponse(payload: String): JsonObject? {
        val data = mutableListOf<String>()
        for (line in payload.lineSequence() + sequenceOf("")) {
            if (line.startsWith("data:")) data += line.removePrefix("data:").removePrefix(" ")
            if (line.isNotEmpty() || data.isEmpty()) continue
            val event = data.joinToString("\n")
            data.clear()
            if (event == "[DONE]") break
            val message = runCatching { json.parseToJsonElement(event) as? JsonObject }.getOrNull() ?: continue
            when ((message["type"] as? JsonPrimitive)?.content) {
                "response.completed" -> return message["response"] as? JsonObject
                "response.failed", "response.incomplete", "error" -> error("Stream failed")
            }
        }
        return null
    }

    @Serializable
    private data class DescriptionPayload(
        val description: String,
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        private const val SYSTEM_INSTRUCTIONS =
            "당신은 디시인사이드 디시콘 메타데이터 작성 도우미입니다. " +
                "디시콘 이미지와 기존 태그를 보고 표정·대사·추천 사용 상황을 간결한 한국어 한 줄로 요약하세요. " +
                "불필요한 접두사나 따옴표 없이 핵심 상황만 적으세요."

        /**
         * Resolves an imageUri into a value accepted by OpenAI Responses API `input_image.image_url`:
         * - `http://` or `https://` URLs are passed through directly.
         * - `data:` URIs are passed through directly.
         * - Local `content://` or `file://` URIs are decoded, downscaled to <= 512px,
         *   and JPEG-encoded as a `data:image/jpeg;base64,...` URI.
         */
        suspend fun resolveImageForApi(context: Context, imageUri: String): String? = withContext(Dispatchers.IO) {
            val trimmed = imageUri.trim()
            if (trimmed.startsWith("data:image/", ignoreCase = true)) {
                return@withContext trimmed
            }

            // DCInside CDN blocks hotlinking without Referer; fetch locally and send as base64 JPEG.
            if (trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
            ) {
                if (trimmed.contains("dcinside.com", ignoreCase = true)) {
                    return@withContext downloadAndEncodeImage(trimmed)
                }
                return@withContext trimmed
            }

            runCatching {
                val uri = Uri.parse(trimmed)
                val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@runCatching null
                encodeBytesAsDataUri(rawBytes)
            }.getOrNull()
        }

        private fun downloadAndEncodeImage(url: String): String? = runCatching {
            val client = OkHttpClient.Builder()
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Referer", "https://dccon.dcinside.com/")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 15; SM-F971N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
                )
                .get()
                .build()
            val bytes = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.bytes()
            } ?: return@runCatching null
            encodeBytesAsDataUri(bytes)
        }.getOrNull()

        private fun encodeBytesAsDataUri(rawBytes: ByteArray): String? {
            val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                ?: return null
            val scaled = scaleDownIfNeeded(bitmap, maxDim = 512)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            return "data:image/jpeg;base64,$b64"
        }

        private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= maxDim && h <= maxDim) return bitmap
            val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
            val targetW = (w * ratio).toInt().coerceAtLeast(1)
            val targetH = (h * ratio).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        }
    }
}
