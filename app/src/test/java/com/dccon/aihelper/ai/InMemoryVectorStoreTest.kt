package com.dccon.aihelper.ai

import com.dccon.aihelper.data.DcConEmbeddingEntity
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InMemoryVectorStoreTest {
    @Test
    fun quantizationRetainsCosineOn768DimensionalVectors() {
        val random = Random(508)
        repeat(16) {
            val a = FloatArray(DIM) { random.nextFloat() * 2f - 1f }
            val b = FloatArray(DIM) { a[it] * 0.5f + random.nextFloat() * 2f - 1f }
            val expected = cosine(a, b)
            val actual = VectorQuantizer.cosineSimilarityQuantized(
                VectorQuantizer.quantizeL2Normalized(a),
                VectorQuantizer.quantizeL2Normalized(b),
            )
            assertEquals(expected, actual, 0.01f)
        }
    }

    @Test
    fun quantizationHandlesZeroNormAndCosineHonorsSlice() {
        assertArrayEquals(ByteArray(DIM), VectorQuantizer.quantizeL2Normalized(FloatArray(DIM)))
        assertArrayEquals(byteArrayOf(-127, 0), VectorQuantizer.quantizeL2Normalized(floatArrayOf(-2f, 0f)))
        val flat = byteArrayOf(16, 0, -5, 0, 0, 0)
        assertEquals(-1f, VectorQuantizer.cosineSimilarityQuantized(byteArrayOf(5, 0), flat, 2, 2), 0f)
        assertEquals(0f, VectorQuantizer.cosineSimilarityQuantized(byteArrayOf(5, 0), flat, 4, 2), 0f)
    }

    @Test
    fun loadAndSearch1200VectorsMatchesReferenceRanking() {
        val random = Random(41)
        val entries = List(1_200) { row ->
            val floats = FloatArray(DIM) { random.nextFloat() * 2f - 1f }
            DcConEmbeddingEntity(row.toLong(), VectorQuantizer.quantizeL2Normalized(floats), DIM)
        }
        val store = InMemoryVectorStore()
        store.loadAll(entries)
        assertEquals(1_200, store.size)
        assertEquals(DIM, store.dimension)

        val query = entries[618].vectorBlob
        val queryFloats = FloatArray(DIM) { query[it].toFloat() }
        val expected = entries.map { entry ->
            entry.iconId to cosine(queryFloats, FloatArray(DIM) { entry.vectorBlob[it].toFloat() })
        }.sortedWith(compareByDescending<Pair<Long, Float>> { it.second }.thenBy { it.first })

        repeat(5) { store.search(query, 20) }
        val startedAt = System.nanoTime()
        val actual = store.search(query, 20)
        val elapsedNanos = System.nanoTime() - startedAt
        assertEquals(expected.take(20).map { it.first }, actual.map { it.first })
        assertEquals(expected.map { it.first }, store.search(query, entries.size).map { it.first })
        assertTrue("Top-20 search took ${elapsedNanos / 1_000_000.0} ms", elapsedNanos < 50_000_000L)

        val scores = store.scoreAll(query)
        assertEquals(entries.size, scores.size)
        for ((id, score) in expected) {
            assertEquals(score, scores.getValue(id), 1e-6f)
        }

        store.upsert(1_200, query)
        store.remove(618)
        assertEquals(1_200, store.size)
        assertEquals(listOf(1_200L) + expected.drop(1).take(19).map { it.first }, store.search(query, 20).map { it.first })
        assertEquals(scores - 618L + (1_200L to scores.getValue(618)), store.scoreAll(query))
    }

    @Test
    fun mutationsKeepScoresAndRowsInSync() {
        val store = InMemoryVectorStore()
        val first = byteArrayOf(127, 0)
        store.upsert(7, first)
        first.fill(0)
        store.upsert(8, byteArrayOf(0, 127))
        store.upsert(9, byteArrayOf(-127, 0))
        val query = byteArrayOf(127, 0)
        assertEquals(listOf(7L, 8L, 9L), store.search(query, 3).map { it.first })

        store.remove(7)
        store.upsert(9, byteArrayOf(127, 0))
        assertEquals(2, store.size)
        assertEquals(listOf(9L to 1f, 8L to 0f), store.search(query, 3))
        assertEquals(mapOf(9L to 1f, 8L to 0f), store.scoreAll(query))
        assertTrue(store.search(byteArrayOf(127), 3).isEmpty())
        assertTrue(store.search(query, 0).isEmpty())

        store.clear()
        assertEquals(0, store.dimension)
        assertTrue(store.scoreAll(query).isEmpty())
        store.upsert(7, byteArrayOf(127))
        assertEquals(1, store.dimension)
    }

    @Test
    fun loadUsesNewestDimensionOnTieAndSkipsMalformedRows() {
        val store = InMemoryVectorStore()
        store.loadAll(
            listOf(
                DcConEmbeddingEntity(1, byteArrayOf(10, 10), 2, updatedAt = 1),
                DcConEmbeddingEntity(2, byteArrayOf(10, 10), 2, updatedAt = 2),
                DcConEmbeddingEntity(3, byteArrayOf(10), 1, updatedAt = 1),
                DcConEmbeddingEntity(3, byteArrayOf(127), 1, updatedAt = 3),
                DcConEmbeddingEntity(4, byteArrayOf(0), 1, updatedAt = 2),
                DcConEmbeddingEntity(5, byteArrayOf(10), 2, updatedAt = 4),
            ),
        )
        assertEquals(1, store.dimension)
        assertEquals(listOf(3L to 1f, 4L to 0f), store.search(byteArrayOf(127), 5))
        store.remove(3)
        store.remove(4)
        assertEquals(0, store.size)
        assertEquals(0, store.dimension)
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0
        var squareA = 0.0
        var squareB = 0.0
        for (index in a.indices) {
            dot += a[index].toDouble() * b[index]
            squareA += a[index].toDouble() * a[index]
            squareB += b[index].toDouble() * b[index]
        }
        return (dot / sqrt(squareA * squareB)).toFloat()
    }

    private companion object {
        const val DIM = 768
    }
}
