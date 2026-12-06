package com.dccon.aihelper.service

import com.dccon.aihelper.model.ScreenContext

data class RawScreenText(
    val value: String,
    val id: String,
    val top: Int,
    val left: Int,
    val heading: Boolean,
    val selected: Boolean = false,
    val postBody: Boolean = false,
) {
    val isComment: Boolean
        get() = ("comment" in id || "reply" in id || "memo" in id) &&
            ("text" in id || "content" in id || "body" in id || "message" in id || "memo" in id) &&
            !("input" in id || "edit" in id || "hint" in id || "count" in id || "total" in id || "target" in id)

    val isAuthor: Boolean
        get() = ("nick" in id || "author" in id || "writer" in id ||
            (("comment" in id || "reply" in id) && ("name" in id || "user" in id || "ip" in id))) &&
            !("input" in id || "edit" in id || "target" in id)

    val isReplyBanner: Boolean
        get() = ("reply" in id || "comment" in id) &&
            ("target" in id || "to" in id || "mention" in id || "parent" in id || "re_reply" in id || "rereply" in id)
}

/**
 * Pure, stateful parser that extracts the active DCInside post context (including
 * reply-to-comment targets) from raw AccessibilityNodeInfo text entries while resisting
 * bottom-list hijacking and resetting sticky state cleanly on post/page transitions.
 */
class DcInsideScreenParser {
    private data class CommentRecord(
        val author: String,
        val text: String,
        val top: Int,
        val selected: Boolean,
    )

    private var stickyPostTitle: String = ""
    private var stickyPostBody: String = ""
    private var stickyToolbarHint: String = ""
    private val stickyComments = LinkedHashMap<String, CommentRecord>()
    private var stickyReplyAuthor: String = ""
    private var stickyReplyComment: String = ""

    fun reset() {
        stickyPostTitle = ""
        stickyPostBody = ""
        stickyToolbarHint = ""
        stickyComments.clear()
        stickyReplyAuthor = ""
        stickyReplyComment = ""
    }

    fun parse(
        rawTexts: List<RawScreenText>,
        rawToolbarTitle: String,
        draft: String,
        windowTop: Int,
        windowHeight: Int,
        inputHint: String = "",
    ): ScreenContext {
        val toolbarTitle = normalizeSpaces(rawToolbarTitle).takeUnless(otherPostLabel::matches).orEmpty()
        val normalizedToolbar = stripEllipsis(toolbarTitle)
        val normalizedHint = normalizeSpaces(inputHint)
        val normalizedDraft = normalizeSpaces(draft)
        val isPostToolbar = normalizedToolbar.length >= 2 &&
            !isNoiseText(normalizedToolbar) &&
            !galleryHeaderPattern.containsMatchIn(normalizedToolbar)

        val ordered = rawTexts
            .map { it.copy(value = normalizeSpaces(it.value)) }
            .filter { it.value.isNotBlank() }
            .sortedWith(compareBy(RawScreenText::top, RawScreenText::left))

        // Preserve author & reply-banner entries before deduplicating general content
        val cleaned = filterAdsAndFooter(ordered.distinctBy { "${it.id}|${it.top / 16}|${it.value}" })
            .filterNot { isOtherPostViewId(it.id) || isListRowViewId(it.id) }

        // Detect post/page transition immediately when the top post toolbar title changes
        val samePostByToolbar = isPostToolbar && (
            (stickyToolbarHint.isNotBlank() && toolbarTitlesMatch(stickyToolbarHint, normalizedToolbar)) ||
                (stickyPostTitle.isNotBlank() && matchesToolbar(stickyPostTitle, normalizedToolbar))
            )
        if (isPostToolbar && !samePostByToolbar && (stickyPostTitle.isNotBlank() || stickyToolbarHint.isNotBlank())) {
            stickyPostTitle = ""
            stickyPostBody = ""
            stickyToolbarHint = normalizedToolbar
            stickyComments.clear()
            stickyReplyAuthor = ""
            stickyReplyComment = ""
        }

        val commentHeader = cleaned.indexOfFirst { !it.postBody && commentLabel.matches(it.value) }
        val postPartRaw = if (commentHeader == -1) cleaned else cleaned.take(commentHeader)
        val postPart = trimBottomPostList(
            postPartRaw.filter { !it.isAuthor && !it.isReplyBanner && !isReplyPromptText(it.value) },
        )

        val topHeaderCutoffY = windowTop + (windowHeight.coerceAtLeast(1) * 0.48f).toInt()
        val explicitTitle = selectExplicitTitle(
            postPart = postPart,
            normalizedToolbar = if (isPostToolbar) normalizedToolbar else "",
            topHeaderCutoffY = topHeaderCutoffY,
            hasStickyPost = stickyPostTitle.isNotBlank(),
        )

        val resolvedTitle: String
        val resolvedBody: String

        if (explicitTitle != null) {
            val candidateTitle = explicitTitle.value.take(180)
            if (candidateTitle != stickyPostTitle) {
                stickyPostTitle = candidateTitle
                stickyPostBody = ""
                stickyComments.clear()
                stickyReplyAuthor = ""
                stickyReplyComment = ""
                if (isPostToolbar) stickyToolbarHint = normalizedToolbar
            }
            resolvedTitle = stickyPostTitle
            val bodyLines = postPart.filter {
                it != explicitTitle &&
                    !it.isComment &&
                    (it.postBody || (it.value.length >= 4 && !isListRowTitle(it.value)))
            }
            val bodyText = bodyLines.joinToString("\n") { it.value }.take(600)
            if (bodyText.isNotBlank() && (stickyPostBody.isBlank() || bodyText.length >= stickyPostBody.length)) {
                stickyPostBody = bodyText
            }
            resolvedBody = stickyPostBody
        } else if (samePostByToolbar && stickyPostTitle.isNotBlank()) {
            resolvedTitle = stickyPostTitle
            if (stickyPostBody.length < 120) {
                val bodyLines = postPart.filter {
                    !it.isComment &&
                        it.value.length >= 4 &&
                        !matchesToolbar(it.value, normalizedToolbar) &&
                        !isListRowTitle(it.value)
                }
                val bodyText = bodyLines.joinToString("\n") { it.value }.take(600)
                if (bodyText.length > stickyPostBody.length) {
                    stickyPostBody = bodyText
                }
            }
            resolvedBody = stickyPostBody
        } else if (isPostToolbar) {
            stickyPostTitle = toolbarTitle.take(180)
            stickyToolbarHint = normalizedToolbar
            val bodyLines = postPart.filter {
                !it.isComment &&
                    it.value.length >= 4 &&
                    it.value != toolbarTitle &&
                    !isListRowTitle(it.value)
            }
            val bodyText = bodyLines.joinToString("\n") { it.value }.take(600)
            if (bodyText.isNotBlank() && (stickyPostBody.isBlank() || bodyText.length >= stickyPostBody.length)) {
                stickyPostBody = bodyText
            }
            resolvedTitle = stickyPostTitle
            resolvedBody = stickyPostBody
        } else if (stickyPostTitle.isNotBlank()) {
            resolvedTitle = stickyPostTitle
            resolvedBody = stickyPostBody
        } else {
            resolvedTitle = ""
            resolvedBody = postPart.filter { it.postBody }.joinToString("\n") { it.value }.take(600)
        }

        // Extract structured comment records (author + comment body) from the comment section
        val visibleComments = extractCommentRecords(cleaned, commentHeader, explicitTitle)
        for (record in visibleComments) {
            val key = "${normalizeAuthor(record.author)}|${record.text}"
            stickyComments.remove(key)
            stickyComments[key] = record
            while (stickyComments.size > MAX_STICKY_COMMENTS) {
                val eldest = stickyComments.keys.firstOrNull() ?: break
                stickyComments.remove(eldest)
            }
        }

        val (replyAuthor, replyComment) = detectReplyTarget(
            cleaned = cleaned,
            visibleComments = visibleComments,
            inputHint = normalizedHint,
            draft = normalizedDraft,
            windowTop = windowTop,
            windowHeight = windowHeight,
        )

        val commentTexts = visibleComments
            .map { rec ->
                if (rec.author.isNotBlank()) "${rec.author}: ${rec.text}" else rec.text
            }
            .distinct()
            .takeLast(8)
            .map { it.take(180) }

        return ScreenContext(
            postTitle = resolvedTitle,
            postBodySnippet = resolvedBody,
            recentComments = commentTexts,
            replyTargetAuthor = replyAuthor.take(40),
            replyTargetComment = replyComment.take(240),
            draftInput = normalizedDraft,
        )
    }

    private fun extractCommentRecords(
        cleaned: List<RawScreenText>,
        commentHeader: Int,
        explicitTitle: RawScreenText?,
    ): List<CommentRecord> {
        val commentSlice = if (commentHeader == -1) {
            cleaned.filter {
                (it.isComment || it.isAuthor) &&
                    !it.isReplyBanner &&
                    !isListRowTitle(it.value)
            }
        } else {
            val below = cleaned.drop(commentHeader + 1)
                .takeWhile { !footerDivider.containsMatchIn(it.value) && !otherPostLabel.matches(it.value) && !isListRowTitle(it.value) }
            if (below.any { !it.isAuthor && !it.isReplyBanner && it.value.length >= 2 && !isNoiseText(it.value) }) {
                below
            } else {
                cleaned.take(commentHeader)
                    .filter {
                        it != explicitTitle &&
                            (it.isComment || it.isAuthor) &&
                            !it.isReplyBanner &&
                            !isListRowTitle(it.value)
                    }
            }
        }

        val records = mutableListOf<CommentRecord>()
        var currentAuthor = ""
        var currentAuthorTop = Int.MIN_VALUE
        var currentAuthorSelected = false

        for (item in commentSlice) {
            if (item.isReplyBanner || isReplyPromptText(item.value)) continue
            if (item.isAuthor) {
                val cleanAuth = cleanAuthorName(item.value)
                if (cleanAuth.isNotBlank()) {
                    currentAuthor = cleanAuth
                    currentAuthorTop = item.top
                    currentAuthorSelected = item.selected
                }
                continue
            }
            val value = item.value
            if (value.length < 2 || isNoiseText(value) || dcconTrayLabel.containsMatchIn(value) || isListRowTitle(value)) {
                continue
            }
            // Skip bare @mention headers on nested replies (e.g. "@ㅇㅇ") as standalone comment bodies,
            // but keep inline "@ㅇㅇ 진짜?" comments!
            if (bareMentionOnly.matches(value)) continue

            // If we have no explicit author view ID, short author-like lines right above a comment can still be skipped as bodies
            val withinSameBlock = currentAuthor.isNotBlank() &&
                item.top >= currentAuthorTop - 24 &&
                item.top - currentAuthorTop <= 240
            val author = if (withinSameBlock) currentAuthor else ""
            records += CommentRecord(
                author = author,
                text = value,
                top = item.top,
                selected = item.selected || (withinSameBlock && currentAuthorSelected),
            )
        }
        return records
    }

    private fun detectReplyTarget(
        cleaned: List<RawScreenText>,
        visibleComments: List<CommentRecord>,
        inputHint: String,
        draft: String,
        windowTop: Int,
        windowHeight: Int,
    ): Pair<String, String> {
        val bottomBandTop = windowTop + (windowHeight.coerceAtLeast(1) * 0.35f).toInt()

        // 1) Detect explicit reply-mode signal from input hint (e.g. "ㅇㅇ님에게 답글 입력", "답글 입력")
        val hintAuthor = extractReplyAuthorFromPrompt(inputHint)
        val hintSaysReply = hintAuthor.isNotBlank() || replyHintKeyword.containsMatchIn(inputHint)
        val hintSaysNormalComment = inputHint.isNotBlank() &&
            !hintSaysReply &&
            normalCommentHintKeyword.containsMatchIn(inputHint)

        // 2) Detect explicit reply banner / bar nodes (e.g. "popshell님에게 답글", "답글 대상: ㅇㅇ")
        val bannerNodes = cleaned.filter { node ->
            node.isReplyBanner ||
                (node.top >= bottomBandTop && isReplyPromptText(node.value))
        }
        var bannerAuthor = ""
        var bannerSnippet = ""
        for (node in bannerNodes) {
            val extracted = extractReplyAuthorFromPrompt(node.value)
            if (extracted.isNotBlank() && bannerAuthor.isEmpty()) {
                bannerAuthor = extracted
            } else if (node.isReplyBanner && node.value.length >= 2 &&
                !isNoiseText(node.value) && !isReplyPromptText(node.value) &&
                bannerSnippet.isEmpty()
            ) {
                bannerSnippet = node.value
            }
        }

        // 3) Detect leading @mention in user's own draftInput (e.g. "@popshell 그건 좀")
        val draftAuthor = draftLeadingMention.find(draft)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        // 4) Detect selected/highlighted comment row in the visible comments list
        val selectedComment = visibleComments.lastOrNull { it.selected }

        val targetAuthor = bannerAuthor
            .ifBlank { hintAuthor }
            .ifBlank { draftAuthor }
            .ifBlank { if (hintSaysReply || bannerNodes.isNotEmpty()) selectedComment?.author.orEmpty() else "" }

        val inReplyMode = targetAuthor.isNotBlank() ||
            bannerSnippet.isNotBlank() ||
            hintSaysReply ||
            bannerNodes.isNotEmpty()

        if (!inReplyMode) {
            if (hintSaysNormalComment) {
                stickyReplyAuthor = ""
                stickyReplyComment = ""
            }
            return "" to ""
        }

        val resolvedComment = when {
            bannerSnippet.isNotBlank() -> bannerSnippet
            selectedComment != null &&
                (targetAuthor.isBlank() || authorsMatch(selectedComment.author, targetAuthor)) -> selectedComment.text
            targetAuthor.isNotBlank() -> findLatestCommentByAuthor(targetAuthor, visibleComments)
            selectedComment != null -> selectedComment.text
            visibleComments.isNotEmpty() -> visibleComments.last().text
            else -> ""
        }

        val finalAuthor = targetAuthor.ifBlank { selectedComment?.author.orEmpty() }
            .ifBlank { if (hintSaysReply) stickyReplyAuthor else "" }
        val finalComment = resolvedComment.ifBlank {
            if (finalAuthor.isNotBlank() && authorsMatch(finalAuthor, stickyReplyAuthor)) stickyReplyComment else ""
        }

        if (finalAuthor.isNotBlank() || finalComment.isNotBlank()) {
            stickyReplyAuthor = finalAuthor
            stickyReplyComment = finalComment
        }
        return finalAuthor to finalComment
    }

    private fun findLatestCommentByAuthor(
        targetAuthor: String,
        visibleComments: List<CommentRecord>,
    ): String {
        val visibleHit = visibleComments.lastOrNull { authorsMatch(it.author, targetAuthor) }
        if (visibleHit != null) return visibleHit.text
        val stickyHit = stickyComments.values.lastOrNull { authorsMatch(it.author, targetAuthor) }
        return stickyHit?.text.orEmpty()
    }

    private fun selectExplicitTitle(
        postPart: List<RawScreenText>,
        normalizedToolbar: String,
        topHeaderCutoffY: Int,
        hasStickyPost: Boolean,
    ): RawScreenText? {
        postPart.firstOrNull { isPostTitleViewId(it.id) }?.let { return it }
        val candidates = postPart.filter { item ->
            !item.postBody && !item.isAuthor &&
                !item.isReplyBanner &&
                !isListRowTitle(item.value) &&
                !isListRowViewId(item.id) &&
                (("title" in item.id || "subject" in item.id) ||
                    bracketPrefix.containsMatchIn(item.value) ||
                    (item.heading && item.value.length >= 3))
        }
        if (candidates.isEmpty()) return null

        if (normalizedToolbar.isNotBlank()) {
            return candidates.firstOrNull { matchesToolbar(it.value, normalizedToolbar) }
        }

        val topCandidates = candidates.filter { it.top <= topHeaderCutoffY }
        if (topCandidates.isEmpty()) return null
        if (hasStickyPost) {
            return topCandidates.firstOrNull { "title" in it.id || "subject" in it.id }
                ?: topCandidates.firstOrNull { bracketPrefix.containsMatchIn(it.value) }
        }
        return topCandidates.firstOrNull { "title" in it.id || "subject" in it.id }
            ?: topCandidates.firstOrNull { bracketPrefix.containsMatchIn(it.value) }
            ?: topCandidates.firstOrNull { it.heading && it.value.length >= 3 }
    }

    private fun trimBottomPostList(items: List<RawScreenText>): List<RawScreenText> {
        val result = mutableListOf<RawScreenText>()
        for (item in items) {
            if (!item.postBody && (footerDivider.containsMatchIn(item.value) || otherPostLabel.matches(item.value))) break
            if (result.isNotEmpty() && !item.postBody && isListRowTitle(item.value)) break
            if (item.postBody || !isListRowTitle(item.value)) {
                result += item
            }
        }
        return result
    }

    private fun filterAdsAndFooter(ordered: List<RawScreenText>): List<RawScreenText> {
        val result = mutableListOf<RawScreenText>()
        var skippingAdBlock = false
        for (item in ordered) {
            val v = item.value
            if (!item.postBody && adBlockStart.containsMatchIn(v)) {
                skippingAdBlock = true
                continue
            }
            if (item.postBody || isPostTitleViewId(item.id) || commentLabel.matches(v) || (bracketPrefix.containsMatchIn(v) && !isListRowTitle(v))) {
                skippingAdBlock = false
            }
            if (skippingAdBlock) {
                continue
            }
            if (adNoisePattern.containsMatchIn(v)) continue
            result += item
        }
        return result
    }

    companion object {
        private const val MAX_STICKY_COMMENTS = 24
        val adViewIdPattern = Regex("""(?:^|_)(?:ad|ads|adview|banner|powerlink|sponsor)(?:$|_)""")
        val bracketPrefix = Regex("""^\[[^\]]{1,24}\]\s+.+""")
        val placeholder = Regex("(?:댓글|답글|내용)(?:을)?\\s*(?:입력|작성)(?:해\\s*주세요|하세요|하기)?[.!…]*")
        val metadata = Regex(
            """(?:\d{1,4}[./-]\d{1,2}(?:[./-]\d{1,2})?(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?|\d{1,2}:\d{2}(?::\d{2})?|\d+\s*(?:초|분|시간|일)\s*전|(?:조회|추천|비추천)\s*[\d,]+(?:\s*\*{1,2}\s*(?:조회|추천|비추천)\s*[\d,]+)*|[\d,.]+|ㅇㅇ(?:\s*[\[(][^\]\)]*[\])])?)""",
        )
        val commentLabel = Regex("""(?:전체\s*)?댓글(?:\s*\(?[\d,]+(?:개)?\)?)?""")
        val adBlockStart = Regex("""파워링크|스폰서|^(?:Ad|AD)\b|계약\s*축하금|입주시까지""")
        val adNoisePattern = Regex("""파워링크\s*광고|m\.place\.naver|map\.naver|전국최하가|계약\s*축하금|지금\s*보러가기|댓글\s*위로""")
        val otherPostLabel = Regex("""(?:이전\s*글|다음\s*글|관련\s*글|실시간\s*베스트(?:\s*글)?)(?:\s*[:·|]\s*.*)?""")
        fun isPostTitleViewId(id: String): Boolean = id == "read_header_subject" || id == "read_subject"

        private val otherPostIds = listOf("next_post", "prev_post", "previous_post", "related_post", "live_best")
        fun isOtherPostViewId(id: String): Boolean =
            id.startsWith("read_like_posts") || id.startsWith("post_list_") || id.startsWith("post_container_fragment_list") ||
                id == "list_recycler" ||
                ((id.startsWith("read_") || id.startsWith("post_")) &&
                    otherPostIds.any { it in id })

        val footerDivider = Regex("""^(?:다음글|이전글|관련글|인기글|전체글|개념글|공지|실시간\s*베스트)(?:\s|$|:)""")
        val dcconTrayLabel = Regex("""대왕콘|별칭\s*>$|^글자콘$""")
        val galleryHeaderPattern = Regex("""(?:마이너\s*|미니\s*)?갤러리$|^(?:디시인사이드|실북갤|실시간\s*베스트|개념글|최근\s*방문|즐겨찾기)$""")
        private val listRowStarPrefix = Regex("""^\*{2,}\s+""")
        private val listRowCommentSuffix = Regex("""\s+\[\d+(?:/\d+)?\]$""")
        private val leadingBracketTag = Regex("""^\[[^\]]{1,24}\]\s*""")
        private val multiSpaces = Regex("""[\s\u00A0]+""")
        private val replyToAuthorPattern = Regex("""^@?([^\s@]{1,24}(?:\([^)]{1,18}\))?)\s*(?:님에게|에게)\s*답글""")
        private val replyTargetLabelPattern = Regex("""^답글\s*(?:대상|작성)\s*[:·]?\s*@?([^\s@]{1,24}(?:\([^)]{1,18}\))?)""")
        private val replyAtAuthorPattern = Regex("""^@([^\s@]{1,24}(?:\([^)]{1,18}\))?)\s*(?:답글|에게|님)""")
        private val replyHintKeyword = Regex("""답글""")
        private val normalCommentHintKeyword = Regex("""댓글\s*입력""")
        private val bareMentionOnly = Regex("""^@[^\s@]{1,24}(?:\([^)]{1,18}\))?$""")
        private val draftLeadingMention = Regex("""^@([^\s@]{1,24}(?:\([^)]{1,18}\))?)\s+""")
        private val ipSuffixPattern = Regex("""\s*[\[(][\d.*]+[\])]$""")
        val controls = setOf(
            "뒤로", "닫기", "더보기", "검색", "새로고침", "공유", "신고", "등록", "목록",
            "추천", "비추천", "답글", "갤러리", "갤로그", "디시콘", "개념글", "글쓰기", "본문 보기",
            "알림", "대왕콘",
            "전체", "일반", "정보", "활용", "자료", "후기", "질문", "잡담", "공지", "이슈", "유머", "창작", "번역", "리뷰",
            "등록순", "최신순", "추천순", "인기순", "댓글순", "답글순",
        )

        fun normalizeSpaces(text: String): String =
            text.replace('\u00A0', ' ').replace(multiSpaces, " ").trim()

        fun stripEllipsis(text: String): String =
            text.removeSuffix("...").removeSuffix("…").trim()

        fun isListRowTitle(value: String): Boolean {
            val v = normalizeSpaces(value)
            return listRowStarPrefix.containsMatchIn(v) || listRowCommentSuffix.containsMatchIn(v)
        }

        private fun isListRowViewId(id: String): Boolean =
            "post_list" in id || "list_subject" in id || "item_subject" in id || "minor_subject" in id

        fun isReplyPromptText(value: String): Boolean {
            val v = normalizeSpaces(value)
            return replyToAuthorPattern.containsMatchIn(v) ||
                replyTargetLabelPattern.containsMatchIn(v) ||
                replyAtAuthorPattern.containsMatchIn(v) ||
                v.endsWith("답글 입력") ||
                v.endsWith("답글 작성 중")
        }

        fun extractReplyAuthorFromPrompt(value: String): String {
            val v = normalizeSpaces(value)
            if (v.isEmpty()) return ""
            val match = replyToAuthorPattern.find(v)
                ?: replyTargetLabelPattern.find(v)
                ?: replyAtAuthorPattern.find(v)
            return cleanAuthorName(match?.groupValues?.getOrNull(1).orEmpty())
        }

        private fun cleanAuthorName(raw: String): String =
            normalizeSpaces(raw).removePrefix("@").removeSuffix("님").trim()

        private fun normalizeAuthor(raw: String): String =
            cleanAuthorName(raw).lowercase()

        private fun authorsMatch(a: String, b: String): Boolean {
            val na = normalizeAuthor(a)
            val nb = normalizeAuthor(b)
            if (na.isEmpty() || nb.isEmpty()) return false
            if (na == nb) return true
            val baseA = na.replace(ipSuffixPattern, "").trim()
            val baseB = nb.replace(ipSuffixPattern, "").trim()
            return baseA.isNotEmpty() && baseA == baseB
        }

        fun matchesToolbar(candidate: String, normalizedToolbar: String): Boolean {
            val tb = stripEllipsis(normalizeSpaces(normalizedToolbar))
            if (tb.length < 2) return false
            val raw = normalizeSpaces(candidate)
            val stripped = raw.replace(leadingBracketTag, "").trim()
            return raw.startsWith(tb) ||
                stripped.startsWith(tb) ||
                stripped.contains(tb) ||
                (stripped.length >= 4 && tb.startsWith(stripped))
        }

        private fun toolbarTitlesMatch(a: String, b: String): Boolean {
            val x = stripEllipsis(normalizeSpaces(a))
            val y = stripEllipsis(normalizeSpaces(b))
            if (x.isEmpty() || y.isEmpty()) return false
            return x == y || x.startsWith(y) || y.startsWith(x)
        }

        fun isNoiseText(value: String): Boolean {
            val trimmed = normalizeSpaces(value)
            if (trimmed.isEmpty()) return true
            if (trimmed in controls) return true
            if (metadata.matches(trimmed)) return true
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return true
            if (trimmed.endsWith("댓글 입력") || trimmed.contains("[작성글 검색]")) return true
            if (dcconTrayLabel.containsMatchIn(trimmed)) return true
            return false
        }
    }
}
