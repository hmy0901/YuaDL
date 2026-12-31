package com.hmy0901.yuadl.core.downloader

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID

@Serializable
data class CachedAssetMetadata(
    val assetKey: String,
    val kind: String,
    val extension: String,
    val sizeBytes: Long,
    val sha256: String,
    val etag: String? = null,
    val lastModified: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val format: String? = null,
    val durationMs: Long? = null,
    val verifiedAtEpochMs: Long,
    val lastAccessedEpochMs: Long
)

data class CachedAssetEntry(
    val file: File,
    val metadata: CachedAssetMetadata
)

data class CacheStats(
    val entryCount: Int,
    val totalBytes: Long
)

/**
 * Shared verified asset cache spanning single-file downloads, batch photo/live-photo downloads,
 * previews, local slideshow synthesis, and retries.
 *
 * Guarantees:
 * - Only completely downloaded and integrity-verified assets are admitted via atomic temp-file rename.
 * - Never exposes `.part` or unverified temporary files.
 * - Strictly scoped inside [cacheDir]; never touches user-exported MediaStore/SAF media.
 * - Enforces bounded TTL ([maxAgeMs], default 7 days) and total LRU byte cap ([maxCacheBytes], default 1.5 GiB).
 */
class VerifiedAssetCache(
    val cacheDir: File,
    private val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        cacheDir.mkdirs()
    }

    fun lookup(assetKey: String, verifySha256: Boolean = false): CachedAssetEntry? {
        val safeKey = sanitizeKey(assetKey)
        val dataFile = dataFileFor(safeKey)
        val metaFile = metaFileFor(safeKey)
        if (!dataFile.exists() || !metaFile.exists()) {
            // Clean up any half-deleted orphan
            if (dataFile.exists() && !metaFile.exists()) dataFile.delete()
            if (metaFile.exists() && !dataFile.exists()) metaFile.delete()
            return null
        }

        val meta = runCatching {
            json.decodeFromString<CachedAssetMetadata>(metaFile.readText())
        }.getOrNull() ?: run {
            evictKey(safeKey)
            return null
        }

        val now = nowEpochMs()
        if (meta.verifiedAtEpochMs <= 0L || (now - meta.verifiedAtEpochMs) > maxAgeMs) {
            evictKey(safeKey)
            return null
        }

        val actualLen = dataFile.length()
        if (actualLen <= 0L || actualLen != meta.sizeBytes) {
            evictKey(safeKey)
            return null
        }

        if (verifySha256 && meta.sha256.isNotBlank()) {
            val actualHash = runCatching { computeSha256(dataFile) }.getOrNull()
            if (!actualHash.equals(meta.sha256, ignoreCase = true)) {
                evictKey(safeKey)
                return null
            }
        }

        val updatedMeta = meta.copy(lastAccessedEpochMs = now)
        runCatching {
            dataFile.setLastModified(now)
            writeMetaAtomic(metaFile, updatedMeta)
        }
        return CachedAssetEntry(file = dataFile, metadata = updatedMeta)
    }

    fun putVerified(
        assetKey: String,
        verifiedSourceFile: File,
        kind: String,
        extension: String,
        sha256: String? = null,
        etag: String? = null,
        lastModified: String? = null,
        width: Int? = null,
        height: Int? = null,
        format: String? = null,
        durationMs: Long? = null
    ): CachedAssetEntry? {
        if (!verifiedSourceFile.exists() || !verifiedSourceFile.isFile || verifiedSourceFile.length() <= 0L) {
            return null
        }
        cacheDir.mkdirs()
        val safeKey = sanitizeKey(assetKey)
        val targetData = dataFileFor(safeKey)
        val targetMeta = metaFileFor(safeKey)
        val tempData = File(cacheDir, "$safeKey.${UUID.randomUUID()}.tmp")

        return try {
            verifiedSourceFile.copyTo(tempData, overwrite = true)
            val finalSize = tempData.length()
            if (finalSize <= 0L) {
                tempData.delete()
                return null
            }
            val computedHash = sha256?.takeIf { it.isNotBlank() } ?: computeSha256(tempData)
            val now = nowEpochMs()
            val meta = CachedAssetMetadata(
                assetKey = safeKey,
                kind = kind,
                extension = extension.lowercase().trimStart('.'),
                sizeBytes = finalSize,
                sha256 = computedHash,
                etag = etag,
                lastModified = lastModified,
                width = width,
                height = height,
                format = format,
                durationMs = durationMs,
                verifiedAtEpochMs = now,
                lastAccessedEpochMs = now
            )

            if (targetData.exists()) targetData.delete()
            if (!tempData.renameTo(targetData)) {
                tempData.copyTo(targetData, overwrite = true)
                tempData.delete()
            }
            writeMetaAtomic(targetMeta, meta)
            evictExpiredAndEnforceCap()
            CachedAssetEntry(file = targetData, metadata = meta)
        } catch (_: Exception) {
            tempData.delete()
            null
        }
    }

    fun copyToDestination(entry: CachedAssetEntry, destinationFile: File): Boolean {
        if (!entry.file.exists() || entry.file.length() != entry.metadata.sizeBytes) return false
        destinationFile.parentFile?.mkdirs()
        val tmp = File(destinationFile.parentFile, "${destinationFile.name}.cachecopy.tmp")
        return try {
            entry.file.copyTo(tmp, overwrite = true)
            if (destinationFile.exists()) destinationFile.delete()
            if (!tmp.renameTo(destinationFile)) {
                tmp.copyTo(destinationFile, overwrite = true)
                tmp.delete()
            }
            destinationFile.exists() && destinationFile.length() == entry.metadata.sizeBytes
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    fun evictKey(assetKey: String) {
        val safeKey = sanitizeKey(assetKey)
        dataFileFor(safeKey).delete()
        metaFileFor(safeKey).delete()
    }

    fun evictExpiredAndEnforceCap(): Int {
        if (!cacheDir.exists()) return 0
        val now = nowEpochMs()
        var evicted = 0

        // Remove any stale .tmp files older than 1 hour
        cacheDir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".tmp") && (now - f.lastModified()) > 3_600_000L) {
                if (f.delete()) evicted++
            }
        }

        val validEntries = mutableListOf<Pair<String, CachedAssetMetadata>>()
        val metaFiles = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(META_SUFFIX) }.orEmpty()
        for (mf in metaFiles) {
            val key = mf.name.removeSuffix(META_SUFFIX)
            val df = dataFileFor(key)
            val meta = runCatching { json.decodeFromString<CachedAssetMetadata>(mf.readText()) }.getOrNull()
            if (meta == null || !df.exists() || df.length() != meta.sizeBytes || (now - meta.verifiedAtEpochMs) > maxAgeMs) {
                df.delete()
                mf.delete()
                evicted++
            } else {
                validEntries += key to meta
            }
        }

        // Remove orphan .bin files without metadata
        cacheDir.listFiles { f -> f.isFile && f.name.endsWith(DATA_SUFFIX) }.orEmpty().forEach { df ->
            val key = df.name.removeSuffix(DATA_SUFFIX)
            if (!metaFileFor(key).exists()) {
                if (df.delete()) evicted++
            }
        }

        var totalBytes = validEntries.sumOf { it.second.sizeBytes }
        if (totalBytes > maxCacheBytes) {
            val byOldest = validEntries.sortedBy { it.second.lastAccessedEpochMs }
            for ((key, meta) in byOldest) {
                if (totalBytes <= maxCacheBytes) break
                evictKey(key)
                totalBytes -= meta.sizeBytes
                evicted++
            }
        }
        return evicted
    }

    fun stats(): CacheStats {
        if (!cacheDir.exists()) return CacheStats(0, 0L)
        val dataFiles = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(DATA_SUFFIX) }.orEmpty()
        return CacheStats(
            entryCount = dataFiles.size,
            totalBytes = dataFiles.sumOf { it.length() }
        )
    }

    fun clearAll() {
        cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun dataFileFor(safeKey: String): File = File(cacheDir, "$safeKey$DATA_SUFFIX")
    private fun metaFileFor(safeKey: String): File = File(cacheDir, "$safeKey$META_SUFFIX")

    private fun writeMetaAtomic(metaFile: File, meta: CachedAssetMetadata) {
        val tmp = File(cacheDir, "${metaFile.name}.${UUID.randomUUID()}.tmp")
        try {
            tmp.writeText(json.encodeToString(meta))
            if (metaFile.exists()) metaFile.delete()
            if (!tmp.renameTo(metaFile)) {
                tmp.copyTo(metaFile, overwrite = true)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun sanitizeKey(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(96).ifBlank { "asset" }

    companion object {
        const val DEFAULT_MAX_CACHE_BYTES: Long = 1_536L * 1024L * 1024L // 1.5 GiB
        const val DEFAULT_MAX_AGE_MS: Long = 7L * 24L * 3600L * 1000L // 7 days
        private const val DATA_SUFFIX = ".bin"
        private const val META_SUFFIX = ".meta.json"

        fun buildAssetKey(
            platform: String,
            itemId: String,
            slotIndex: Int,
            kind: String,
            variantId: String = "default"
        ): String {
            val raw = "${platform.lowercase()}|$itemId|$slotIndex|${kind.lowercase()}|$variantId"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(40)
        }

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(65_536)
            FileInputStream(file).use { fis ->
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
