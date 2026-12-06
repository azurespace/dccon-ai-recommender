package com.dccon.aihelper.data

import com.dccon.aihelper.model.DcConItem

object DefaultDcConPresets {
    val items: List<DcConItem> = listOf(
        preset("고양이콘", "고양이 동공지진", listOf("당황", "어이없음", "황당"), "황당한 전개에 눈이 커지는 고양이"),
        preset("둘리콘", "둘리 빵터짐", listOf("빵터짐", "ㅋㅋㅋ", "웃음"), "터지는 드립에 크게 웃는 둘리"),
        preset("페페콘", "페페 따봉", listOf("감사", "따봉", "고마워"), "도움을 받거나 좋은 정보를 봤을 때 엄지를 든 페페"),
        preset("둘리콘", "선 넘네", listOf("팩폭", "일침", "반박"), "과한 주장에 짧게 한마디 던지는 둘리"),
        preset("페페콘", "페페 오열", listOf("눈물", "오열", "위로"), "슬프거나 억울한 사연에 눈물을 흘리는 페페"),
        preset("고양이콘", "화난 고양이", listOf("화남", "분노", "짜증"), "못마땅한 상황에 인상을 쓰는 고양이"),
        preset("고양이콘", "고양이 흘깃", listOf("의심", "눈치", "수상"), "미심쩍은 주장에 옆눈으로 보는 고양이"),
        preset("펭수콘", "펭수 박수", listOf("축하", "박수", "성공"), "성공 인증이나 기쁜 소식에 박수를 보내는 펭수"),
        preset("고양이콘", "누운 고양이", listOf("피곤", "퇴근", "현타"), "기운이 빠져 바닥에 늘어진 고양이"),
        preset("페페콘", "페페 끄덕", listOf("동의", "인정", "끄덕"), "공감되는 의견에 조용히 고개를 끄덕이는 페페"),
        preset("둘리콘", "둘리 외면", listOf("무시", "스루", "패스"), "어그로나 반복되는 얘기를 보고 고개를 돌리는 둘리"),
        preset("페페콘", "페페 팝콘", listOf("기대", "팝콘", "관전"), "흥미진진한 전개를 팝콘을 먹으며 지켜보는 페페"),
    )
}

private fun preset(pack: String, title: String, tags: List<String>, description: String) =
    DcConItem(packName = pack, title = title, tags = tags, description = description)
