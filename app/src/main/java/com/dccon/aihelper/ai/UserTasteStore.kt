package com.dccon.aihelper.ai

import android.content.Context
import android.content.SharedPreferences
import com.dccon.aihelper.model.DcConItem
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class UserTasteState(
    val mutedIconIds: Set<Long> = emptySet(),
    val mutedPackNames: Set<String> = emptySet(),
    val profile: UserTasteProfile = UserTasteProfile(),
    @Transient val revision: Long = 0L,
) {
    fun isMuted(item: DcConItem): Boolean =
        item.id in mutedIconIds || normalizeName(item.packName) in mutedPackNames
}

@Serializable
internal data class UserTasteProfile(
    private val iconAffinity: Map<Long, Float> = emptyMap(),
    private val packAffinity: Map<String, Float> = emptyMap(),
    private val axisAffinity: Map<String, Float> = emptyMap(),
) {
    fun recordSelection(item: DcConItem, reactionLabel: String?): UserTasteProfile {
        val pack = normalizeName(item.packName).takeIf(String::isNotEmpty)
        val axes = item.reactionAxes.map(::normalizeName).filter(String::isNotEmpty).distinct()
        val label = reactionLabel?.let(::normalizeName)?.takeIf(String::isNotEmpty)
        return UserTasteProfile(
            iconAffinity = iconAffinity.decayAndIncrement(listOf(item.id)),
            packAffinity = packAffinity.decayAndIncrement(listOfNotNull(pack)),
            axisAffinity = axisAffinity.decayAndIncrement(axes + listOfNotNull(label)),
        )
    }

    fun affinityBoost(item: DcConItem): Float {
        val icon = iconAffinity[item.id].orZero()
        val pack = packAffinity[normalizeName(item.packName)].orZero()
        val axis = item.reactionAxes.maxOfOrNull { axisAffinity[normalizeName(it)].orZero() } ?: 0f
        return (0.06f * saturate(icon) + 0.045f * saturate(pack) + 0.035f * saturate(axis))
            .coerceIn(0f, 0.14f)
    }

    fun topPreferredPacks(limit: Int): List<String> = packAffinity.topKeys(limit)

    fun topPreferredAxes(limit: Int): List<String> = axisAffinity.topKeys(limit)

    private fun Float?.orZero(): Float = this ?: 0f

    private fun saturate(score: Float): Float = score / (score + 4f)

    private fun <K> Map<K, Float>.decayAndIncrement(selected: List<K>): Map<K, Float> = buildMap {
        for ((key, score) in this@decayAndIncrement) {
            val decayed = score * 0.97f
            if (decayed >= 0.02f) put(key, decayed)
        }
        for (key in selected) put(key, (get(key).orZero() + 1f).coerceAtMost(20f))
    }

    private fun Map<String, Float>.topKeys(limit: Int): List<String> = entries
        .sortedWith(compareByDescending<Map.Entry<String, Float>> { it.value }.thenBy { it.key })
        .take(limit.coerceAtLeast(0))
        .map { it.key }
}

class UserTasteStore private constructor(private val preferences: SharedPreferences?) {
    constructor() : this(null)

    constructor(context: Context) : this(context.getSharedPreferences("dccon_user_taste", Context.MODE_PRIVATE))

    @Volatile
    internal var state: UserTasteState = preferences?.getString(STATE_KEY, null)?.let { stored ->
        runCatching { Json.decodeFromString<UserTasteState>(stored) }.getOrNull()
    } ?: UserTasteState()
        private set

    private val _mutedIconIds = MutableStateFlow(state.mutedIconIds)
    private val _mutedPackNames = MutableStateFlow(state.mutedPackNames)
    val mutedIconIds: StateFlow<Set<Long>> = _mutedIconIds.asStateFlow()
    val mutedPackNames: StateFlow<Set<String>> = _mutedPackNames.asStateFlow()

    fun recordSelection(item: DcConItem, reactionLabel: String? = null) = update {
        it.copy(profile = it.profile.recordSelection(item, reactionLabel))
    }

    fun muteIcon(iconId: Long) = update { it.copy(mutedIconIds = it.mutedIconIds + iconId) }

    fun unmuteIcon(iconId: Long) = update { it.copy(mutedIconIds = it.mutedIconIds - iconId) }

    fun mutePack(packName: String) {
        val name = normalizeName(packName)
        if (name.isNotEmpty()) update { it.copy(mutedPackNames = it.mutedPackNames + name) }
    }

    fun unmutePack(packName: String) = update {
        it.copy(mutedPackNames = it.mutedPackNames - normalizeName(packName))
    }

    fun clearAllMutes() = update { it.copy(mutedIconIds = emptySet(), mutedPackNames = emptySet()) }

    fun isMuted(item: DcConItem): Boolean = state.isMuted(item)

    fun affinityBoost(item: DcConItem): Float = state.profile.affinityBoost(item)

    fun topPreferredPacks(limit: Int = 5): List<String> = state.profile.topPreferredPacks(limit)

    fun topPreferredAxes(limit: Int = 5): List<String> = state.profile.topPreferredAxes(limit)

    @Synchronized
    private fun update(transform: (UserTasteState) -> UserTasteState) {
        val next = transform(state)
        if (next == state) return
        state = next.copy(revision = state.revision + 1)
        preferences?.edit()?.putString(STATE_KEY, Json.encodeToString(state))?.apply()
        _mutedIconIds.value = next.mutedIconIds
        _mutedPackNames.value = next.mutedPackNames
    }

    private companion object {
        const val STATE_KEY = "state"
    }
}

private fun normalizeName(name: String): String = name.trim().lowercase(Locale.ROOT)
