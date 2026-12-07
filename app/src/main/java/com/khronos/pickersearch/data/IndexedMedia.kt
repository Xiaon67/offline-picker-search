package com.khronos.pickersearch.data

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore

data class IndexedMedia(
    val mediaId: Long,
    val dateModified: Long,
    val dateTaken: Long,
    val displayName: String,
    val bucketName: String,
    val ocrText: String,
    val labels: String,
    val indexedAt: Long
) {
    val contentUri: Uri
        get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId)

    val labelList: List<String>
        get() = labels.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}

data class IndexStats(
    val indexedCount: Int = 0,
    val withTextCount: Int = 0,
    val withLabelsCount: Int = 0,
    val lastIndexedAt: Long = 0L
)

enum class SearchFilter(val label: String) {
    ALL("All"),
    TEXT("Text (OCR)"),
    LABELS("Objects & Scenes")
}
