package com.dccon.aihelper.service

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.abs
import kotlin.math.roundToInt

class PackOrderCache private constructor(private val preferences: SharedPreferences?) {
    constructor(context: Context) : this(context.getSharedPreferences("dccon_pack_order", Context.MODE_PRIVATE))
    constructor() : this(preferences = null)

    private val indices = mutableMapOf<String, Int>().apply {
        preferences?.all?.forEach { (name, value) ->
            if (value is Int && value >= 0) put(name, value)
        }
    }

    @Synchronized
    fun record(packName: String, adapterIndex: Int) {
        val name = normalizePackName(packName)
        if (adapterIndex < 0 || name.isBlank() || indices[name] == adapterIndex) return

        val displaced = indices.entries.firstOrNull { it.value == adapterIndex }?.key
        if (displaced != null) indices.remove(displaced)
        indices[name] = adapterIndex
        preferences?.edit()?.apply {
            if (displaced != null) remove(displaced)
            putInt(name, adapterIndex)
        }?.apply()
    }

    @Synchronized
    fun indexOf(packName: String): Int? = indices[normalizePackName(packName)]

    /**
     * Estimates the target pack's adapter index in DCInside's `tab_list` using:
     * 1. Exact cached index if known,
     * 2. Linear interpolation or nearest-anchor offset from DB (`/my/setting`) pack order
     *    anchored by the live selected tab and any previously learned pack indices.
     */
    @Synchronized
    fun estimateIndex(
        targetPackName: String,
        currentPackName: String? = null,
        currentAdapterIndex: Int? = null,
        catalogPackNames: List<String> = emptyList(),
    ): Int? {
        indexOf(targetPackName)?.let { return it }
        if (catalogPackNames.isEmpty()) return null

        val normalizedCatalog = LinkedHashMap<String, Int>(catalogPackNames.size)
        for (raw in catalogPackNames) {
            val key = normalizePackName(raw)
            if (key.isNotEmpty() && key !in normalizedCatalog) {
                normalizedCatalog[key] = normalizedCatalog.size
            }
        }
        val targetRank = normalizedCatalog[normalizePackName(targetPackName)] ?: return null

        val anchors = mutableMapOf<Int, Int>()
        for ((cachedName, cachedIdx) in indices) {
            val rank = normalizedCatalog[cachedName] ?: continue
            anchors[rank] = cachedIdx
        }
        if (currentPackName != null && currentAdapterIndex != null && currentAdapterIndex >= 0) {
            normalizedCatalog[normalizePackName(currentPackName)]?.let { rank ->
                anchors[rank] = currentAdapterIndex
            }
        }

        if (anchors.isEmpty()) {
            // Typical DCInside tab_list has 1–2 leading utility tabs (recent / favorites).
            val leadingUtilityOffset = (currentAdapterIndex?.plus(1) ?: 2).coerceIn(1, 3)
            return (targetRank + leadingUtilityOffset).coerceAtLeast(1)
        }

        val lower = anchors.entries.filter { it.key < targetRank }.maxByOrNull { it.key }
        val upper = anchors.entries.filter { it.key > targetRank }.minByOrNull { it.key }
        if (lower != null && upper != null && upper.value > lower.value) {
            val ratio = (targetRank - lower.key).toFloat() / (upper.key - lower.key).toFloat()
            val interpolated = lower.value + (ratio * (upper.value - lower.value)).roundToInt()
            return interpolated.coerceAtLeast(1)
        }

        val nearest = anchors.entries.minByOrNull { abs(it.key - targetRank) } ?: return null
        return (nearest.value + (targetRank - nearest.key)).coerceAtLeast(1)
    }

    @Synchronized
    fun preferredDirections(currentPackName: String?, targetPackName: String): List<Int> =
        preferredDirections(currentPackName, targetPackName, currentAdapterIndex = null, catalogPackNames = emptyList())

    @Synchronized
    fun preferredDirections(
        currentPackName: String?,
        targetPackName: String,
        currentAdapterIndex: Int?,
        catalogPackNames: List<String>,
    ): List<Int> {
        val current = currentAdapterIndex ?: currentPackName?.let(::indexOf)
        val target = indexOf(targetPackName)
            ?: estimateIndex(targetPackName, currentPackName, currentAdapterIndex, catalogPackNames)
        val direction = when {
            target == null -> -1
            current == null -> if (target <= 4) -1 else 1
            target > current -> 1
            else -> -1
        }
        return listOf(direction, -direction)
    }

    @Synchronized
    fun invalidate(packName: String) {
        val name = normalizePackName(packName)
        if (indices.remove(name) != null) preferences?.edit()?.remove(name)?.apply()
    }

    @Synchronized
    fun clear() {
        indices.clear()
        preferences?.edit()?.clear()?.apply()
    }
}
