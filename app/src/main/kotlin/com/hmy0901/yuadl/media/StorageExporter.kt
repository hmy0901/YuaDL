package com.hmy0901.yuadl.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.hmy0901.yuadl.settings.AppSettings
import com.hmy0901.yuadl.settings.StorageLocationMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException

data class ExportedMediaLocation(
    val contentUri: String?,
    val filePath: String?,
    val finalFileName: String
)

class StorageExporter(private val context: Context) {

    suspend fun exportVideo(
        sourceFile: File,
        desiredFileName: String,
        settings: AppSettings
    ): ExportedMediaLocation = withContext(Dispatchers.IO) {
        if (settings.storageMode == StorageLocationMode.SAF_CUSTOM && !settings.safTreeUri.isNullOrBlank()) {
            exportToSaf(sourceFile, desiredFileName, Uri.parse(settings.safTreeUri))
        } else {
            exportToMediaStore(sourceFile, desiredFileName)
        }
    }

    suspend fun exportCoverImage(
        imageBytes: ByteArray,
        mimeType: String,
        desiredFileName: String,
        settings: AppSettings
    ): ExportedMediaLocation = withContext(Dispatchers.IO) {
        if (settings.storageMode == StorageLocationMode.SAF_CUSTOM && !settings.safTreeUri.isNullOrBlank()) {
            exportImageBytesToSaf(imageBytes, mimeType, desiredFileName, Uri.parse(settings.safTreeUri))
        } else {
            exportImageBytesToMediaStore(imageBytes, mimeType, desiredFileName)
        }
    }

    private fun exportImageBytesToMediaStore(
        imageBytes: ByteArray,
        mimeType: String,
        desiredFileName: String
    ): ExportedMediaLocation {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_PICTURES}/YuaDL"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, desiredFileName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Failed to create MediaStore image entry for $desiredFileName")
        try {
            resolver.openOutputStream(itemUri)?.use { out ->
                out.write(imageBytes)
                out.flush()
            } ?: throw IOException("Failed to open image output stream for $itemUri")
            val publishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            return ExportedMediaLocation(
                contentUri = itemUri.toString(),
                filePath = "$relativePath/$desiredFileName",
                finalFileName = desiredFileName
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw e
        }
    }

    private fun exportImageBytesToSaf(
        imageBytes: ByteArray,
        mimeType: String,
        desiredFileName: String,
        treeUri: Uri
    ): ExportedMediaLocation {
        val dir = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Cannot access selected SAF directory")
        val baseName = desiredFileName.substringBeforeLast('.')
        val ext = desiredFileName.substringAfterLast('.', "jpg")
        var candidate = desiredFileName
        var counter = 1
        while (dir.findFile(candidate) != null && counter < 999) {
            candidate = "${baseName}_($counter).$ext"
            counter++
        }
        val doc = dir.createFile(mimeType, candidate)
            ?: throw IOException("Failed to create cover image $candidate in SAF directory")
        context.contentResolver.openOutputStream(doc.uri)?.use { out ->
            out.write(imageBytes)
            out.flush()
        } ?: throw IOException("Failed to open SAF output stream for ${doc.uri}")
        return ExportedMediaLocation(
            contentUri = doc.uri.toString(),
            filePath = doc.name ?: candidate,
            finalFileName = doc.name ?: candidate
        )
    }

    private fun exportToMediaStore(sourceFile: File, desiredFileName: String): ExportedMediaLocation {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_MOVIES}/YuaDL"
        val mime = guessMime(desiredFileName)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, desiredFileName)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Failed to create MediaStore entry for $desiredFileName")

        try {
            resolver.openOutputStream(itemUri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 131_072)
                }
                out.flush()
            } ?: throw IOException("Failed to open output stream for MediaStore URI $itemUri")

            val publishValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            return ExportedMediaLocation(
                contentUri = itemUri.toString(),
                filePath = "$relativePath/$desiredFileName",
                finalFileName = desiredFileName
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw e
        }
    }

    private fun exportToSaf(sourceFile: File, desiredFileName: String, treeUri: Uri): ExportedMediaLocation {
        val dir = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Cannot access selected SAF directory; please re-select save folder in Settings.")
        val baseName = desiredFileName.substringBeforeLast('.')
        val ext = desiredFileName.substringAfterLast('.', "mp4")
        var candidate = desiredFileName
        var counter = 1
        while (dir.findFile(candidate) != null && counter < 999) {
            candidate = "${baseName}_($counter).$ext"
            counter++
        }
        val doc = dir.createFile(guessMime(candidate), candidate)
            ?: throw IOException("Failed to create file $candidate in SAF directory")

        context.contentResolver.openOutputStream(doc.uri)?.use { out ->
            FileInputStream(sourceFile).use { input ->
                input.copyTo(out, bufferSize = 131_072)
            }
            out.flush()
        } ?: throw IOException("Failed to open SAF output stream for ${doc.uri}")

        return ExportedMediaLocation(
            contentUri = doc.uri.toString(),
            filePath = doc.name ?: candidate,
            finalFileName = doc.name ?: candidate
        )
    }

    suspend fun deleteExportedMedia(contentUri: String?, filePath: String?): Boolean = withContext(Dispatchers.IO) {
        if (!contentUri.isNullOrBlank()) {
            val uri = Uri.parse(contentUri)
            val deletedByResolver = runCatching { context.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
            if (deletedByResolver) return@withContext true
            val deletedByDoc = runCatching { DocumentFile.fromSingleUri(context, uri)?.delete() == true }.getOrDefault(false)
            if (deletedByDoc) return@withContext true
        }
        if (!filePath.isNullOrBlank()) {
            val f = File(filePath)
            if (f.exists()) return@withContext f.delete()
        }
        false
    }

    private fun guessMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        else -> "video/mp4"
    }
}
