package com.dccon.aihelper.data

import androidx.room.withTransaction
import com.dccon.aihelper.model.DcConItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class DcConMergeResult(
    val addedIds: Set<Long>,
    val existingCount: Int,
    val libraryCount: Int,
)

class DcConRepository(private val database: DcConDatabase) {
    private val dao = database.dcConDao()

    fun observeAll(): Flow<List<DcConItem>> =
        dao.observeAll().map { entities -> entities.map(DcConEntity::toModel) }

    suspend fun getAll(): List<DcConItem> = dao.getAll().map(DcConEntity::toModel)

    suspend fun seedDefaultsIfEmpty() =
        dao.insertIfEmpty(DefaultDcConPresets.items.map { it.toEntity() })

    suspend fun save(item: DcConItem): Long {
        val rowId = dao.upsert(item.toEntity())
        return if (rowId == -1L) item.id else rowId
    }

    suspend fun delete(id: Long) = dao.deleteById(id)

    suspend fun deleteByIds(ids: List<Long>) = dao.deleteByIds(ids)

    suspend fun deleteAll() = dao.deleteAll()

    suspend fun toggleFavorite(id: Long, favorite: Boolean) = dao.setFavorite(id, favorite)

    suspend fun recordUsage(id: Long) = dao.incrementUsage(id, System.currentTimeMillis())

    suspend fun exportJson(): String = DcConJsonCodec.encode(getAll())

    suspend fun importJson(json: String): Int {
        val items = DcConJsonCodec.decode(json)
        // Apply explicit IDs first so generated IDs cannot collide with them in the same import.
        val entities = items.map { it.toEntity() }
        dao.insertAll(entities.sortedBy { it.id == 0L })
        return entities.size
    }

    /**
     * Merges synced DCInside items into Room DB, deduplicating by (dcConPackageIdx, dcConDetailIdx)
     * while preserving any previously cached description, favorite status, and usage stats.
     */
    suspend fun mergeSyncedItems(
        syncedItems: List<DcConItem>,
        replaceExisting: Boolean = false,
    ): DcConMergeResult = database.withTransaction {
        if (syncedItems.isEmpty()) {
            return@withTransaction DcConMergeResult(emptySet(), 0, dao.count())
        }
        if (replaceExisting) dao.deleteAll()
        val byDcKey = getAll().mapNotNull { item ->
            item.dcKey()?.let { it to item }
        }.toMap()
        val seen = mutableSetOf<Pair<String, String>>()
        val mergedItems = syncedItems.mapNotNull { incoming ->
            val key = incoming.dcKey()
            if (key != null && !seen.add(key)) return@mapNotNull null
            val matched = key?.let { byDcKey[it] }
            if (matched != null) {
                incoming.copy(
                    id = matched.id,
                    description = matched.description.ifBlank { incoming.description },
                    ocrCaption = matched.ocrCaption.ifBlank { incoming.ocrCaption },
                    reactionAxes = matched.reactionAxes.ifEmpty { incoming.reactionAxes },
                    exampleReplies = matched.exampleReplies.ifEmpty { incoming.exampleReplies },
                    hasEmbedding = matched.hasEmbedding,
                    favorite = matched.favorite,
                    useCount = matched.useCount,
                    lastUsedAt = matched.lastUsedAt,
                    tags = (matched.tags + incoming.tags).distinct(),
                )
            } else {
                incoming.copy(id = 0L)
            }
        }
        val addedIds = dao.insertAll(mergedItems.map { it.toEntity() }).filter { it > 0L }.toSet()
        DcConMergeResult(addedIds, mergedItems.size - addedIds.size, dao.count())
    }

    private fun DcConItem.dcKey(): Pair<String, String>? {
        val packageIdx = dcConPackageIdx?.takeIf(String::isNotBlank) ?: return null
        val detailIdx = dcConDetailIdx?.takeIf(String::isNotBlank) ?: return null
        return packageIdx to detailIdx
    }

    suspend fun saveEmbedding(iconId: Long, quantizedVector: ByteArray, dim: Int, modelVersion: Int = 2) {
        dao.upsertEmbedding(
            DcConEmbeddingEntity(
                iconId = iconId,
                vectorBlob = quantizedVector,
                dim = dim,
                modelVersion = modelVersion,
            ),
        )
        dao.setHasEmbedding(iconId, true)
    }

    suspend fun getAllEmbeddings(): List<DcConEmbeddingEntity> = dao.getAllEmbeddings()
}
