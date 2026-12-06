package com.dccon.aihelper.ai

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object ReasoningEffort {
    private val common = listOf("low", "medium", "high")
    private val extended = common + listOf("xhigh", "max")

    fun choices(model: String): List<String> {
        val id = model.lowercase().trim()
        val levels = when {
            id == "gpt-6-sol" -> listOf("none") + extended
            id in setOf("gpt-6-luna", "gpt-5.6-luna") -> extended
            id in setOf("gpt-6.2-sol", "gpt-6.2-astra", "gpt-6.1-terra", "gpt-6.1-sol",
                "gpt-6-astra", "gpt-5.6-sol", "gpt-5.6-terra") -> extended + "ultra"
            id.endsWith("-pro") || id.startsWith("o1-pro") || id.startsWith("o3-pro") -> emptyList()
            id.startsWith("gpt-5") || id.startsWith("gpt-6") || id == "o1" ||
                id.startsWith("o1-20") || id.startsWith("o3") || id.startsWith("o4") -> common
            else -> return emptyList()
        }
        return listOf("auto") + levels
    }

    fun effective(model: String, preference: String): String? =
        preference.takeIf { it != "auto" && it in choices(model) }
}

internal fun JsonObjectBuilder.putReasoningEffort(effort: String?) {
    if (effort != null) put("reasoning", buildJsonObject { put("effort", effort) })
}
