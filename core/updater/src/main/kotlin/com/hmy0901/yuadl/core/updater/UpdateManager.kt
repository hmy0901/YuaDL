package com.hmy0901.yuadl.core.updater

import com.hmy0901.yuadl.core.model.UpdateChannel
import com.hmy0901.yuadl.core.network.InMemoryUpdateAuthProvider
import com.hmy0901.yuadl.core.network.UpdateAuthProvider
import com.hmy0901.yuadl.core.network.YuaHttpClientFactory
import kotlinx.coroutines.Dispatchers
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
    data class UpdateAvailable(val release: ReleaseUpdateInfo) : UpdateCheckResult()
    data class UpToDate(
        val currentVersion: String,
        val latestInChannel: String?,
        val waitingForNewerStable: Boolean = false
    ) : UpdateCheckResult()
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
 * GitHub Releases update manager supporting:
 * - Stable (formal releases only) & Beta (stable + prereleases) channels
 * - Strict SemVer + monotonic versionCode comparison (never downgrades when switching Beta -> Stable)
 * - Private repository access via user-supplied minimal read-only PAT (stored encrypted; NEVER hardcoded)
 * - Explicit cross-host redirect handling that NEVER forwards Authorization headers to redirected asset CDN hosts
 * - Streaming APK download with progress callback and mandatory SHA-256 verification
 */
class UpdateManager(
    private val owner: String = "hmy0901",
    private val repo: String = "YuaDL",
    private val httpClient: OkHttpClient = YuaHttpClientFactory.createDefaultClient(),
    private val authProvider: UpdateAuthProvider = InMemoryUpdateAuthProvider(),
    private val apiBaseUrl: String = "https://api.github.com",
    private val noRedirectClient: OkHttpClient = YuaHttpClientFactory.createNoRedirectClient(httpClient)
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val apiOrigin = apiBaseUrl.toHttpUrlOrNull()

    suspend fun checkForUpdate(
        currentVersionName: String,
        currentVersionCode: Int,
        channel: UpdateChannel
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val currentVer = SemVer.parse(currentVersionName)
            ?: return@withContext UpdateCheckResult.Error("Invalid current version name: $currentVersionName")

        val token = authProvider.getReadOnlyToken()
        val url = "$apiBaseUrl/repos/$owner/$repo/releases?per_page=20"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "YuaDL/$currentVersionName")
            .get()
        if (!token.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
        }

        val releases = try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                when (resp.code) {
                    401, 403, 404 -> {
                        val hint = if (token.isNullOrBlank()) {
                            "PRIVATE_REPO_NO_TOKEN:${resp.code}"
                        } else {
                            "PRIVATE_REPO_INVALID_TOKEN:${resp.code}"
                        }
                        return@withContext UpdateCheckResult.PrivateRepoAuthRequired(hint)
                    }
                    !in 200..299 -> {
                        return@withContext UpdateCheckResult.Error("GitHub Releases API returned HTTP ${resp.code}")
                    }
                    else -> {
                        val body = resp.body?.string().orEmpty()
                        json.decodeFromString<List<GitHubRelease>>(body)
                    }
                }
            }
        } catch (e: IOException) {
            return@withContext UpdateCheckResult.Error("Network error checking updates: ${e.message}", e)
        } catch (e: Exception) {
            return@withContext UpdateCheckResult.Error("Failed to parse GitHub Releases payload: ${e.message}", e)
        }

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
            ?: return@withContext UpdateCheckResult.UpToDate(
                currentVersion = currentVersionName,
                latestInChannel = null,
                waitingForNewerStable = channel == UpdateChannel.STABLE && currentVer.isPreRelease
            )

        val isStrictlyNewer = latest.version > currentVer && latest.expectedVersionCode > currentVersionCode
        if (isStrictlyNewer) {
            UpdateCheckResult.UpdateAvailable(latest)
        } else {
            val waitingForStable = channel == UpdateChannel.STABLE && (currentVer > latest.version || currentVersionCode > latest.expectedVersionCode)
            UpdateCheckResult.UpToDate(
                currentVersion = currentVersionName,
                latestInChannel = latest.tagName,
                waitingForNewerStable = waitingForStable
            )
        }
    }

    suspend fun downloadAndVerifyApk(
        release: ReleaseUpdateInfo,
        targetApkFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): UpdateDownloadResult = withContext(Dispatchers.IO) {
        val token = authProvider.getReadOnlyToken()

        // 1. Resolve expected SHA-256 first (mandatory integrity check!)
        val expectedSha = release.inlineSha256 ?: release.sha256Asset?.let { asset ->
            fetchSha256FromAsset(asset, release.apkAsset.name, token)
        }
        if (expectedSha.isNullOrBlank()) {
            return@withContext UpdateDownloadResult.ChecksumUnavailable(
                "Release ${release.tagName} does not provide a verifiable SHA-256 checksum."
            )
        }

        // 2. Download APK (use GitHub API asset endpoint with Accept: application/octet-stream when authenticated for private repos)
        targetApkFile.parentFile?.mkdirs()
        val tempFile = File(targetApkFile.parentFile, "${targetApkFile.name}.download")
        val downloadUrl = if (!token.isNullOrBlank() && release.apkAsset.url.isNotBlank()) {
            release.apkAsset.url
        } else {
            release.apkAsset.browserDownloadUrl
        }
        val useApiAuth = !token.isNullOrBlank() && downloadUrl == release.apkAsset.url

        try {
            executeAssetRequestSafely(
                url = downloadUrl,
                token = if (useApiAuth) token else null,
                acceptOctetStream = useApiAuth
            ).use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext UpdateDownloadResult.Failed("APK download failed with HTTP ${resp.code}")
                }
                val body = resp.body ?: return@withContext UpdateDownloadResult.Failed("Empty APK response body")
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

    private fun fetchSha256FromAsset(
        asset: GitHubReleaseAsset,
        apkName: String,
        token: String?
    ): String? {
        val url = if (!token.isNullOrBlank() && asset.url.isNotBlank()) asset.url else asset.browserDownloadUrl
        if (url.isBlank()) return null
        val useApiAuth = !token.isNullOrBlank() && url == asset.url
        return runCatching {
            executeAssetRequestSafely(
                url = url,
                token = if (useApiAuth) token else null,
                acceptOctetStream = useApiAuth
            ).use { resp ->
                if (!resp.isSuccessful) return null
                extractSha256FromText(resp.body?.string().orEmpty(), apkName)
            }
        }.getOrNull()
    }

    /**
     * Executes a GitHub release asset request using a no-redirect client on the authenticated hop,
     * explicitly stripping `Authorization` before following any cross-origin redirect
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
