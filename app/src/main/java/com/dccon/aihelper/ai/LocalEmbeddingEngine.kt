package com.dccon.aihelper.ai

import android.content.Context
import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.EmbeddingModelStatus
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.InputData
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

interface TextVectorEncoder : AutoCloseable {
    val dimension: Int
    suspend fun encode(text: String, image: ByteArray? = null): FloatArray?
}

private class GemmaEncoder(context: Context, modelFile: File) : TextVectorEncoder {
    private val engine = EmbeddingEngine(EmbeddingEngineConfig(
        modelPath = modelFile.absolutePath, visionBackend = Backend.CPU(), cacheDir = context.cacheDir.absolutePath
    )).apply { initialize() }
    override val dimension = 768
    override suspend fun encode(text: String, image: ByteArray?) = withContext(Dispatchers.Default) {
        engine.computeEmbedding(buildList {
            if (image != null) add(InputData.Image(image))
            add(InputData.Text(text))
        }).embedding
    }
    override fun close() = engine.close()
}

class LocalEmbeddingEngine(
    context: Context,
    private val httpClient: OkHttpClient = OkHttpClient(),
    encoderFactory: ((File) -> TextVectorEncoder)? = null,
) : AutoCloseable {
    private val appContext = context.applicationContext ?: context
    private val images = AndroidContactSheetRenderer(appContext, httpClient)
    private val modelFile = File(appContext.filesDir, "models/embeddinggemma-2-text-vision-440m.litertlm")
    private val createEncoder = encoderFactory ?: { file -> GemmaEncoder(appContext, file) }
    private val initializationMutex = Mutex()
    private val lifecycleLock = Any()
    private var closed = false

    @Volatile
    private var encoder: TextVectorEncoder? = null

    private val mutableStatus = MutableStateFlow(
        EmbeddingModelStatus(isDownloaded = modelFile.isFile),
    )
    val status: StateFlow<EmbeddingModelStatus> = mutableStatus.asStateFlow()

    fun updateIndexedCount(count: Int) {
        mutableStatus.update { it.copy(indexedVectorCount = count) }
    }

    suspend fun initializeIfModelExists(): Boolean = initialize(downloadIfNeeded = false)

    suspend fun downloadAndInitializeModel(): Boolean = initialize(downloadIfNeeded = true)

    suspend fun embedItem(item: DcConItem): Pair<ByteArray, Int>? {
        val image = withContext(Dispatchers.IO) {
            item.imageUri?.let(images::decodeImage)?.let { bitmap ->
                try {
                    ByteArrayOutputStream().use { output ->
                        if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) output.toByteArray() else null
                    }
                } finally { bitmap.recycle() }
            }
        }
        val vector = encode("title: ${item.title} (${item.packName}) | text: ${item.buildEmbeddingText()}", image)
            ?: return null
        return vector to vector.size
    }

    suspend fun embedQuery(query: String): ByteArray? = withContext(Dispatchers.Default) {
        encode("task: search result | query: ${query.trim()}")
    }

    private suspend fun encode(text: String, image: ByteArray? = null): ByteArray? {
        val active = encoder ?: return null
        val vector = active.encode(text, image) ?: return null
        if (vector.isEmpty() || vector.size != active.dimension || vector.any { !it.isFinite() }) return null
        return VectorQuantizer.quantizeL2Normalized(vector)
    }

    private suspend fun initialize(downloadIfNeeded: Boolean): Boolean = withContext(Dispatchers.IO) {
        initializationMutex.withLock {
            if (synchronized(lifecycleLock) { closed }) return@withLock false
            if (encoder != null) return@withLock true

            try {
                if (modelFile.isFile) {
                    try {
                        return@withLock publishEncoder(createEncoder(modelFile))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (!downloadIfNeeded) throw error
                    }
                }
                if (!downloadIfNeeded) {
                    mutableStatus.update { it.copy(isDownloaded = false, downloadProgressPercent = 0) }
                    return@withLock false
                }
                downloadModel()
                ensureActive()
                publishEncoder(createEncoder(modelFile))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reportInitializationError(error)
                false
            } catch (error: LinkageError) {
                reportInitializationError(error)
                false
            } finally {
                mutableStatus.update { it.copy(isDownloading = false, isDownloaded = modelFile.isFile) }
            }
        }
    }

    private fun publishEncoder(newEncoder: TextVectorEncoder): Boolean = synchronized(lifecycleLock) {
        if (closed) {
            newEncoder.close()
            return@synchronized false
        }
        encoder = newEncoder
        mutableStatus.update {
            it.copy(isDownloaded = true, isReady = true, downloadProgressPercent = 100, errorMessage = null)
        }
        true
    }

    private fun reportInitializationError(error: Throwable) {
        mutableStatus.update { it.copy(errorMessage = error.message ?: "Unable to initialize EmbeddingGemma") }
    }

    private suspend fun downloadModel() = coroutineScope {
        val directory = checkNotNull(modelFile.parentFile)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create the embedding model directory")
        }
        val partFile = File(directory, "${modelFile.name}.part")
        val call = httpClient.newCall(Request.Builder().url(MODEL_DOWNLOAD_URL).build())
        mutableStatus.update {
            it.copy(isDownloading = true, downloadProgressPercent = 0, errorMessage = null)
        }
        val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("Model download failed (HTTP ${response.code})")
                val body = response.body ?: throw IOException("Model download returned an empty body")
                val expectedBytes = body.contentLength()
                var downloadedBytes = 0L
                body.byteStream().use { input ->
                    partFile.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            downloadedBytes += count
                            if (expectedBytes > 0) {
                                val progress = (downloadedBytes * 100 / expectedBytes).coerceAtMost(99).toInt()
                                mutableStatus.update { it.copy(downloadProgressPercent = progress) }
                            }
                        }
                    }
                }
                if (downloadedBytes != MODEL_BYTES || (expectedBytes >= 0 && downloadedBytes != expectedBytes)) {
                    throw IOException("Embedding model download is incomplete")
                }
            }
            ensureActive()
            Files.move(
                partFile.toPath(),
                modelFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            mutableStatus.update { it.copy(isDownloaded = true, downloadProgressPercent = 100) }
        } catch (error: IOException) {
            ensureActive()
            throw error
        } finally {
            cancelCall.cancel()
            partFile.delete()
        }
    }

    override fun close() {
        val active = synchronized(lifecycleLock) {
            closed = true
            val current = encoder
            encoder = null
            mutableStatus.update { it.copy(isReady = false) }
            current
        }
        active?.close()
    }

    companion object {
        const val MODEL_DOWNLOAD_URL =
            "https://huggingface.co/litert-community/embeddinggemma-2-text-vision-440m-litert-lm/resolve/538e6574db281b4fe17993a3212f10c73bd678c6/embeddinggemma-2-text-vision-440m.litertlm"
        private const val MODEL_BYTES = 387_710_976L
    }
}
