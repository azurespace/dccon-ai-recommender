package com.dccon.aihelper.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class DcConDao {
    @Query("SELECT * FROM dccon_items ORDER BY favorite DESC, useCount DESC, id DESC")
    abstract fun observeAll(): Flow<List<DcConEntity>>

    @Query("SELECT * FROM dccon_items ORDER BY favorite DESC, useCount DESC, id DESC")
    abstract suspend fun getAll(): List<DcConEntity>

    @Query("SELECT * FROM dccon_items WHERE id = :id")
    abstract suspend fun getById(id: Long): DcConEntity?

    @Query("SELECT COUNT(*) FROM dccon_items")
    abstract suspend fun count(): Int

    @Upsert
    abstract suspend fun upsert(entity: DcConEntity): Long

    @Upsert
    abstract suspend fun insertAll(entities: List<DcConEntity>): List<Long>

    @Transaction
    open suspend fun insertIfEmpty(entities: List<DcConEntity>) {
        if (count() == 0) insertAll(entities)
    }

    @Query("DELETE FROM dccon_items WHERE id = :id")
    abstract suspend fun deleteItemRow(id: Long)

    @Query("DELETE FROM dccon_embeddings WHERE iconId = :id")
    abstract suspend fun deleteEmbeddingRow(id: Long)

    @Transaction
    open suspend fun deleteById(id: Long) {
        deleteItemRow(id)
        deleteEmbeddingRow(id)
    }

    @Query("DELETE FROM dccon_items WHERE id IN (:ids)")
    abstract suspend fun deleteItemRowsByIds(ids: List<Long>)

    @Query("DELETE FROM dccon_embeddings WHERE iconId IN (:ids)")
    abstract suspend fun deleteEmbeddingRowsByIds(ids: List<Long>)

    @Transaction
    open suspend fun deleteByIds(ids: List<Long>) {
        if (ids.isEmpty()) return
        for (chunk in ids.chunked(500)) {
            deleteItemRowsByIds(chunk)
            deleteEmbeddingRowsByIds(chunk)
        }
    }

    @Query("DELETE FROM dccon_items")
    abstract suspend fun deleteAllItems()

    @Query("DELETE FROM dccon_embeddings")
    abstract suspend fun deleteAllEmbeddings()

    @Transaction
    open suspend fun deleteAll() {
        deleteAllItems()
        deleteAllEmbeddings()
    }

    @Query(
        "UPDATE dccon_items SET useCount = useCount + 1, " +
            "lastUsedAt = MAX(lastUsedAt, :timestamp) WHERE id = :id",
    )
    abstract suspend fun incrementUsage(id: Long, timestamp: Long)

    @Query("UPDATE dccon_items SET favorite = :favorite WHERE id = :id")
    abstract suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("UPDATE dccon_items SET hasEmbedding = :hasEmbedding WHERE id = :id")
    abstract suspend fun setHasEmbedding(id: Long, hasEmbedding: Boolean)

    @Upsert
    abstract suspend fun upsertEmbedding(entity: DcConEmbeddingEntity)

    @Upsert
    abstract suspend fun upsertEmbeddings(entities: List<DcConEmbeddingEntity>)

    @Query("SELECT * FROM dccon_embeddings")
    abstract suspend fun getAllEmbeddings(): List<DcConEmbeddingEntity>

    @Query("SELECT COUNT(*) FROM dccon_embeddings")
    abstract suspend fun countEmbeddings(): Int
}
