package com.dccon.aihelper.data

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DcInsideDcconFetcherTest {

    @Test
    fun extractsPackageIndicesFromUrlsAndNumbers() {
        val fetcher = DcInsideDcconFetcher()
        val input = """
            https://dccon.dcinside.com/#123456
            https://dccon.dcinside.com/hot/1/title/test#789012
            555444, 123456
        """.trimIndent()
        assertEquals(listOf("123456", "789012", "555444"), fetcher.extractPackageIndices(input))
    }

    @Test
    fun parsesPackageDetailFromMockServer() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "info": { "package_idx": "123456", "title": "케장콘 1탄" },
                      "tags": [{ "tag": "케장" }, { "tag": "웃김" }],
                      "detail": [
                        { "idx": "10", "package_idx": "123456", "title": "어이없음", "path": "abc123", "ext": "png" },
                        { "idx": "11", "package_idx": "123456", "title": "따봉", "path": "def456", "ext": "png" }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val fetcher = DcInsideDcconFetcher(baseUrl = server.url("/").toString())
            val items = fetcher.fetchPackageByIdx("123456", cookieHeader = "ci_c=token123")
            assertEquals(2, items.size)
            assertEquals("케장콘 1탄", items[0].packName)
            assertEquals("어이없음", items[0].title)
            assertEquals("123456", items[0].dcConPackageIdx)
            assertEquals("10", items[0].dcConDetailIdx)
            assertEquals("https://dcimg5.dcinside.com/dccon.php?no=abc123", items[0].imageUri)
            assertTrue(items[0].tags.containsAll(listOf("어이없음", "케장", "웃김")))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun syncFollowsOwnedPagesAndImportsOnlyUsablePacks() = runTest {
        MockWebServer().use { server ->
            val nextPage = "/my/buy_list/2/19990101/20261206"
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/my/buy_list" -> ownedPage(
                        """
                        <tr class="title"><td class="div_package" package_idx="111111">반려 이모티콘</td><td>서비스 중</td></tr>
                        <tr class="block-disable"><td class="close_package" package_idx="222222">중지 팩</td><td>사용 중지</td></tr>
                        """,
                        """<a href="$nextPage">다음</a><a href="https://dccon.dcinside.com/#777777">관련 콘</a>""",
                    )
                    nextPage -> ownedPage(
                        """
                        <tr class="title"><td class="div_package" package_idx="333333">두 번째 팩</td><td>서비스 중</td></tr>
                        <tr class="block-disable"><td class="close_package" package_idx="444444">반려된 팩</td><td>반려</td></tr>
                        """,
                    )
                    "/index/package_detail" -> MockResponse().setBody(
                        """{"info":{"title":"테스트 팩"},"detail":[{"idx":"1","title":"콘","path":"abc"}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val fetcher = DcInsideDcconFetcher(baseUrl = server.url("/").toString())
            val summary = fetcher.fetchMyDccons(cookieHeader = "ci_c=token123")

            assertEquals(listOf("111111", "333333"), summary.items.map { it.dcConPackageIdx })
            assertEquals(2, summary.packageCount)
            assertEquals(2, summary.unavailablePackageCount)
            assertEquals(0, summary.failedPackageCount)
        }
    }

    @Test
    fun fetchOwnedPackListAndSelectedPackagesImportsOnlyChosenIds() = runTest {
        MockWebServer().use { server ->
            val requestedDetailIds = mutableListOf<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/my/buy_list" -> ownedPage(
                        """
                        <tr class="title"><td><img src="https://dcimg5.dcinside.com/dccon.php?no=thumb1"></td><td class="div_package" package_idx="111111">첫 번째 팩</td><td>서비스 중</td></tr>
                        <tr class="title"><td><img src="https://dcimg5.dcinside.com/dccon.php?no=thumb2"></td><td class="div_package" package_idx="333333">두 번째 팩</td><td>서비스 중</td></tr>
                        <tr class="block-disable"><td class="close_package" package_idx="444444">반려된 팩</td><td>반려</td></tr>
                        """,
                    )
                    "/index/package_detail" -> {
                        val body = request.body.readUtf8()
                        Regex("""package_idx=(\d+)""").find(body)?.groupValues?.get(1)?.let(requestedDetailIds::add)
                        MockResponse().setBody(
                            """{"info":{"title":"두 번째 팩"},"detail":[{"idx":"1","title":"콘","path":"abc"}]}""",
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val fetcher = DcInsideDcconFetcher(baseUrl = server.url("/").toString())
            val packList = fetcher.fetchOwnedPackList(cookieHeader = "ci_c=token123")

            assertEquals(2, packList.usablePacks.size)
            assertEquals(1, packList.unavailablePackageCount)
            assertEquals("첫 번째 팩", packList.usablePacks[0].title)
            assertEquals("https://dcimg5.dcinside.com/dccon.php?no=thumb1", packList.usablePacks[0].thumbnailUrl)
            assertEquals(emptyList<String>(), requestedDetailIds)

            val summary = fetcher.fetchSelectedPackages(
                cookieHeader = "ci_c=token123",
                packageIds = listOf("333333"),
                unavailablePackageCount = packList.unavailablePackageCount,
            )
            assertEquals(listOf("333333"), requestedDetailIds)
            assertEquals(listOf("333333"), summary.items.map { it.dcConPackageIdx })
            assertEquals(1, summary.packageCount)
            assertEquals(1, summary.unavailablePackageCount)
        }
    }

    private fun ownedPage(rows: String, links: String = "") = MockResponse().setBody(
        """
        <table class="dccon_mylist_table">
          <thead><tr><th>디시콘명</th><th>상태</th></tr></thead>
          <tbody>$rows</tbody>
        </table>
        <div class="bottom_paging_box">$links</div>
        """.trimIndent(),
    )
}
