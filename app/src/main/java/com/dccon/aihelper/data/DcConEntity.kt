package com.dccon.aihelper.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.dccon.aihelper.model.DcConItem
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Entity(tableName = "dccon_items")
data class DcConEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val packName: String,
    val title: String,
    val tags: String,
    val description: String,
    val ocrCaption: String = "",
    val reactionAxes: String = "[]",
    val exampleReplies: String = "[]",
    val hasEmbedding: Boolean = false,
    val dcConPackageIdx: String?,
    val dcConDetailIdx: String?,
    val imageUri: String?,
    val favorite: Boolean,
    val useCount: Int,
    val lastUsedAt: Long,
) {
    fun toModel(): DcConItem = DcConItem(
        id = id,
        packName = packName,
        title = title,
        tags = decodeStringList(tags),
        description = description,
        ocrCaption = ocrCaption,
        reactionAxes = decodeStringList(reactionAxes),
        exampleReplies = decodeStringList(exampleReplies),
        hasEmbedding = hasEmbedding,
        dcConPackageIdx = dcConPackageIdx,
        dcConDetailIdx = dcConDetailIdx,
        imageUri = imageUri,
        favorite = favorite,
        useCount = useCount,
        lastUsedAt = lastUsedAt,
    )
}

@Entity(tableName = "dccon_embeddings")
data class DcConEmbeddingEntity(
    @PrimaryKey val iconId: Long,
    val vectorBlob: ByteArray,
    val dim: Int,
    val modelVersion: Int = 2,
    val updatedAt: Long = System.currentTimeMillis(),
)

private val listJson = Json { ignoreUnknownKeys = true }

private fun decodeStringList(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    return runCatching { listJson.decodeFromString<List<String>>(raw) }
        .getOrElse { emptyList() }
}

fun DcConItem.toEntity(): DcConEntity = DcConEntity(
    id = id,
    packName = packName,
    title = title,
    tags = listJson.encodeToString(tags),
    description = description,
    ocrCaption = ocrCaption,
    reactionAxes = listJson.encodeToString(reactionAxes),
    exampleReplies = listJson.encodeToString(exampleReplies),
    hasEmbedding = hasEmbedding,
    dcConPackageIdx = dcConPackageIdx,
    dcConDetailIdx = dcConDetailIdx,
    imageUri = imageUri,
    favorite = favorite,
    useCount = useCount,
    lastUsedAt = lastUsedAt,
)
