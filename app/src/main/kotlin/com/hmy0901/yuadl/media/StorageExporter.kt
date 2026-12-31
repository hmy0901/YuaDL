package com.hmy0901.yuadl.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.hmy0901.yuadl.core.media.ImageHeaderParser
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
        val mime = guessMime(desiredFileName)
        if (settings.storageMode == StorageLocationMode.SAF_CUSTOM && !settings.safTreeUri.isNullOrBlank()) {
            exportFileToSaf(sourceFile, mime, desiredFileName, Uri.parse(settings.safTreeUri))
        } else {
            exportFileToMediaStore(
                sourceFile = sourceFile,
                desiredFileName = desiredFileName,
                mimeType = mime,
                collectionUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                relativePath = "${Environment.DIRECTORY_MOVIES}/YuaDL"
            )
        }
    }

    suspend fun exportImageFile(
        sourceFile: File,
        mimeType: String,
        desiredFileName: String,
        settings: AppSettings
    ): ExportedMediaLocation = withContext(Dispatchers.IO) {
        if (settings.storageMode == StorageLocationMode.SAF_CUSTOM && !settings.safTreeUri.isNullOrBlank()) {
            exportFileToSaf(sourceFile, mimeType, desiredFileName, Uri.parse(settings.safTreeUri))
        } else {
            exportFileToMediaStore(
                sourceFile = sourceFile,
                desiredFileName = desiredFileName,
                mimeType = mimeType,
                collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                relativePath = "${Environment.DIRECTORY_PICTURES}/YuaDL"
            )
        }
    }

    suspend fun exportAudioFile(
        sourceFile: File,
        mimeType: String,
        desiredFileName: String,
        settings: AppSettings
    ): ExportedMediaLocation = withContext(Dispatchers.IO) {
        if (settings.storageMode == StorageLocationMode.SAF_CUSTOM && !settings.safTreeUri.isNullOrBlank()) {
            exportFileToSaf(sourceFile, mimeType, desiredFileName, Uri.parse(settings.safTreeUri))
        } else {
            exportFileToMediaStore(
                sourceFile = sourceFile,
                desiredFileName = desiredFileName,
                mimeType = mimeType,
                collectionUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                relativePath = "${Environment.DIRECTORY_MUSIC}/YuaDL"
            )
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
        val uniqueDesired = uniqueMediaStoreName(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, relativePath, desiredFileName)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, uniqueDesired)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Failed to create MediaStore image entry for $uniqueDesired")
        try {
            resolver.openOutputStream(itemUri)?.use { out ->
                out.write(imageBytes)
                out.flush()
            } ?: throw IOException("Failed to open image output stream for $itemUri")
            val publishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            val actualName = queryMediaStoreDisplayName(itemUri) ?: uniqueDesired
            return ExportedMediaLocation(
                contentUri = itemUri.toString(),
                filePath = "$relativePath/$actualName",
                finalFileName = actualName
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
        val candidate = uniqueSafName(dir, desiredFileName)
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

    private fun exportFileToMediaStore(
        sourceFile: File,
        desiredFileName: String,
        mimeType: String,
        collectionUri: Uri,
        relativePath: String
    ): ExportedMediaLocation {
        val resolver = context.contentResolver
        val uniqueDesired = uniqueMediaStoreName(collectionUri, relativePath, desiredFileName)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueDesired)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(collectionUri, values)
            ?: throw IOException("Failed to create MediaStore entry for $uniqueDesired")

        try {
            resolver.openOutputStream(itemUri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 131_072)
                }
                out.flush()
            } ?: throw IOException("Failed to open output stream for MediaStore URI $itemUri")

            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            val actualName = queryMediaStoreDisplayName(itemUri) ?: uniqueDesired
            return ExportedMediaLocation(
                contentUri = itemUri.toString(),
                filePath = "$relativePath/$actualName",
                finalFileName = actualName
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw e
        }
    }

    private fun uniqueMediaStoreName(collectionUri: Uri, relativePath: String, desiredFileName: String): String {
        val dotIdx = desiredFileName.lastIndexOf('.')
        val baseName = if (dotIdx > 0) desiredFileName.substring(0, dotIdx) else desiredFileName
        val ext = if (dotIdx > 0) desiredFileName.substring(dotIdx + 1) else "bin"
        val relWithSlash = if (relativePath.endsWith("/")) relativePath else "$relativePath/"
        var candidate = desiredFileName
        var counter = 1
        while (counter < 999 && mediaStoreEntryExists(collectionUri, relWithSlash, candidate)) {
            candidate = "${baseName}_($counter).$ext"
            counter++
        }
        return candidate
    }

    private fun mediaStoreEntryExists(collectionUri: Uri, relativePathWithSlash: String, displayName: String): Boolean {
        return runCatching {
            context.contentResolver.query(
                collectionUri,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND (${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?)",
                arrayOf(displayName, relativePathWithSlash, relativePathWithSlash.trimEnd('/')),
                null
            )?.use { cursor -> cursor.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    private fun queryMediaStoreDisplayName(itemUri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                itemUri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }

    private fun exportFileToSaf(
        sourceFile: File,
        mimeType: String,
        desiredFileName: String,
        treeUri: Uri
    ): ExportedMediaLocation {
        val dir = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Cannot access selected SAF directory; please re-select save folder in Settings.")
        val candidate = uniqueSafName(dir, desiredFileName)
        val doc = dir.createFile(mimeType, candidate)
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

    private fun uniqueSafName(dir: DocumentFile, desiredFileName: String): String {
        val baseName = desiredFileName.substringBeforeLast('.')
        val ext = desiredFileName.substringAfterLast('.', "bin")
        var candidate = desiredFileName
        var counter = 1
        while (dir.findFile(candidate) != null && counter < 999) {
            candidate = "${baseName}_($counter).$ext"
            counter++
        }
        return candidate
    }

    suspend fun existsExportedMedia(contentUri: String?, filePath: String?): Boolean = withContext(Dispatchers.IO) {
        if (!contentUri.isNullOrBlank()) {
            val uri = Uri.parse(contentUri)
            val openOk = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (openOk) return@withContext true
            val docExists = runCatching { DocumentFile.fromSingleUri(context, uri)?.exists() == true }.getOrDefault(false)
            if (docExists) return@withContext true
        }
        if (!filePath.isNullOrBlank()) {
            val f = File(filePath)
            if (f.exists() && f.length() > 0L) return@withContext true
        }
        false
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

    private fun guessMime(fileName: String): String =
        ImageHeaderParser.mimeForExtension(fileName.substringAfterLast('.', "mp4"))
}
