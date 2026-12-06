package com.dccon.aihelper.service

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Base64
import android.util.Log
import com.dccon.aihelper.data.DcInsideDcconFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

data class TabVisualMatch(
    val tabIndex: Int,
    val score: Float,
)

/**
 * Pure-JVM 8x8 RGB perceptual signature & matcher for identifying unlabeled DCInside
 * `tab_list` thumbnails from a single accessibility screenshot without clicking tabs.
 */
object PackThumbnailMatcher {
    const val GRID_SIZE = 8
    const val SIGNATURE_BYTES = GRID_SIZE * GRID_SIZE * 3
    const val DEFAULT_MIN_SCORE = 0.76f
    private const val NEUTRAL_BG = 128f

    fun computeRgbSignature(
        pixels: IntArray,
        width: Int,
        height: Int,
        insetFraction: Float = 0.12f,
    ): ByteArray? {
        if (width < 4 || height < 4 || pixels.size < width * height) return null
        val insetX = (width * insetFraction).toInt().coerceIn(0, (width - 2) / 2)
        val insetY = (height * insetFraction).toInt().coerceIn(0, (height - 2) / 2)
        val cropW = (width - insetX * 2).coerceAtLeast(1)
        val cropH = (height - insetY * 2).coerceAtLeast(1)

        val out = ByteArray(SIGNATURE_BYTES)
        var outIdx = 0
        for (gy in 0 until GRID_SIZE) {
            val y0 = insetY + (gy * cropH) / GRID_SIZE
            val y1 = (insetY + ((gy + 1) * cropH) / GRID_SIZE).coerceAtLeast(y0 + 1).coerceAtMost(height)
            for (gx in 0 until GRID_SIZE) {
                val x0 = insetX + (gx * cropW) / GRID_SIZE
                val x1 = (insetX + ((gx + 1) * cropW) / GRID_SIZE).coerceAtLeast(x0 + 1).coerceAtMost(width)
                var rSum = 0f
                var gSum = 0f
                var bSum = 0f
                var count = 0
                for (y in y0 until y1) {
                    val rowOffset = y * width
                    for (x in x0 until x1) {
                        val argb = pixels[rowOffset + x]
                        val a = ((argb ushr 24) and 0xFF) / 255f
                        val r = ((argb ushr 16) and 0xFF).toFloat()
                        val g = ((argb ushr 8) and 0xFF).toFloat()
                        val b = (argb and 0xFF).toFloat()
                        rSum += r * a + NEUTRAL_BG * (1f - a)
                        gSum += g * a + NEUTRAL_BG * (1f - a)
                        bSum += b * a + NEUTRAL_BG * (1f - a)
                        count++
                    }
                }
                val denom = count.coerceAtLeast(1).toFloat()
                out[outIdx++] = (rSum / denom).toInt().coerceIn(0, 255).toByte()
                out[outIdx++] = (gSum / denom).toInt().coerceIn(0, 255).toByte()
                out[outIdx++] = (bSum / denom).toInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    fun computeBitmapSignature(bitmap: Bitmap, cropBounds: Rect? = null, insetFraction: Float = 0.12f): ByteArray? {
        val left = (cropBounds?.left ?: 0).coerceIn(0, bitmap.width)
        val top = (cropBounds?.top ?: 0).coerceIn(0, bitmap.height)
        val right = (cropBounds?.right ?: bitmap.width).coerceIn(left, bitmap.width)
        val bottom = (cropBounds?.bottom ?: bitmap.height).coerceIn(top, bitmap.height)
        val w = right - left
        val h = bottom - top
        if (w < 6 || h < 6) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, left, top, w, h)
        return computeRgbSignature(pixels, w, h, insetFraction)
    }

    fun similarity(a: ByteArray, b: ByteArray): Float {
        if (a.size != SIGNATURE_BYTES || b.size != SIGNATURE_BYTES) return 0f
        var meanA = 0f
        var meanB = 0f
        for (i in 0 until SIGNATURE_BYTES) {
            meanA += (a[i].toInt() and 0xFF)
            meanB += (b[i].toInt() and 0xFF)
        }
        meanA /= SIGNATURE_BYTES
        meanB /= SIGNATURE_BYTES

        var dot = 0f
        var normA = 0f
        var normB = 0f
        var absDiff = 0f
        for (i in 0 until SIGNATURE_BYTES) {
            val va = (a[i].toInt() and 0xFF).toFloat()
            val vb = (b[i].toInt() and 0xFF).toFloat()
            absDiff += abs(va - vb)
            val da = va - meanA
            val db = vb - meanB
            dot += da * db
            normA += da * da
            normB += db * db
        }
        val colorSim = (1f - (absDiff / SIGNATURE_BYTES) / 128f).coerceIn(0f, 1f)
        val denom = sqrt(normA * normB)
        if (denom < 1e-3f) return colorSim
        val cosine = (dot / denom).coerceIn(0f, 1f)
        return (cosine * 0.65f + colorSim * 0.35f).coerceIn(0f, 1f)
    }

    fun rankTabMatches(
        targetSignatures: List<ByteArray>,
        tabSignatures: List<Pair<Int, ByteArray>>,
        minScore: Float = DEFAULT_MIN_SCORE,
        maxResults: Int = 2,
    ): List<TabVisualMatch> {
        if (targetSignatures.isEmpty() || tabSignatures.isEmpty() || maxResults <= 0) return emptyList()
        return tabSignatures.map { (tabIndex, tabSig) ->
            val best = targetSignatures.maxOf { targetSig -> similarity(targetSig, tabSig) }
            TabVisualMatch(tabIndex = tabIndex, score = best)
        }
            .filter { it.score >= minScore }
            .sortedByDescending { it.score }
            .take(maxResults)
    }
}

/**
 * Caches tiny 192-byte RGB signatures for each DCCon pack's tab thumbnail (`main_img` or
 * live-captured tab crop) so `DcConTrayLocator` can spot a target pack visually in 1 screenshot.
 */
class PackThumbnailStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("dccon_pack_thumbs", Context.MODE_PRIVATE)
    private val memory = mutableMapOf<String, ByteArray>()
    private val http = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(2000, TimeUnit.MILLISECONDS)
        .build()

    @Synchronized
    fun recordCropSignature(packName: String, signature: ByteArray) {
        if (signature.size != PackThumbnailMatcher.SIGNATURE_BYTES) return
        val key = cropKey(packName) ?: return
        memory[key] = signature.copyOf()
        val encoded = Base64.encodeToString(signature, Base64.NO_WRAP)
        prefs.edit().putString(key, encoded).apply()
    }

    @Synchronized
    fun getCachedSignatures(packName: String): List<ByteArray> {
        val result = mutableListOf<ByteArray>()
        cropKey(packName)?.let { loadKey(it)?.let(result::add) }
        coverKey(packName)?.let { loadKey(it)?.let(result::add) }
        return result
    }

    @Synchronized
    fun clear() {
        memory.clear()
        prefs.edit().clear().apply()
    }

    /**
     * Returns all cached signatures for [packName], lazily fetching the pack's `main_img`
     * (or [firstIconUri] fallback) once if no signature is cached yet.
     */
    suspend fun resolveTargetSignatures(
        packName: String,
        packageIdx: String?,
        firstIconUri: String?,
    ): List<ByteArray> {
        val cached = getCachedSignatures(packName)
        if (cached.isNotEmpty()) return cached

        val coverSig = withContext(Dispatchers.IO) {
            withTimeoutOrNull(1400L) {
                val coverUrl = packageIdx?.takeIf { it.all(Char::isDigit) && it.isNotBlank() }
                    ?.let(::fetchPackMainImgUrl)
                    ?: firstIconUri?.takeIf(String::isNotBlank)
                    ?: return@withTimeoutOrNull null
                val bitmap = downloadBitmap(coverUrl) ?: return@withTimeoutOrNull null
                try {
                    PackThumbnailMatcher.computeBitmapSignature(bitmap, insetFraction = 0.08f)
                } finally {
                    bitmap.recycle()
                }
            }
        }
        if (coverSig != null) {
            saveCoverSignature(packName, coverSig)
            return listOf(coverSig)
        }
        return emptyList()
    }

    @Synchronized
    private fun saveCoverSignature(packName: String, signature: ByteArray) {
        val key = coverKey(packName) ?: return
        memory[key] = signature.copyOf()
        val encoded = Base64.encodeToString(signature, Base64.NO_WRAP)
        prefs.edit().putString(key, encoded).apply()
    }

    private fun loadKey(key: String): ByteArray? {
        memory[key]?.let { return it }
        val raw = prefs.getString(key, null) ?: return null
        val decoded = runCatching { Base64.decode(raw, Base64.NO_WRAP) }.getOrNull() ?: return null
        if (decoded.size != PackThumbnailMatcher.SIGNATURE_BYTES) return null
        memory[key] = decoded
        return decoded
    }

    private fun fetchPackMainImgUrl(packageIdx: String): String? = runCatching {
        val form = FormBody.Builder()
            .add("package_idx", packageIdx)
            .add("code", "")
            .build()
        val req = Request.Builder()
            .url("https://dccon.dcinside.com/index/package_detail")
            .header("User-Agent", DcInsideDcconFetcher.USER_AGENT)
            .header("Referer", "https://dccon.dcinside.com/")
            .header("Origin", "https://dccon.dcinside.com")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(form)
            .build()
        val body = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        val root = json.parseToJsonElement(body) as? JsonObject ?: return null
        val info = root["info"] as? JsonObject ?: return null
        val rawPath = listOf("main_img_path", "list_img_path", "main_img_url")
            .firstNotNullOfOrNull { k -> (info[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
            ?: return null
        if (rawPath.startsWith("http://") || rawPath.startsWith("https://")) {
            rawPath
        } else {
            "https://dcimg5.dcinside.com/dccon.php?no=$rawPath"
        }
    }.onFailure {
        Log.d(TAG, "Could not fetch main_img for package $packageIdx: ${it.message}")
    }.getOrNull()

    private fun downloadBitmap(url: String): Bitmap? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DcInsideDcconFetcher.USER_AGENT)
            .header("Referer", "https://dccon.dcinside.com/")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bytes = resp.body?.bytes() ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    }.onFailure {
        Log.d(TAG, "Could not download pack thumb $url: ${it.message}")
    }.getOrNull()

    private fun cropKey(packName: String): String? =
        normalizePackName(packName).takeIf(String::isNotEmpty)?.let { "crop:$it" }

    private fun coverKey(packName: String): String? =
        normalizePackName(packName).takeIf(String::isNotEmpty)?.let { "cover:$it" }

    private companion object {
        const val TAG = "PackThumbStore"
        val json = Json { ignoreUnknownKeys = true }
    }
}
