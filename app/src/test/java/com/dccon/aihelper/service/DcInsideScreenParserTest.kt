package com.dccon.aihelper.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DcInsideScreenParserTest {

    @Test
    fun `native post header wins and no titles enter from adjacent post rows`() {
        val parser = DcInsideScreenParser()
        val context = parser.parse(
            rawTexts = listOf(
                RawScreenText("배경 목록의 제목", "post_list_item_title", 190, 26, true),
                RawScreenText("[일반] 실제로 열린 글", "read_header_subject", 254, 26, false),
                RawScreenText("이전 글에서 이야기한 실험을 다시 했어요.", "", 360, 26, false, postBody = true),
                RawScreenText("댓글 2", "read_reply_count_title", 420, 26, false),
                RawScreenText("실험 결과가 궁금하다", "reply_memo", 470, 26, false),
                RawScreenText("다음 글 제목", "read_like_posts_title_post_item0", 560, 26, true),
                RawScreenText("실시간 베스트", "", 650, 26, true),
                RawScreenText("뉴스 제목", "", 700, 26, false),
            ),
            rawToolbarTitle = "다른 갤러리",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertEquals("[일반] 실제로 열린 글", context.postTitle)
        assertEquals("이전 글에서 이야기한 실험을 다시 했어요.", context.postBodySnippet)
        assertEquals(listOf("실험 결과가 궁금하다"), context.recentComments)
    }

    @Test
    fun `footer visible on first capture does not supply a post title or body`() {
        val context = DcInsideScreenParser().parse(
            rawTexts = listOf(
                RawScreenText("이전 글", "", 110, 26, false),
                RawScreenText("옆 글 제목", "read_like_posts_title_post_item0", 175, 26, true),
                RawScreenText("실시간 베스트", "", 230, 26, true),
                RawScreenText("다른 글 제목", "", 275, 26, true),
            ),
            rawToolbarTitle = "다음 글: 게시판의 다른 글",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertFalse(context.hasContent())
    }

    @Test
    fun `bottom list rows do not hijack active post when scrolling down`() {
        val parser = DcInsideScreenParser()

        // Frame 1: Top of post "요즘 답답해서 철학을 조금씩 보고있어"
        val frame1 = parser.parse(
            rawTexts = listOf(
                RawScreenText("[일반]\u00A0요즘\u00A0답답해서\u00A0철학을\u00A0조금씩\u00A0보고있어", "read_subject", 280, 30, true),
                RawScreenText("요즘 마음이 답답해서 철학 입문서를 읽기 시작했는데 생각보다 재미있다.", "", 520, 30, false),
            ),
            rawToolbarTitle = "요즘\u00A0답답해서\u00A0철학을\u00A0조금씩\u00A0보고있어",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertEquals("[일반] 요즘 답답해서 철학을 조금씩 보고있어", frame1.postTitle)
        assertTrue(frame1.postBodySnippet.contains("철학 입문서"))

        // Frame 2: Scrolled past post header into comments + bottom gallery list
        val frame2 = parser.parse(
            rawTexts = listOf(
                RawScreenText("댓글 8", "comment_count", 350, 30, false),
                RawScreenText("스토아 철학 추천합니다", "comment_text", 480, 30, false),
                RawScreenText("전체글", "", 900, 30, false),
                RawScreenText("[📪정보]\u00A0모델이\u00A0모델을\u00A0사전학습하는\u00A0PretrainBench\u00A0공개", "post_subject", 1100, 30, false),
                RawScreenText("**\u00A0\"알아서\u00A0해줘\"\u00A0벤치\u00A0오푸스\u00A05.5가\u00A01위", "post_subject", 1300, 30, false),
            ),
            rawToolbarTitle = "요즘\u00A0답답해서\u00A0철학을\u00A0조금씩\u00A0보고있어",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertEquals("[일반] 요즘 답답해서 철학을 조금씩 보고있어", frame2.postTitle)
        assertTrue(frame2.postBodySnippet.contains("철학 입문서"))
        assertEquals(listOf("스토아 철학 추천합니다"), frame2.recentComments)

        // Frame 3: Scrolled even further so comment header scrolled off screen and only bottom list is visible
        val frame3 = parser.parse(
            rawTexts = listOf(
                RawScreenText("[📪정보]\u00A0모델이\u00A0모델을\u00A0사전학습하는\u00A0PretrainBench\u00A0공개", "post_subject", 600, 30, false),
                RawScreenText("**\u00A0옵티머스\u00A0공개는\u00A0내일임 [2]", "post_subject", 800, 30, false),
            ),
            rawToolbarTitle = "요즘\u00A0답답해서\u00A0철학을\u00A0조금씩\u00A0보고있어",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertEquals("[일반] 요즘 답답해서 철학을 조금씩 보고있어", frame3.postTitle)
        assertFalse(frame3.postBodySnippet.contains("옵티머스"))
    }

    @Test
    fun `auto hidden toolbar during scroll keeps current post and ignores star list rows`() {
        val parser = DcInsideScreenParser()

        parser.parse(
            rawTexts = listOf(
                RawScreenText("[일반] 우울하다", "read_subject", 260, 30, true),
                RawScreenText("구직사이트에 이미 여러번 지원했는데 연락이 없다.", "", 500, 30, false),
            ),
            rawToolbarTitle = "우울하다",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )

        // Toolbar auto-hides while scrolled down and a list row enters
        val scrolled = parser.parse(
            rawTexts = listOf(
                RawScreenText("**\u00A0옵티머스\u00A0공개는\u00A0내일임 [2]", "post_subject", 400, 30, false),
                RawScreenText("일반 글 제목 [12]", "post_subject", 600, 30, false),
            ),
            rawToolbarTitle = "",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertEquals("[일반] 우울하다", scrolled.postTitle)
        assertTrue(scrolled.postBodySnippet.contains("구직사이트"))
    }

    @Test
    fun `post switch detected immediately when toolbar title changes`() {
        val parser = DcInsideScreenParser()

        parser.parse(
            rawTexts = listOf(
                RawScreenText("[일반] 우울하다", "read_subject", 260, 30, true),
                RawScreenText("구직사이트에 이미 여러번 지원했는데 연락이 없다.", "", 500, 30, false),
            ),
            rawToolbarTitle = "우울하다",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )

        // User navigates to a new post inside the same PostContainerFullActivity
        val switched = parser.parse(
            rawTexts = listOf(
                RawScreenText("[📪정보] 모델이 모델을 사전학습하는 PretrainBench 공개", "read_subject", 280, 30, true),
                RawScreenText("새로운 사전학습 벤치마크가 오늘 발표되었습니다.", "", 520, 30, false),
            ),
            rawToolbarTitle = "모델이 모델을 사전학습하는 PretrainBe…",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertEquals("[📪정보] 모델이 모델을 사전학습하는 PretrainBench 공개", switched.postTitle)
        assertEquals("새로운 사전학습 벤치마크가 오늘 발표되었습니다.", switched.postBodySnippet)
    }

    @Test
    fun `switching to a post whose webview body is still loading clears old post body`() {
        val parser = DcInsideScreenParser()

        parser.parse(
            rawTexts = listOf(
                RawScreenText("[일반] 우울하다", "read_subject", 260, 30, true),
                RawScreenText("이전 글 본문입니다.", "", 500, 30, false),
            ),
            rawToolbarTitle = "우울하다",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )

        // New post toolbar updated, WebView still loading (no body text yet)
        val loading = parser.parse(
            rawTexts = emptyList(),
            rawToolbarTitle = "새로 열린 글 제목",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
        )
        assertEquals("새로 열린 글 제목", loading.postTitle)
        assertEquals("", loading.postBodySnippet)
    }

    @Test
    fun `detects reply target comment by author from input hint and sticky comments`() {
        val parser = DcInsideScreenParser()

        // Frame 1: User reads post and comments
        val browsing = parser.parse(
            rawTexts = listOf(
                RawScreenText("[일반] 옵티머스 존나 별거없다", "read_subject", 260, 30, true),
                RawScreenText("댓글 2", "comment_count", 600, 30, false),
                RawScreenText("popshell", "reply_nickname", 700, 30, false),
                RawScreenText("아니 그건 시연 영상만 보고 판단한거 아님?", "reply_memo", 760, 30, false),
                RawScreenText("ㅇㅇ(110.9)", "reply_nickname", 880, 30, false),
                RawScreenText("ㄹㅇ 원격조종 같던데", "reply_memo", 940, 30, false),
            ),
            rawToolbarTitle = "옵티머스 존나 별거없다",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
            inputHint = "Azurespace 댓글 입력",
        )
        assertEquals("", browsing.replyTargetAuthor)
        assertEquals("", browsing.replyTargetComment)
        assertEquals(2, browsing.recentComments.size)

        // Frame 2: User taps popshell's comment to reply — keyboard covers list, hint changes to reply prompt
        val replying = parser.parse(
            rawTexts = listOf(
                RawScreenText("popshell님에게 답글 작성 중", "reply_target_name", 1050, 30, false),
            ),
            rawToolbarTitle = "옵티머스 존나 별거없다",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
            inputHint = "popshell님에게 답글 입력",
        )
        assertEquals("popshell", replying.replyTargetAuthor)
        assertEquals("아니 그건 시연 영상만 보고 판단한거 아님?", replying.replyTargetComment)
        assertTrue(replying.summaryText().contains("답글(@popshell)"))

        // Frame 3: User cancels reply mode back to normal comment input
        val cancelled = parser.parse(
            rawTexts = emptyList(),
            rawToolbarTitle = "옵티머스 존나 별거없다",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
            inputHint = "Azurespace 댓글 입력",
        )
        assertEquals("", cancelled.replyTargetAuthor)
        assertEquals("", cancelled.replyTargetComment)
    }

    @Test
    fun `detects selected comment row when in reply mode without explicit author in hint`() {
        val parser = DcInsideScreenParser()

        val ctx = parser.parse(
            rawTexts = listOf(
                RawScreenText("댓글 2", "comment_count", 400, 30, false),
                RawScreenText("ㅇㅇ(175.213)", "reply_name", 520, 30, false, selected = true),
                RawScreenText("이거 완전 팩트폭력인데", "reply_memo", 580, 30, false, selected = true),
                RawScreenText("미짱세용", "reply_name", 700, 30, false, selected = false),
                RawScreenText("ㅋㅋㅋ 그러게", "reply_memo", 760, 30, false, selected = false),
            ),
            rawToolbarTitle = "테스트 게시글",
            draft = "",
            windowTop = 0,
            windowHeight = 1846,
            inputHint = "답글 입력",
        )
        assertEquals("ㅇㅇ(175.213)", ctx.replyTargetAuthor)
        assertEquals("이거 완전 팩트폭력인데", ctx.replyTargetComment)
    }
}
