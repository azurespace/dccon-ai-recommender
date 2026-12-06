package com.dccon.aihelper.data

import com.dccon.aihelper.model.DcConItem
import kotlinx.serialization.json.Json

object DcConJsonCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    fun encode(items: List<DcConItem>): String = json.encodeToString(items)

    fun decode(source: String): List<DcConItem> = json.decodeFromString(source)
}
