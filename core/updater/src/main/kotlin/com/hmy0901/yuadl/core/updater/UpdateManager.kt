package com.hmy0901.yuadl.core.updater

import com.hmy0901.yuadl.core.model.UpdateChannel
import com.hmy0901.yuadl.core.network.InMemoryUpdateAuthProvider
import com.hmy0901.yuadl.core.network.UpdateAuthProvider
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

@Serializable
data class GitHubReleaseAsset(
    val id: Long = 0,
    val name: String,
    val size: Long = 0,
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val url: String = "",
    @SerialName("content_type") val contentType: String = ""
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val name: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GitHubReleaseAsset> = emptyList()
)

data class ReleaseUpdateInfo(
    val tagName: String,
    val version: SemVer,
    val expectedVersionCode: Int,
    val isPreRelease: Boolean,
    val title: String,
    val changelog: String,
    val publishedAt: String,
    val htmlUrl: String,
    val apkAsset: GitHubReleaseAsset,
    val sha256Asset: GitHubReleaseAsset?,
    val inlineSha256: String?
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseUpdateInfo, val usedPatFallback: Boolean = false) : UpdateCheckResult()
    data class UpToDate(
        val currentVersion: String,
        val latestInChannel: String?,
        val waitingForNewerStable: Boolean = false,
        val fromCache: Boolean = false
    ) : UpdateCheckResult()
    data class RateLimited(val resetAtEpochSec: Long? = null) : UpdateCheckResult()
    data class PrivateRepoAuthRequired(val message: String) : UpdateCheckResult()
    data class Error(val message: String, val cause: Throwable? = null) : UpdateCheckResult()
}

sealed class UpdateDownloadResult {
    data class Verified(val apkFile: File, val sha256Hex: String) : UpdateDownloadResult()
    data class ChecksumMismatch(val expected: String, val actual: String) : UpdateDownloadResult()
    data class ChecksumUnavailable(val message: String) : UpdateDownloadResult()
    data class Failed(val message: String, val cause: Throwable? = null) : UpdateDownloadResult()
}

/**
 * GitHub Releases update manager (Public-first):
 * - Defaults to unauthenticated Public GitHub Releases API (no PAT required).
 * - Never sends PAT when Public API succeeds; falls back to user-configured optional PAT ONLY on
 *   HTTP 401/403/404/429 (permission or rate-limit responses).
 * - Retries transient network errors and GitHub 5xx responses cleanly without unconditionally
 *   switching to PAT.
 * - Supports in-memory TTL caching and ETag (`If-None-Match` / HTTP 304) to avoid unnecessary requests.
 * - Prioritizes public `browser_download_url` for APK & `.sha256` downloads; when PAT fallback is
 *   needed on `api.github.com` asset endpoints, explicitly strips `Authorization` across cross-origin redirects.
 * - Enforces Stable/Beta channels, strict SemVer + monotonic versionCode anti-downgrade, and mandatory SHA-256.
 */
class UpdateManager(
    private val owner: String = "hmy0901",
    private val repo: String = "YuaDL",
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDefaultClient(),
    private val authProvider: UpdateAuthProvider = InMemoryUpdateAuthProvider(),
    private val apiBaseUrl: String = "https://api.github.com",
    private val noRedirectClient: OkHttpClient = YuaHttpClientFactory.createNoRedirectClient(httpClient),
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val maxTransientRetries: Int = 2,
    private val retryDelayMs: Long = 800L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val apiOrigin = apiBaseUrl.toHttpUrlOrNull()

    @Volatile
    private var cachedReleases: List<GitHubRelease>? = null

    @Volatile
    private var cachedEtag: String? = null

    @Volatile
    private var lastFetchEpochMs: Long = 0L

    fun clearCache() {
        cachedReleases = null
        cachedEtag = null
        lastFetchEpochMs = 0L
    }

    suspend fun checkForUpdate(
        currentVersionName: String,
        currentVersionCode: Int,
        channel: UpdateChannel,
        forceRefresh: Boolean = false
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val currentVer = SemVer.parse(currentVersionName)
            ?: return@withContext UpdateCheckResult.Error("Invalid current version name: $currentVersionName")

        // Serve fresh in-memory cache when auto-checking within TTL
        val now = clockMs()
        val cached = cachedReleases
        if (!forceRefresh && cached != null && (now - lastFetchEpochMs) in 0 until cacheTtlMs) {
            return@withContext evaluateReleases(
                releases = cached,
                currentVersionName = currentVersionName,
                currentVer = currentVer,
                currentVersionCode = currentVersionCode,
                channel = channel,
                fromCache = true,
                usedPatFallback = false
            )
        }

        val url = "$apiBaseUrl/repos/$owner/$repo/releases?per_page=20"
        val userAgent = "YuaDL/$currentVersionName"

        // 1. Always try PUBLIC unauthenticated API first (NEVER send PAT unless rate-limited or auth-gated)
        val publicOutcome = fetchReleasesWithTransientRetries(
            url = url,
            userAgent = userAgent,
            token = null,
            etag = if (forceRefresh) null else cachedEtag
        )

        var usedPatFallback = false
        val finalOutcome = when (publicOutcome) {
            is ReleasesFetchOutcome.Success,
            is ReleasesFetchOutcome.NotModified,
            is ReleasesFetchOutcome.TransientFailure -> publicOutcome

            is ReleasesFetchOutcome.AuthOrRateLimit -> {
                val optionalPat = authProvider.getReadOnlyToken()?.takeIf { it.isNotBlank() }
                if (optionalPat != null) {
                    usedPatFallback = true
                    fetchReleasesWithTransientRetries(
                        url = url,
                        userAgent = userAgent,
                        token = optionalPat,
                        etag = if (forceRefresh) null else cachedEtag
                    )
                } else {
                    publicOutcome
                }
            }
        }

        when (finalOutcome) {
            is ReleasesFetchOutcome.Success -> {
                cachedReleases = finalOutcome.releases
                cachedEtag = finalOutcome.etag
                lastFetchEpochMs = clockMs()
                evaluateReleases(
                    releases = finalOutcome.releases,
                    currentVersionName = currentVersionName,
                    currentVer = currentVer,
                    currentVersionCode = currentVersionCode,
                    channel = channel,
                    fromCache = false,
                    usedPatFallback = usedPatFallback
                )
            }
            is ReleasesFetchOutcome.NotModified -> {
                lastFetchEpochMs = clockMs()
                val existing = cachedReleases.orEmpty()
                evaluateReleases(
                    releases = existing,
                    currentVersionName = currentVersionName,
                    currentVer = currentVer,
                    currentVersionCode = currentVersionCode,
                    channel = channel,
                    fromCache = true,
                    usedPatFallback = usedPatFallback
                )
            }
            is ReleasesFetchOutcome.AuthOrRateLimit -> {
                if (finalOutcome.isRateLimit) {
                    UpdateCheckResult.RateLimited(finalOutcome.resetEpochSec)
                } else {
                    val code = finalOutcome.httpCode
                    val hint = if (usedPatFallback) "PRIVATE_REPO_INVALID_TOKEN:$code" else "PRIVATE_REPO_NO_TOKEN:$code"
                    UpdateCheckResult.PrivateRepoAuthRequired(hint)
                }
            }
            is ReleasesFetchOutcome.TransientFailure -> {
                UpdateCheckResult.Error(finalOutcome.message, finalOutcome.cause)
            }
        }
    }

    private sealed class ReleasesFetchOutcome {
        data class Success(val releases: List<GitHubRelease>, val etag: String?) : ReleasesFetchOutcome()
        data object NotModified : ReleasesFetchOutcome()
        data class AuthOrRateLimit(
            val httpCode: Int,
            val isRateLimit: Boolean,
            val resetEpochSec: Long?
        ) : ReleasesFetchOutcome()
        data class TransientFailure(val message: String, val cause: Throwable? = null) : ReleasesFetchOutcome()
    }

    private suspend fun fetchReleasesWithTransientRetries(
        url: String,
        userAgent: String,
        token: String?,
        etag: String?
    ): ReleasesFetchOutcome {
        var attempt = 0
        var lastError: ReleasesFetchOutcome.TransientFailure? = null
        while (attempt <= maxTransientRetries) {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", userAgent)
                .get()
            if (!etag.isNullOrBlank()) {
                reqBuilder.header("If-None-Match", etag)
            }
            if (!token.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }

            try {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    when {
                        resp.code == 304 && cachedReleases != null -> return ReleasesFetchOutcome.NotModified
                        resp.code in 200..299 -> {
                            val body = resp.body?.string().orEmpty()
                            val parsed = runCatching { json.decodeFromString<List<GitHubRelease>>(body) }
                                .getOrElse { e ->
                                    return ReleasesFetchOutcome.TransientFailure("Failed to parse GitHub Releases payload: ${e.message}", e)
                                }
                            return ReleasesFetchOutcome.Success(parsed, resp.header("ETag"))
                        }
                        resp.code == 401 || resp.code == 403 || resp.code == 404 || resp.code == 429 -> {
                            val remaining = resp.header("X-RateLimit-Remaining")
                            val resetSec = resp.header("X-RateLimit-Reset")?.toLongOrNull()
                            val isRateLimit = resp.code == 429 ||
                                remaining == "0" ||
                                (resp.code == 403 && resp.body?.string().orEmpty().contains("rate limit", ignoreCase = true))
                            return ReleasesFetchOutcome.AuthOrRateLimit(resp.code, isRateLimit, resetSec)
                        }
                        resp.code in 500..599 -> {
                            lastError = ReleasesFetchOutcome.TransientFailure("GitHub Releases API returned HTTP ${resp.code}")
                        }
                        else -> {
                            return ReleasesFetchOutcome.TransientFailure("GitHub Releases API returned HTTP ${resp.code}")
                        }
                    }
                }
            } catch (e: IOException) {
                lastError = ReleasesFetchOutcome.TransientFailure("Network error checking updates: ${e.message}", e)
            }

            attempt++
            if (attempt <= maxTransientRetries && retryDelayMs > 0L) {
                delay(retryDelayMs * attempt)
            }
        }
        return lastError ?: ReleasesFetchOutcome.TransientFailure("Failed to reach GitHub Releases API")
    }

    private fun evaluateReleases(
        releases: List<GitHubRelease>,
        currentVersionName: String,
        currentVer: SemVer,
        currentVersionCode: Int,
        channel: UpdateChannel,
        fromCache: Boolean,
        usedPatFallback: Boolean
    ): UpdateCheckResult {
        val candidates = releases
            .filter { !it.draft }
            .filter { release ->
                when (channel) {
                    UpdateChannel.STABLE -> !release.prerelease && SemVer.parse(release.tagName)?.isPreRelease == false
                    UpdateChannel.BETA -> true
                }
            }
            .mapNotNull { rel ->
                val ver = SemVer.parse(rel.tagName) ?: return@mapNotNull null
                val apk = selectArm64ApkAsset(rel.assets) ?: return@mapNotNull null
                val shaAsset = rel.assets.firstOrNull { asset ->
                    asset.name.endsWith(".sha256", ignoreCase = true) ||
                        asset.name.equals("SHA256SUMS", ignoreCase = true) ||
                        asset.name.equals("SHA256SUMS.txt", ignoreCase = true)
                }
                val inlineSha = extractSha256FromText(rel.body, apk.name)
                ReleaseUpdateInfo(
                    tagName = rel.tagName,
                    version = ver,
                    expectedVersionCode = ver.toVersionCode(),
                    isPreRelease = rel.prerelease || ver.isPreRelease,
                    title = rel.name.ifBlank { rel.tagName },
                    changelog = rel.body,
                    publishedAt = rel.publishedAt,
                    htmlUrl = rel.htmlUrl,
                    apkAsset = apk,
                    sha256Asset = shaAsset,
                    inlineSha256 = inlineSha
                )
            }
            .sortedWith(compareByDescending<ReleaseUpdateInfo> { it.version }.thenByDescending { it.expectedVersionCode })

        val latest = candidates.firstOrNull()
            ?: return UpdateCheckResult.UpToDate(
                currentVersion = currentVersionName,
                latestInChannel = null,
                waitingForNewerStable = channel == UpdateChannel.STABLE && currentVer.isPreRelease,
                fromCache = fromCache
            )

        val isStrictlyNewer = latest.version > currentVer && latest.expectedVersionCode > currentVersionCode
        return if (isStrictlyNewer) {
            UpdateCheckResult.UpdateAvailable(latest, usedPatFallback = usedPatFallback)
        } else {
            val waitingForStable = channel == UpdateChannel.STABLE &&
                (currentVer > latest.version || currentVersionCode > latest.expectedVersionCode)
            UpdateCheckResult.UpToDate(
                currentVersion = currentVersionName,
                latestInChannel = latest.tagName,
                waitingForNewerStable = waitingForStable,
                fromCache = fromCache
            )
        }
    }

    suspend fun downloadAndVerifyApk(
        release: ReleaseUpdateInfo,
        targetApkFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        val optionalPat = authProvider.getReadOnlyToken()?.takeIf { it.isNotBlank() }

        // 1. Resolve expected SHA-256 first (mandatory integrity check; public asset first!)
        val expectedSha = release.inlineSha256 ?: release.sha256Asset?.let { asset ->
            fetchSha256FromAsset(asset, release.apkAsset.name, optionalPat)
        }
        if (expectedSha.isNullOrBlank()) {
            return@withContext UpdateDownloadResult.ChecksumUnavailable(
                "Release ${release.tagName} does not provide a verifiable SHA-256 checksum."
            )
        }

        // 2. Download APK prioritizing public `browserDownloadUrl` without PAT;
        //    fall back to authenticated API asset URL ONLY on HTTP 401/403/404/429 if PAT is configured.
        targetApkFile.parentFile?.mkdirs()
        val tempFile = File(targetApkFile.parentFile, "${targetApkFile.name}.download")

        try {
            val resp = openAssetResponsePublicFirst(release.apkAsset, optionalPat)
            resp.use { r ->
                if (!r.isSuccessful) {
                    return@withContext UpdateDownloadResult.Failed("APK download failed with HTTP ${r.code}")
                }
                val body = r.body ?: return@withContext UpdateDownloadResult.Failed("Empty APK response body")
                val total = body.contentLength().takeIf { it > 0 } ?: release.apkAsset.size
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(65_536)
                var downloaded = 0L

                FileOutputStream(tempFile).use { fos ->
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n == -1) break
                            fos.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            downloaded += n
                            onProgress(downloaded, total)
                        }
                    }
                    fos.flush()
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    tempFile.delete()
                    return@withContext UpdateDownloadResult.ChecksumMismatch(
                        expected = expectedSha.lowercase(),
                        actual = actualSha.lowercase()
                    )
                }

                if (targetApkFile.exists()) targetApkFile.delete()
                if (!tempFile.renameTo(targetApkFile)) {
                    tempFile.copyTo(targetApkFile, overwrite = true)
                    tempFile.delete()
                }
                UpdateDownloadResult.Verified(targetApkFile, actualSha.lowercase())
            }
        } catch (e: Exception) {
            tempFile.delete()
            UpdateDownloadResult.Failed("Failed to download update APK: ${e.message}", e)
        }
    }

    private suspend fun fetchSha256FromAsset(
        asset: GitHubReleaseAsset,
        apkName: String,
        optionalPat: String?
    ): String? {
        return runCatching {
            openAssetResponsePublicFirst(asset, optionalPat).use { resp ->
                if (!resp.isSuccessful) return null
                extractSha256FromText(resp.body?.string().orEmpty(), apkName)
            }
        }.getOrNull()
    }

    /**
     * Tries public `browserDownloadUrl` first without PAT (retrying transient 5xx / IO errors cleanly).
     * Falls back to authenticated GitHub API `asset.url` ONLY on HTTP 401/403/404/429 when an optional
     * PAT is configured — and never forwards `Authorization` across redirected hosts.
     */
    private suspend fun openAssetResponsePublicFirst(
        asset: GitHubReleaseAsset,
        optionalPat: String?
    ): Response {
        val publicUrl = asset.browserDownloadUrl.takeIf { it.isNotBlank() }
        if (publicUrl != null) {
            val publicResp = executeAssetWithTransientRetries(
                url = publicUrl,
                token = null,
                acceptOctetStream = false
            )
            if (publicResp.isSuccessful) return publicResp
            val code = publicResp.code
            val canFallbackToPat = (code == 401 || code == 403 || code == 404 || code == 429) &&
                !optionalPat.isNullOrBlank() &&
                asset.url.isNotBlank()
            if (!canFallbackToPat) return publicResp
            publicResp.close()
        }

        if (!optionalPat.isNullOrBlank() && asset.url.isNotBlank()) {
            return executeAssetWithTransientRetries(
                url = asset.url,
                token = optionalPat,
                acceptOctetStream = true
            )
        }

        val fallbackUrl = asset.url.takeIf { it.isNotBlank() }
            ?: throw IOException("Release asset ${asset.name} has no downloadable URL")
        return executeAssetWithTransientRetries(
            url = fallbackUrl,
            token = null,
            acceptOctetStream = true
        )
    }

    private suspend fun executeAssetWithTransientRetries(
        url: String,
        token: String?,
        acceptOctetStream: Boolean
    ): Response {
        var attempt = 0
        var lastException: IOException? = null
        while (attempt <= maxTransientRetries) {
            try {
                val resp = executeAssetRequestSafely(url, token, acceptOctetStream)
                if (resp.code in 500..599 && attempt < maxTransientRetries) {
                    resp.close()
                    attempt++
                    if (retryDelayMs > 0L) delay(retryDelayMs * attempt)
                    continue
                }
                return resp
            } catch (e: IOException) {
                lastException = e
                attempt++
                if (attempt <= maxTransientRetries && retryDelayMs > 0L) {
                    delay(retryDelayMs * attempt)
                }
            }
        }
        throw lastException ?: IOException("Failed to download asset from $url")
    }

    /**
     * Executes a GitHub release asset request using a no-redirect client, explicitly stripping
     * `Authorization` before following any cross-origin redirect
     * (e.g., `api.github.com` -> `release-assets.githubusercontent.com`).
     */
    internal fun executeAssetRequestSafely(
        url: String,
        token: String?,
        acceptOctetStream: Boolean,
        maxRedirects: Int = 5
    ): Response {
        var currentUrl = url
        var hop = 0
        while (hop <= maxRedirects) {
            val parsedUrl = currentUrl.toHttpUrlOrNull()
                ?: throw IOException("Invalid asset download URL: $currentUrl")
            val isSameApiOrigin = apiOrigin != null &&
                parsedUrl.scheme == apiOrigin.scheme &&
                parsedUrl.host.equals(apiOrigin.host, ignoreCase = true) &&
                parsedUrl.port == apiOrigin.port

            val reqBuilder = Request.Builder()
                .url(parsedUrl)
                .header("User-Agent", "YuaDL-Updater")
                .get()
            if (!token.isNullOrBlank() && isSameApiOrigin) {
                reqBuilder.header("Authorization", "Bearer $token")
                if (acceptOctetStream) {
                    reqBuilder.header("Accept", "application/octet-stream")
                }
            }

            val resp = noRedirectClient.newCall(reqBuilder.build()).execute()
            if (resp.code in listOf(301, 302, 303, 307, 308)) {
                val location = resp.header("Location")
                resp.close()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect HTTP ${resp.code} missing Location header")
                }
                val resolved = parsedUrl.resolve(location)
                    ?: throw IOException("Invalid redirect Location: $location")
                currentUrl = resolved.toString()
                hop++
                continue
            }
            return resp
        }
        throw IOException("Too many redirects ($maxRedirects) downloading GitHub release asset")
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours
        private val shaHexRegex = Regex("""\b([0-9a-fA-F]{64})\b""")

        fun selectArm64ApkAsset(assets: List<GitHubReleaseAsset>): GitHubReleaseAsset? {
            val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
            return apks.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
                ?: apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
                ?: apks.firstOrNull()
        }

        fun extractSha256FromText(text: String, apkFileName: String? = null): String? {
            if (text.isBlank()) return null
            if (!apkFileName.isNullOrBlank()) {
                text.lineSequence().forEach { line ->
                    if (line.contains(apkFileName, ignoreCase = true)) {
                        shaHexRegex.find(line)?.groupValues?.getOrNull(1)?.let { return it.lowercase() }
                    }
                }
            }
            return shaHexRegex.find(text)?.groupValues?.getOrNull(1)?.lowercase()
        }

        fun computeFileSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65_536)
            FileInputStream(file).use { fis ->
                while (true) {
                    val n = fis.read(buffer)
                    if (n == -1) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
