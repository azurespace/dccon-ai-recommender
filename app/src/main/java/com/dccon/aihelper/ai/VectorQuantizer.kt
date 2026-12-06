package com.dccon.aihelper.ai

import kotlin.math.roundToInt
import kotlin.math.sqrt

object VectorQuantizer {
    fun quantizeL2Normalized(vector: FloatArray): ByteArray {
        var squaredNorm = 0.0
        for (value in vector) {
            squaredNorm += value.toDouble() * value
        }
        val norm = sqrt(squaredNorm)
        if (norm == 0.0) return ByteArray(vector.size)
        return ByteArray(vector.size) { index ->
            val normalized = (vector[index] / norm).toFloat()
            (normalized * 127f).roundToInt().coerceIn(-127, 127).toByte()
        }
    }

    fun cosineSimilarityQuantized(
        a: ByteArray,
        b: ByteArray,
        bOffset: Int = 0,
        dim: Int = a.size,
    ): Float {
        require(dim in 0..a.size && bOffset >= 0 && bOffset <= b.size - dim)
        val normA = norm(a, 0, dim)
        val normB = norm(b, bOffset, dim)
        if (normA == 0f || normB == 0f) return 0f
        return (dot(a, b, bOffset, dim) / (normA * normB)).coerceIn(-1f, 1f)
    }

    internal fun norm(vector: ByteArray, offset: Int, dim: Int): Float {
        var squaredNorm = 0L
        for (index in offset until offset + dim) {
            val value = vector[index].toInt()
            squaredNorm += value * value
        }
        return sqrt(squaredNorm.toDouble()).toFloat()
    }

    internal fun dot(a: ByteArray, b: ByteArray, bOffset: Int, dim: Int): Long {
        var dot = 0L
        for (index in 0 until dim) {
            dot += a[index].toInt() * b[bOffset + index].toInt()
        }
        return dot
    }
}
