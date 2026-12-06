package com.dccon.aihelper.ai

import com.dccon.aihelper.data.DcConEmbeddingEntity
import java.util.PriorityQueue
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

class InMemoryVectorStore {
    private val lock = ReentrantReadWriteLock()
    private val rows = HashMap<Long, Int>()
    private var dim = 0
    private var ids = LongArray(0)
    private var data = ByteArray(0)
    private var norms = FloatArray(0)
    private val bestFirst = compareByDescending<Pair<Long, Float>> { it.second }.thenBy { it.first }

    val size: Int
        get() = lock.read { rows.size }

    val dimension: Int
        get() = lock.read { dim }

    fun getVector(iconId: Long): ByteArray? = lock.read {
        val row = rows[iconId] ?: return@read null
        data.copyOfRange(row * dim, (row + 1) * dim)
    }

    fun loadAll(entries: List<DcConEmbeddingEntity>) {
        val latestById = LinkedHashMap<Long, DcConEmbeddingEntity>()
        for (entry in entries) {
            if (entry.dim <= 0 || entry.vectorBlob.size != entry.dim) continue
            val previous = latestById[entry.iconId]
            if (previous == null || entry.updatedAt >= previous.updatedAt) {
                latestById[entry.iconId] = entry
            }
        }
        val selected = latestById.values.groupBy { it.dim }.values.maxWithOrNull(
            compareBy<List<DcConEmbeddingEntity>> { it.size }
                .thenBy { group -> group.maxOf { it.updatedAt } }
                .thenBy { it.first().dim },
        ).orEmpty()
        val newDim = selected.firstOrNull()?.dim ?: 0
        val newIds = LongArray(selected.size)
        val newData = ByteArray(Math.multiplyExact(selected.size, newDim))
        val newNorms = FloatArray(selected.size)
        for ((index, entry) in selected.withIndex()) {
            val offset = index * newDim
            newIds[index] = entry.iconId
            entry.vectorBlob.copyInto(newData, offset)
            newNorms[index] = VectorQuantizer.norm(newData, offset, newDim)
        }
        lock.write {
            dim = newDim
            ids = newIds
            data = newData
            norms = newNorms
            rows.clear()
            for (index in newIds.indices) rows[newIds[index]] = index
        }
    }

    fun upsert(iconId: Long, quantizedVector: ByteArray) {
        lock.write {
            require(quantizedVector.isNotEmpty() && (rows.isEmpty() || quantizedVector.size == dim)) {
                "Vector dimension must match the index and be positive"
            }
            val existingRow = rows[iconId]
            val row = existingRow ?: rows.size
            val vectorDim = quantizedVector.size
            if (row == ids.size) {
                val maxRows = Int.MAX_VALUE / vectorDim
                val doubledCapacity = minOf(row.toLong() * 2, maxRows.toLong()).toInt()
                val capacity = maxOf(row + 1, doubledCapacity)
                val newData = data.copyOf(Math.multiplyExact(capacity, vectorDim))
                val newIds = ids.copyOf(capacity)
                val newNorms = norms.copyOf(capacity)
                data = newData
                ids = newIds
                norms = newNorms
            }
            dim = vectorDim
            val offset = row * dim
            quantizedVector.copyInto(data, offset)
            norms[row] = VectorQuantizer.norm(data, offset, dim)
            ids[row] = iconId
            rows[iconId] = row
        }
    }

    fun remove(iconId: Long) {
        lock.write {
            val removedRow = rows.remove(iconId) ?: return
            val lastRow = rows.size
            if (removedRow != lastRow) {
                data.copyInto(data, removedRow * dim, lastRow * dim, (lastRow + 1) * dim)
                val movedId = ids[lastRow]
                ids[removedRow] = movedId
                norms[removedRow] = norms[lastRow]
                rows[movedId] = removedRow
            }
            if (rows.isEmpty()) reset()
        }
    }

    fun clear() {
        lock.write { reset() }
    }

    fun search(queryQuantized: ByteArray, topK: Int): List<Pair<Long, Float>> = lock.read {
        if (topK <= 0 || queryQuantized.size != dim || rows.isEmpty()) return@read emptyList()
        val queryNorm = VectorQuantizer.norm(queryQuantized, 0, dim)
        val limit = minOf(topK, rows.size)
        val best = PriorityQueue(limit, bestFirst.reversed())
        for (row in 0 until rows.size) {
            val score = scoreRow(queryQuantized, queryNorm, row)
            if (best.size < limit) {
                best.add(ids[row] to score)
                continue
            }
            val worst = best.element()
            if (score > worst.second || (score == worst.second && ids[row] < worst.first)) {
                best.remove()
                best.add(ids[row] to score)
            }
        }
        best.sortedWith(bestFirst)
    }

    fun scoreAll(queryQuantized: ByteArray): Map<Long, Float> = lock.read {
        if (queryQuantized.size != dim || rows.isEmpty()) return@read emptyMap()
        val queryNorm = VectorQuantizer.norm(queryQuantized, 0, dim)
        buildMap(rows.size) {
            for (row in 0 until rows.size) {
                put(ids[row], scoreRow(queryQuantized, queryNorm, row))
            }
        }
    }

    private fun scoreRow(query: ByteArray, queryNorm: Float, row: Int): Float {
        val rowNorm = norms[row]
        if (queryNorm == 0f || rowNorm == 0f) return 0f
        return (VectorQuantizer.dot(query, data, row * dim, dim) / (queryNorm * rowNorm))
            .coerceIn(-1f, 1f)
    }

    private fun reset() {
        rows.clear()
        dim = 0
        ids = LongArray(0)
        data = ByteArray(0)
        norms = FloatArray(0)
    }
}
