package com.dccon.aihelper.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.dccon.aihelper.auth.ChatGptTokenStore
import com.dccon.aihelper.auth.SignInWithChatGptManager
import com.dccon.aihelper.auth.awaitSuccessfulBody
import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.StandardReactionAxes
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

fun interface ContactSheetRenderer {
    suspend fun renderGridDataUri(items: List<DcConItem>): String?

    suspend fun renderSingleDataUri(item: DcConItem): String? = renderGridDataUri(listOf(item))
}

class AndroidContactSheetRenderer(context: Context, httpClient: OkHttpClient) : ContactSheetRenderer {
    private val contentResolver = context.applicationContext.contentResolver
    private val http = httpClient.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()

    override suspend fun renderGridDataUri(items: List<DcConItem>): String? = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext null
        require(items.size <= DcConContactSheetIndexer.BATCH_SIZE)

        val sheet = Bitmap.createBitmap(SHEET_SIZE, SHEET_SIZE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(sheet)
            canvas.drawColor(Color.rgb(30, 34, 45))
            val gridPaint = Paint().apply { color = Color.rgb(52, 57, 70) }
            for (line in 1 until GRID_DIMENSION) {
                val offset = (line * CELL_SIZE).toFloat()
                canvas.drawLine(offset, 0f, offset, SHEET_SIZE.toFloat(), gridPaint)
                canvas.drawLine(0f, offset, SHEET_SIZE.toFloat(), offset, gridPaint)
            }

            val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
            val labelBackground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt() }
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
            }

            // Download/decode all 16 cell thumbnails concurrently to cut latency ~10x
            val decodedBitmaps = coroutineScope {
                items.map { item ->
                    async(Dispatchers.IO) {
                        item.imageUri?.let(::decodeImage)
                    }
                }.awaitAll()
            }

            var hasImage = false
            try {
                repeat(DcConContactSheetIndexer.BATCH_SIZE) { index ->
                    ensureActive()
                    val x = (index % GRID_DIMENSION * CELL_SIZE).toFloat()
                    val y = (index / GRID_DIMENSION * CELL_SIZE).toFloat()
                    val bitmap = decodedBitmaps.getOrNull(index)
                    if (bitmap != null) {
                        val scale = minOf(184f / bitmap.width, 164f / bitmap.height)
                        val halfWidth = bitmap.width * scale / 2f
                        val halfHeight = bitmap.height * scale / 2f
                        val centerX = x + 100f
                        val centerY = y + 110f
                        val bounds = RectF(
                            centerX - halfWidth, centerY - halfHeight,
                            centerX + halfWidth, centerY + halfHeight,
                        )
                        canvas.drawBitmap(bitmap, null, bounds, imagePaint)
                        hasImage = true
                    }

                    val label = "#${index + 1}"
                    val labelBounds = RectF(x + 4f, y + 2f, x + 16f + labelPaint.measureText(label), y + 27f)
                    canvas.drawRoundRect(labelBounds, 4f, 4f, labelBackground)
                    canvas.drawText(label, x + 10f, y + 22f, labelPaint)
                }
            } finally {
                decodedBitmaps.forEach { it?.recycle() }
            }

            if (!hasImage) return@withContext null
            val output = ByteArrayOutputStream()
            if (!sheet.compress(Bitmap.CompressFormat.JPEG, 84, output)) return@withContext null
            "data:image/jpeg;base64,${Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)}"
        } finally {
            sheet.recycle()
        }
    }

    override suspend fun renderSingleDataUri(item: DcConItem): String? = withContext(Dispatchers.IO) {
        val bitmap = item.imageUri?.let(::decodeImage) ?: return@withContext null
        try {
            val maxDim = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
            val targetMax = when {
                maxDim < 256 -> 384f
                maxDim > 512 -> 512f
                else -> maxDim.toFloat()
            }
            val scale = targetMax / maxDim.toFloat()
            val outW = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val outH = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val canvasBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(canvasBitmap)
                canvas.drawColor(Color.rgb(34, 38, 48))
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                canvas.drawBitmap(bitmap, null, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), paint)
                val output = ByteArrayOutputStream()
                if (!canvasBitmap.compress(Bitmap.CompressFormat.JPEG, 94, output)) return@withContext null
                "data:image/jpeg;base64,${Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)}"
            } finally {
                canvasBitmap.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    internal fun decodeImage(imageUri: String): Bitmap? = try {
        val source = imageUri.trim()
        val url = source.toHttpUrlOrNull()
        when {
            url != null -> {
                val request = Request.Builder().url(url).apply {
                    if (url.host == "dcinside.com" || url.host.endsWith(".dcinside.com")) {
                        header("Referer", "https://dccon.dcinside.com/")
                        header("User-Agent", BROWSER_USER_AGENT)
                    }
                }.build()
                http.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        response.body?.bytes()?.let { bytes ->
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                    } else {
                        null
                    }
                }
            }
            source.startsWith("content://") -> contentResolver.openInputStream(Uri.parse(source))
                ?.use { stream ->
                    val bytes = stream.readBytes()
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            else -> null
        }
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val GRID_DIMENSION = 4
        const val CELL_SIZE = 200
        const val SHEET_SIZE = GRID_DIMENSION * CELL_SIZE
        const val BROWSER_USER_AGENT = "Mozilla/5.0 (Linux; Android 15; SM-F971N) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}

data class BatchIndexResult(
    val updatedItems: List<DcConItem>,
    val usedVisionSheet: Boolean,
    val errorMessage: String? = null,
)

class DcConContactSheetIndexer(
    private val accessTokenProvider: suspend () -> String?,
    private val modelProvider: () -> String,
    private val renderer: ContactSheetRenderer,
    httpClient: OkHttpClient = OkHttpClient(),
    baseUrl: String = "https://api.openai.com/v1/",
    private val effortProvider: () -> String = { "low" },
) {
    constructor(context: Context, authManager: SignInWithChatGptManager, tokenStore: ChatGptTokenStore) : this(
        accessTokenProvider = authManager::getValidAccessToken,
        modelProvider = { tokenStore.settings.value.modelName },
        effortProvider = { tokenStore.settings.value.reasoningEffort },
        renderer = AndroidContactSheetRenderer(context, OkHttpClient()),
    )

    private val http = httpClient.newBuilder()
        .followRedirects(false)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
    private val endpoint = baseUrl.trimEnd('/').toHttpUrl().let { url ->
        url.newBuilder().apply {
            if (url.encodedPath == "/") addPathSegment("v1")
            addPathSegment("responses")
        }.build()
    }

    suspend fun indexBatch(
        batch: List<DcConItem>,
        modelOverride: String? = null,
        effortOverride: String? = null,
        highPrecisionSingle: Boolean = false,
    ): BatchIndexResult {
        if (batch.size !in 1..BATCH_SIZE) {
            return BatchIndexResult(batch, false, "디시콘을 한 번에 1개부터 ${BATCH_SIZE}개까지 분석할 수 있습니다.")
        }

        var usedVisionSheet = false
        return try {
            val token = accessTokenProvider()?.trim()?.takeIf(String::isNotEmpty)
                ?: return BatchIndexResult(batch, false, "ChatGPT에 먼저 로그인해 주세요.")
            val imageDataUri = if (highPrecisionSingle && batch.size == 1) {
                renderer.renderSingleDataUri(batch.first())
            } else {
                renderer.renderGridDataUri(batch)
            }
            usedVisionSheet = imageDataUri != null
            val requestBody = buildRequest(
                batch = batch,
                gridDataUri = imageDataUri,
                modelOverride = modelOverride,
                effortOverride = effortOverride,
                highPrecisionSingle = highPrecisionSingle && batch.size == 1,
            )
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $token")
                .post(requestBody.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val semantics = parseResponse(http.newCall(request).awaitSuccessfulBody())
                .filter { it.slot in 1..batch.size }
                .groupBy { it.slot }
            val updatedItems = batch.mapIndexed { index, item ->
                val match = semantics[index + 1]?.singleOrNull() ?: return@mapIndexed item
                item.copy(
                    ocrCaption = match.ocrCaption.trim(),
                    description = match.description.trim(),
                    reactionAxes = match.reactionAxes.map(String::trim)
                        .filter { it in StandardReactionAxes.ALL }.distinct().take(3),
                    exampleReplies = match.exampleReplies.map(String::trim).filter(String::isNotEmpty).take(5),
                )
            }
            val error = if (semantics.values.none { it.size == 1 }) {
                "AI 응답에서 디시콘 분석 결과를 찾을 수 없습니다."
            } else {
                null
            }
            BatchIndexResult(updatedItems, usedVisionSheet, error)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            runCatching { Log.w("DcConSheetIndexer", "Batch index failed", exception) }
            BatchIndexResult(batch, usedVisionSheet, "디시콘 분석 실패: ${exception.message?.take(160) ?: "오류"}")
        }
    }

    /**
     * Re-recognizes a single DCCon icon at full high resolution (no 4x4 grid downscaling)
     * using a flagship Vision model and high reasoning effort for maximum Korean OCR accuracy.
     */
    suspend fun reanalyzeHighPrecision(
        item: DcConItem,
        modelOverride: String = HIGH_PRECISION_MODEL,
        effortOverride: String = HIGH_PRECISION_EFFORT,
    ): BatchIndexResult = indexBatch(
        batch = listOf(item),
        modelOverride = modelOverride,
        effortOverride = effortOverride,
        highPrecisionSingle = true,
    )

    private fun buildRequest(
        batch: List<DcConItem>,
        gridDataUri: String?,
        modelOverride: String? = null,
        effortOverride: String? = null,
        highPrecisionSingle: Boolean = false,
    ): JsonObject = buildJsonObject {
        val model = modelOverride?.trim()?.takeIf(String::isNotEmpty)
            ?: modelProvider().trim().ifEmpty { "gpt-4o-mini" }
        val effort = effortOverride?.trim()?.takeIf(String::isNotEmpty) ?: effortProvider()
        put("model", model)
        putReasoningEffort(ReasoningEffort.effective(model, effort))
        put(
            "instructions",
            if (highPrecisionSingle) {
                "당신은 디시인사이드 디시콘 초정밀 OCR·시맨틱 분석기입니다. " +
                    "이전 자동 인식에서 그림 속 텍스트가 잘못 읽혔거나 누락되어 고해상도 단일 원본 이미지를 다시 분석합니다. " +
                    "스티커 안의 한글·영어·숫자·특수문자 대사(ocrCaption)를 손글씨·왜곡 폰트·말풍선·작은 자막까지 한 글자도 틀리지 않게 정확히 받아적고, " +
                    "표정과 사용 상황 요약(description), 표준 반응축(reactionAxes), 실제 댓글 예시문(exampleReplies)을 정확한 JSON으로 추출하세요."
            } else {
                "당신은 디시인사이드 디시콘 시맨틱 인덱서입니다. " +
                    "번호가 매겨진 격자 이미지와 기존 메타데이터를 보고 각 디시콘의 그림 안 대사(ocrCaption), " +
                    "표정과 사용 상황 요약(description), 표준 반응축(reactionAxes), " +
                    "그리고 실제로 이 콘을 달 법한 댓글 예시문(exampleReplies)을 정확한 JSON으로 추출하세요."
            },
        )
        put("input", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "input_text")
                        put("text", buildPrompt(batch, gridDataUri != null, highPrecisionSingle))
                    })
                    if (gridDataUri != null) {
                        add(buildJsonObject {
                            put("type", "input_image")
                            put("image_url", gridDataUri)
                            put("detail", "high")
                        })
                    }
                })
            })
        })
        put("store", false)
        put("stream", true)
        put("text", buildJsonObject {
            put("format", buildJsonObject {
                put("type", "json_schema")
                put("name", "dccon_batch_semantics")
                put("strict", true)
                put("schema", batchSchema())
            })
        })
    }

    private fun buildPrompt(
        batch: List<DcConItem>,
        hasSheet: Boolean,
        highPrecisionSingle: Boolean = false,
    ): String = buildString {
        if (highPrecisionSingle) {
            appendLine("첨부된 단일 디시콘 원본 이미지를 정밀 판독해 slot=1 항목 1개를 작성하세요.")
            appendLine("ocrCaption에는 이미지 안에 그려진 모든 대사·문구·자막을 오타 없이 그대로 옮겨 적으세요(줄바꿈은 공백으로). 문구가 아예 없으면 빈 문자열을 쓰세요.")
            appendLine("기존 제목이 숫자뿐이거나 틀렸을 수 있으므로 반드시 실제 이미지 속 글자를 최우선으로 신뢰하세요.")
        } else {
            appendLine("아래 디시콘마다 번호와 같은 slot 값을 사용해 항목을 하나씩 작성하세요.")
            if (hasSheet) {
                appendLine("각 번호에 해당하는 이미지 칸(#1, #2 등)의 표정과 대사를 살펴보세요.")
                appendLine("ocrCaption에는 칸 번호를 제외하고 스티커에 쓰인 한국어 대사나 문구를 그대로 옮기세요.")
                appendLine("칸이 비어 있으면 메타데이터를 사용하고, 확인할 수 있는 문구가 없으면 빈 문자열을 쓰세요.")
            } else {
                appendLine("팩 이름, 제목, 기존 태그만 참고하고 ocrCaption은 빈 문자열로 쓰세요.")
            }
        }
        appendLine("description에는 뉘앙스와 사용 상황을 한국어 25~55자로 요약하세요.")
        appendLine("reactionAxes는 다음 중 1~3개를 고르세요: ${StandardReactionAxes.ALL.joinToString()}")
        appendLine("exampleReplies에는 이 디시콘을 달 법한 짧고 자연스러운 디시인사이드 댓글이나 상황을 3~5개 쓰세요.")
        appendLine("댓글 예시: \"아니 그게 말이 됨? ㅋㅋ\", \"누가 칼 들고 협박함?\"")
        batch.forEachIndexed { index, item ->
            appendLine("${index + 1}. 팩 이름: ${item.packName} | 제목: ${item.title} | 기존 태그: ${item.tags.joinToString()}")
        }
    }

    private fun batchSchema(): JsonObject = objectSchema(
        "items" to arraySchema(
            objectSchema(
                "slot" to buildJsonObject {
                    put("type", "integer")
                },
                "ocrCaption" to stringSchema,
                "description" to stringSchema,
                "reactionAxes" to arraySchema(buildJsonObject {
                    put("type", "string")
                    put("enum", JsonArray(StandardReactionAxes.ALL.map(::JsonPrimitive)))
                }),
                "exampleReplies" to arraySchema(stringSchema),
            ),
        ),
    )

    private fun objectSchema(vararg fields: Pair<String, JsonObject>): JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        put("required", JsonArray(fields.map { JsonPrimitive(it.first) }))
        put("properties", JsonObject(fields.toMap()))
    }

    private fun arraySchema(itemSchema: JsonObject): JsonObject = buildJsonObject {
        put("type", "array")
        put("items", itemSchema)
    }

    private fun parseResponse(payload: String): List<ItemSemantics> {
        val root = if (payload.trimStart().startsWith("{")) {
            json.parseToJsonElement(payload) as? JsonObject ?: return emptyList()
        } else {
            completedStreamEnvelope(payload) ?: return emptyList()
        }
        val outputText = root.string("output_text")?.takeIf(String::isNotBlank) ?: buildString {
            for (message in (root["output"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                for (part in (message["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                    if (part.string("type") in listOf(null, "output_text", "text")) append(part.string("text").orEmpty())
                }
            }
        }
        if (outputText.isBlank()) return emptyList()
        return json.decodeFromString<BatchSemantics>(outputText).items
    }

    private fun completedStreamEnvelope(payload: String): JsonObject? {
        val data = mutableListOf<String>()
        for (line in payload.lineSequence() + sequenceOf("")) {
            if (line.startsWith("data:")) data += line.removePrefix("data:").removePrefix(" ")
            if (line.isNotEmpty() || data.isEmpty()) continue
            val event = data.joinToString("\n")
            data.clear()
            if (event == "[DONE]") break
            val message = runCatching { json.parseToJsonElement(event) as? JsonObject }.getOrNull() ?: continue
            when (message.string("type")) {
                "response.completed" -> return message["response"] as? JsonObject
                "response.failed", "response.incomplete", "error" -> error("Responses stream failed: $event")
            }
        }
        return null
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    @Serializable
    private data class BatchSemantics(val items: List<ItemSemantics>)

    @Serializable
    private data class ItemSemantics(
        val slot: Int,
        val ocrCaption: String,
        val description: String,
        val reactionAxes: List<String>,
        val exampleReplies: List<String>,
    )

    companion object {
        const val BATCH_SIZE = 16
        const val HIGH_PRECISION_MODEL = "gpt-6.2-sol"
        const val HIGH_PRECISION_EFFORT = "high"
        private val stringSchema = buildJsonObject { put("type", "string") }
        private val json = Json { ignoreUnknownKeys = true }
    }
}
