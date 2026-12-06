package com.dccon.aihelper.data

import com.dccon.aihelper.model.DcConItem
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup

data class OwnedDcconPack(
    val packageIdx: String,
    val title: String,
    val thumbnailUrl: String? = null,
)

data class OwnedDcconPackList(
    val usablePacks: List<OwnedDcconPack>,
    val unavailablePackageCount: Int,
)

data class DcconSyncSummary(
    val packageCount: Int,
    val items: List<DcConItem>,
    val unavailablePackageCount: Int,
    val failedPackageCount: Int,
)

/**
 * Fetches DCInside DCCon package details and a logged-in user's owned DCCon list
 * using standard web endpoints (`dccon.dcinside.com`).
 */
class DcInsideDcconFetcher(
    httpClient: OkHttpClient = OkHttpClient(),
    private val baseUrl: String = "https://dccon.dcinside.com",
) {
    private val http = httpClient.newBuilder()
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val listHttp = http.newBuilder().followRedirects(false).build()

    /**
     * Extracts numeric package indices from user input such as:
     * - "https://dccon.dcinside.com/#123456"
     * - "https://dccon.dcinside.com/hot/1/title/%EC%BC%80%EC%9E%A5#98765"
     * - "123456, 789012"
     */
    fun extractPackageIndices(rawInput: String): List<String> {
        val matches = Regex("""(?:#|package_idx=|\b)(\d{4,9})\b""")
            .findAll(rawInput)
            .map { it.groupValues[1] }
            .distinct()
            .toList()
        return matches
    }

    /**
     * Fetches all icons inside a single DCCon package via `POST /index/package_detail`.
     */
    suspend fun fetchPackageByIdx(
        packageIdx: String,
        cookieHeader: String? = null,
    ): List<DcConItem> = withContext(Dispatchers.IO) {
        val cleanIdx = packageIdx.trim()
        require(cleanIdx.all(Char::isDigit) && cleanIdx.isNotEmpty()) {
            "올바른 디시콘 팩 번호가 아닙니다: $packageIdx"
        }

        val resolvedCookies = ensureCsrfCookie(cookieHeader)
        val ciT = extractCookieValue(resolvedCookies, "ci_c").orEmpty()

        val form = FormBody.Builder()
            .add("package_idx", cleanIdx)
            .add("code", "")
            .apply {
                if (ciT.isNotBlank()) add("ci_t", ciT)
            }
            .build()

        val request = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/index/package_detail")
            .header("User-Agent", USER_AGENT)
            .header("Referer", "${baseUrl.trimEnd('/')}/")
            .header("Origin", baseUrl.trimEnd('/'))
            .header("X-Requested-With", "XMLHttpRequest")
            .apply {
                if (!resolvedCookies.isNullOrBlank()) header("Cookie", resolvedCookies)
            }
            .post(form)
            .build()

        val body = http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("디시콘 상세 조회 실패 (HTTP ${response.code})")
            }
            response.body?.string().orEmpty()
        }

        parsePackageDetailJson(cleanIdx, body)
    }

    suspend fun fetchOwnedPackList(
        cookieHeader: String,
        onProgress: (String) -> Unit = {},
    ): OwnedDcconPackList = withContext(Dispatchers.IO) {
        val resolvedCookies = ensureCsrfCookie(cookieHeader) ?: cookieHeader
        val owned = fetchOwnedPacks(resolvedCookies, onProgress)
        val usable = owned.values.filter { it.usable }.map { entry ->
            OwnedDcconPack(
                packageIdx = entry.packageIdx,
                title = entry.title,
                thumbnailUrl = entry.thumbnailUrl,
            )
        }
        OwnedDcconPackList(
            usablePacks = usable,
            unavailablePackageCount = owned.size - usable.size,
        )
    }

    suspend fun fetchSelectedPackages(
        cookieHeader: String,
        packageIds: List<String>,
        unavailablePackageCount: Int = 0,
        onProgress: (String) -> Unit = {},
    ): DcconSyncSummary = withContext(Dispatchers.IO) {
        val resolvedCookies = ensureCsrfCookie(cookieHeader) ?: cookieHeader
        val packageList = packageIds
            .map(String::trim)
            .filter { PACKAGE_ID.matches(it) }
            .distinct()
        val allItems = mutableListOf<DcConItem>()
        var importedPacks = 0
        packageList.forEachIndexed { idx, pkgId ->
            currentCoroutineContext().ensureActive()
            onProgress("디시콘 팩 불러오는 중 (${idx + 1}/${packageList.size})...")
            try {
                val pkgItems = fetchPackageByIdx(pkgId, resolvedCookies)
                if (pkgItems.isNotEmpty()) {
                    importedPacks++
                    allItems.addAll(pkgItems)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // Count this pack as failed and continue with the remaining ones.
            } catch (_: IllegalArgumentException) {
                // The response was not a supported package detail payload.
            }
            if (idx < packageList.lastIndex) {
                delay(200L)
            }
        }

        DcconSyncSummary(
            packageCount = importedPacks,
            items = allItems,
            unavailablePackageCount = unavailablePackageCount,
            failedPackageCount = packageList.size - importedPacks,
        )
    }

    suspend fun fetchMyDccons(
        cookieHeader: String,
        onProgress: (String) -> Unit = {},
    ): DcconSyncSummary = withContext(Dispatchers.IO) {
        val resolvedCookies = ensureCsrfCookie(cookieHeader) ?: cookieHeader
        val packList = fetchOwnedPackList(resolvedCookies, onProgress)
        fetchSelectedPackages(
            cookieHeader = resolvedCookies,
            packageIds = packList.usablePacks.map { it.packageIdx },
            unavailablePackageCount = packList.unavailablePackageCount,
            onProgress = onProgress,
        )
    }

    private data class DiscoveredPack(
        val packageIdx: String,
        val title: String,
        val thumbnailUrl: String?,
        val usable: Boolean,
    )

    private suspend fun fetchOwnedPacks(
        cookieHeader: String,
        onProgress: (String) -> Unit,
    ): Map<String, DiscoveredPack> {
        val firstPage = "${baseUrl.trimEnd('/')}/my/buy_list".toHttpUrl()
        val pages = sortedMapOf(1 to firstPage)
        val packs = linkedMapOf<String, DiscoveredPack>()
        while (pages.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (pageNumber, url) = pages.entries.first()
            pages.remove(pageNumber)
            onProgress("내 디시콘 목록을 조회하는 중 (${pageNumber}페이지)...")
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", firstPage.toString())
                .header("Cookie", cookieHeader)
                .build()
            val payload = listHttp.newCall(request).execute().use { response ->
                if (response.isRedirect) {
                    throw IOException("내 디시콘 목록을 열려면 디시인사이드에 로그인해 주세요.")
                }
                if (!response.isSuccessful) {
                    throw IOException("내 디시콘 목록을 열 수 없습니다 (${pageNumber}페이지, HTTP ${response.code}).")
                }
                response.body?.string().orEmpty()
            }
            val document = Jsoup.parse(payload, url.toString())
            val table = document.selectFirst("table.dccon_mylist_table")
                ?: throw IOException("내 디시콘 목록을 읽지 못했습니다. 로그인 후 다시 시도해 주세요.")

            for (cell in table.select("tr > td[package_idx]")) {
                val id = cell.attr("package_idx").trim()
                if (!PACKAGE_ID.matches(id)) continue
                val row = cell.parent() ?: continue
                val status = row.children().last()?.text().orEmpty().filterNot(Char::isWhitespace)
                val usable = cell.hasClass("div_package") &&
                    !cell.hasClass("close_package") &&
                    !row.hasClass("block-disable") &&
                    status !in UNAVAILABLE_STATUSES
                val title = cell.text().trim().ifEmpty { "디시콘 #$id" }
                val thumb = row.selectFirst("img")
                    ?.let { img -> img.absUrl("src").ifBlank { img.attr("src").trim() } }
                    ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                val prev = packs[id]
                packs[id] = DiscoveredPack(
                    packageIdx = id,
                    title = prev?.title?.takeIf { it != "디시콘 #$id" } ?: title,
                    thumbnailUrl = prev?.thumbnailUrl ?: thumb,
                    usable = (prev?.usable ?: true) && usable,
                )
            }

            for (link in document.select("a[href]")) {
                val nextUrl = url.resolve(link.attr("href")) ?: continue
                if (nextUrl.scheme != firstPage.scheme || nextUrl.host != firstPage.host ||
                    nextUrl.port != firstPage.port) continue
                val number = OWNED_PAGE.matchEntire(nextUrl.encodedPath)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: continue
                if (number > pageNumber) pages.putIfAbsent(number, nextUrl)
            }
        }
        return packs
    }

    internal fun parsePackageDetailJson(packageIdx: String, payload: String): List<DcConItem> {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
            throw IOException("디시콘 응답 형식이 올바르지 않습니다.")
        }
        val root = json.parseToJsonElement(trimmed) as? JsonObject
            ?: throw IOException("디시콘 JSON 파싱 실패")

        val info = root["info"] as? JsonObject
        val packName = info?.string("title")?.takeIf(String::isNotBlank) ?: "디시콘 #$packageIdx"

        val packTags = parseTagsArray(root["tags"])
        val detailArray = root["detail"] as? JsonArray ?: return emptyList()

        return detailArray.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val title = obj.string("title")?.trim().orEmpty()
            val path = obj.string("path")?.trim().orEmpty()
            val detailIdx = obj.string("idx") ?: obj.string("detail_idx") ?: index.toString()
            if (path.isBlank() && title.isBlank()) return@mapIndexedNotNull null

            val imageUrl = if (path.startsWith("http://") || path.startsWith("https://")) {
                path
            } else if (path.isNotBlank()) {
                "https://dcimg5.dcinside.com/dccon.php?no=$path"
            } else {
                null
            }

            val itemTags = buildList {
                if (title.isNotBlank()) add(title)
                addAll(packTags)
            }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

            DcConItem(
                id = 0L,
                packName = packName,
                title = title.ifBlank { "${packName}_${index + 1}" },
                tags = itemTags,
                description = "",
                dcConPackageIdx = packageIdx,
                dcConDetailIdx = detailIdx,
                imageUri = imageUrl,
            )
        }.distinctBy { it.dcConDetailIdx }
    }

    private fun parseTagsArray(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()
                is JsonObject -> item.string("tag")?.trim() ?: item.string("title")?.trim()
                else -> null
            }
        }.filter { it.isNotEmpty() }
    }

    private fun ensureCsrfCookie(existingCookieHeader: String?): String? {
        if (!extractCookieValue(existingCookieHeader, "ci_c").isNullOrBlank()) {
            return existingCookieHeader
        }
        return runCatching {
            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/")
                .header("User-Agent", USER_AGENT)
                .apply {
                    if (!existingCookieHeader.isNullOrBlank()) header("Cookie", existingCookieHeader)
                }
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                val setCookies = resp.headers("Set-Cookie")
                    .map { it.substringBefore(';').trim() }
                    .filter { it.contains('=') }
                mergeCookies(existingCookieHeader, setCookies)
            }
        }.getOrDefault(existingCookieHeader)
    }

    private fun mergeCookies(existing: String?, additions: List<String>): String? {
        val map = linkedMapOf<String, String>()
        existing.orEmpty().split(';').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                map[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
            }
        }
        additions.forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                map[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
            }
        }
        if (map.isEmpty()) return null
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun extractCookieValue(cookieHeader: String?, name: String): String? {
        if (cookieHeader.isNullOrBlank()) return null
        return cookieHeader.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')
            ?.trim()
    }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val PACKAGE_ID = Regex("[0-9]{1,9}")
        private val OWNED_PAGE = Regex("/my/buy_list/([0-9]+)(?:/[0-9]{8}/[0-9]{8})?/?")
        private val UNAVAILABLE_STATUSES = setOf("반려", "사용중지", "사용불가", "검수중", "삭제", "만료")
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; SM-F971N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
