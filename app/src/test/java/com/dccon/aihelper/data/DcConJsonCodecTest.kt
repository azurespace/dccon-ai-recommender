package com.dccon.aihelper.data

import com.dccon.aihelper.model.DcConItem
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DcConJsonCodecTest {
    @Test
    fun roundTripPreservesAllItemFields() {
        val items = listOf(
            DcConItem(
                id = 12,
                packName = "페페콘",
                title = "페페 따봉",
                tags = listOf("감사", "따봉,인정", "\"좋아요\""),
                description = "엄지를 든 페페",
                dcConPackageIdx = "42",
                dcConDetailIdx = "11",
                imageUri = "content://icons/12",
                favorite = true,
                useCount = 4,
                lastUsedAt = 1733400000000,
            ),
            DcConItem(packName = "둘리콘", title = "둘리 빵터짐"),
        )

        assertEquals(items, DcConJsonCodec.decode(DcConJsonCodec.encode(items)))
    }

    @Test
    fun importIgnoresUnknownFieldsAndFillsDefaults() {
        val json = """[{"packName":"페페콘","title":"페페 팝콘","futureField":true}]"""

        assertEquals(
            listOf(DcConItem(packName = "페페콘", title = "페페 팝콘")),
            DcConJsonCodec.decode(json),
        )
    }

    @Test
    fun malformedJsonFails() {
        assertThrows(SerializationException::class.java) { DcConJsonCodec.decode("[{") }
    }

    @Test
    fun missingRequiredFieldsFail() {
        assertThrows(SerializationException::class.java) {
            DcConJsonCodec.decode("""[{"packName":"페페콘"}]""")
        }
    }
}
