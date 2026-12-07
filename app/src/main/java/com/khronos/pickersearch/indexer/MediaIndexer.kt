package com.khronos.pickersearch.indexer

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.khronos.pickersearch.data.IndexStats
import com.khronos.pickersearch.data.IndexedMedia
import com.khronos.pickersearch.data.SearchDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

data class IndexingUiState(
    val isRunning: Boolean = false,
    val processed: Int = 0,
    val totalToProcess: Int = 0,
    val totalDeviceImages: Int = 0,
    val itemsPerSecond: Float = 0f,
    val currentFileName: String = "",
    val lastError: String? = null,
    val stats: IndexStats = IndexStats()
) {
    val progressFraction: Float
        get() = if (totalToProcess > 0) (processed.toFloat() / totalToProcess).coerceIn(0f, 1f) else 0f

    val estimatedSecondsRemaining: Long?
        get() {
            val remaining = totalToProcess - processed
            if (!isRunning || remaining <= 0 || itemsPerSecond < 0.2f) return null
            return (remaining / itemsPerSecond).toLong()
        }
}

object IndexingStateHolder {
    private val _state = MutableStateFlow(IndexingUiState())
    val state: StateFlow<IndexingUiState> = _state.asStateFlow()

    fun refreshStats(db: SearchDatabase) {
        val stats = db.getStats()
        _state.update { it.copy(stats = stats) }
    }

    fun update(transform: (IndexingUiState) -> IndexingUiState) {
        _state.update(transform)
    }
}

class MediaIndexer(
    private val context: Context,
    private val database: SearchDatabase
) {
    private data class DeviceImage(
        val id: Long,
        val dateModified: Long,
        val dateTaken: Long,
        val displayName: String,
        val bucketName: String,
        val orientation: Int
    )

    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val imageLabeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.55f)
            .build()
    )

    suspend fun indexAll(
        forceReindex: Boolean = false,
        onProgress: suspend (processed: Int, total: Int, currentName: String) -> Unit
    ): Int {
        val deviceImages = withContext(Dispatchers.IO) { scanDeviceImages() }
        val existingDates = withContext(Dispatchers.IO) {
            if (forceReindex) emptyMap() else database.getIndexedDates()
        }

        val existingIds = deviceImages.map { it.id }.toHashSet()
        val removedIds = existingDates.keys.filter { it !in existingIds }
        if (removedIds.isNotEmpty()) {
            withContext(Dispatchers.IO) { database.deleteByIds(removedIds) }
        }

        val pending = if (forceReindex) {
            deviceImages
        } else {
            deviceImages.filter { img -> existingDates[img.id] != img.dateModified }
        }

        IndexingStateHolder.update {
            it.copy(
                isRunning = true,
                processed = 0,
                totalToProcess = pending.size,
                totalDeviceImages = deviceImages.size,
                itemsPerSecond = 0f,
                currentFileName = "",
                lastError = null,
                stats = database.getStats()
            )
        }

        if (pending.isEmpty()) {
            IndexingStateHolder.update {
                it.copy(isRunning = false, stats = database.getStats())
            }
            return 0
        }

        val startMs = SystemClock.elapsedRealtime()
        val nextIdx = AtomicInteger(0)
        val processedCount = AtomicInteger(0)
        val batchLock = Any()
        val batch = ArrayList<IndexedMedia>(BATCH_SIZE)

        suspend fun flushBatch(forceStats: Boolean) {
            val toWrite: List<IndexedMedia> = synchronized(batchLock) {
                if (batch.isEmpty()) return
                val copy = ArrayList(batch)
                batch.clear()
                copy
            }
            withContext(Dispatchers.IO) {
                database.upsertBatch(toWrite)
            }
            if (forceStats) {
                val stats = withContext(Dispatchers.IO) { database.getStats() }
                IndexingStateHolder.update { it.copy(stats = stats) }
            }
        }

        try {
            coroutineScope {
                val workerCount = WORKER_CONCURRENCY.coerceAtMost(pending.size)
                repeat(workerCount) {
                    launch(Dispatchers.Default) {
                        while (true) {
                            val idx = nextIdx.getAndIncrement()
                            if (idx >= pending.size) break

                            val img = pending[idx]
                            val record = processSingleImage(img)

                            var shouldFlush = false
                            synchronized(batchLock) {
                                if (record != null) {
                                    batch.add(record)
                                }
                                if (batch.size >= BATCH_SIZE) {
                                    shouldFlush = true
                                }
                            }
                            if (shouldFlush) {
                                flushBatch(forceStats = true)
                            }

                            val done = processedCount.incrementAndGet()
                            if (done % 5 == 0 || done == pending.size) {
                                val elapsedSec = ((SystemClock.elapsedRealtime() - startMs) / 1000f).coerceAtLeast(0.1f)
                                val rate = done / elapsedSec
                                IndexingStateHolder.update {
                                    it.copy(
                                        processed = done,
                                        itemsPerSecond = rate,
                                        currentFileName = img.displayName
                                    )
                                }
                                onProgress(done, pending.size, img.displayName)
                            }
                        }
                    }
                }
            }

            flushBatch(forceStats = true)
            val finalStats = withContext(Dispatchers.IO) { database.getStats() }
            val totalDone = processedCount.get()
            IndexingStateHolder.update {
                it.copy(
                    isRunning = false,
                    processed = totalDone,
                    currentFileName = "",
                    stats = finalStats
                )
            }
            return totalDone
        } catch (ce: CancellationException) {
            val remaining = synchronized(batchLock) {
                val copy = ArrayList(batch)
                batch.clear()
                copy
            }
            if (remaining.isNotEmpty()) {
                database.upsertBatch(remaining)
            }
            IndexingStateHolder.update {
                it.copy(isRunning = false, stats = database.getStats())
            }
            throw ce
        } catch (t: Throwable) {
            val remaining = synchronized(batchLock) {
                val copy = ArrayList(batch)
                batch.clear()
                copy
            }
            if (remaining.isNotEmpty()) {
                database.upsertBatch(remaining)
            }
            Log.e(TAG, "Indexing failed", t)
            IndexingStateHolder.update {
                it.copy(
                    isRunning = false,
                    lastError = t.message ?: "Indexing failed",
                    stats = database.getStats()
                )
            }
            throw t
        }
    }

    fun close() {
        textRecognizer.close()
        imageLabeler.close()
    }

    private fun scanDeviceImages(): List<DeviceImage> {
        val list = ArrayList<DeviceImage>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.ORIENTATION
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            sortOrder
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val modIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val takenIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val bucketIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            val orientIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.ORIENTATION)
            while (c.moveToNext()) {
                list.add(
                    DeviceImage(
                        id = c.getLong(idIdx),
                        dateModified = c.getLong(modIdx),
                        dateTaken = c.getLong(takenIdx),
                        displayName = c.getString(nameIdx) ?: "",
                        bucketName = c.getString(bucketIdx) ?: "",
                        orientation = c.getInt(orientIdx)
                    )
                )
            }
        }
        return list
    }

    private suspend fun processSingleImage(img: DeviceImage): IndexedMedia? {
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, img.id)
        val decoded = withContext(Dispatchers.IO) { loadFastBitmap(uri, img.orientation) }
            ?: return IndexedMedia(
                mediaId = img.id,
                dateModified = img.dateModified,
                dateTaken = img.dateTaken,
                displayName = img.displayName,
                bucketName = img.bucketName,
                ocrText = "",
                labels = "",
                indexedAt = System.currentTimeMillis()
            )

        val (bitmap, rotation) = decoded
        return try {
            val inputImage = InputImage.fromBitmap(bitmap, rotation)
            val (ocrText, labelsText) = coroutineScope {
                val ocrDeferred = async {
                    try {
                        textRecognizer.process(inputImage).await().text
                            .replace(Regex("\\s+"), " ")
                            .trim()
                    } catch (e: Exception) {
                        Log.w(TAG, "OCR failed for ${img.id}", e)
                        ""
                    }
                }
                val labelsDeferred = async {
                    try {
                        imageLabeler.process(inputImage).await()
                            .sortedByDescending { it.confidence }
                            .take(10)
                            .joinToString(", ") { it.text }
                    } catch (e: Exception) {
                        Log.w(TAG, "Labeling failed for ${img.id}", e)
                        ""
                    }
                }
                ocrDeferred.await() to labelsDeferred.await()
            }

            IndexedMedia(
                mediaId = img.id,
                dateModified = img.dateModified,
                dateTaken = img.dateTaken,
                displayName = img.displayName,
                bucketName = img.bucketName,
                ocrText = ocrText,
                labels = labelsText,
                indexedAt = System.currentTimeMillis()
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun loadFastBitmap(uri: Uri, orientation: Int): Pair<Bitmap, Int>? {
        // Fast path: MediaStore.loadThumbnail uses ImageDecoder hardware subsampling and returns upright pixels.
        try {
            val thumb = context.contentResolver.loadThumbnail(
                uri,
                Size(MAX_DIMENSION, MAX_DIMENSION),
                null
            )
            if (maxOf(thumb.width, thumb.height) >= MIN_OCR_DIMENSION) {
                return thumb to 0
            }
            thumb.recycle()
        } catch (_: Exception) {
            // Fall through to stream decode
        }

        val fallback = decodeScaledBitmap(uri, MAX_DIMENSION) ?: return null
        return fallback to orientation
    }

    private fun decodeScaledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            val w = boundsOpts.outWidth
            val h = boundsOpts.outHeight
            if (w <= 0 || h <= 0) return null

            var sampleSize = 1
            val longEdge = maxOf(w, h)
            while (longEdge / (sampleSize * 2) >= maxDim) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decode $uri", e)
            null
        }
    }

    companion object {
        private const val TAG = "MediaIndexer"
        private const val MAX_DIMENSION = 960
        private const val MIN_OCR_DIMENSION = 480
        private const val BATCH_SIZE = 50
        private const val WORKER_CONCURRENCY = 4
    }
}
