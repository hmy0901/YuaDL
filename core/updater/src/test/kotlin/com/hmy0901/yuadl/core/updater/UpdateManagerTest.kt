package com.hmy0901.yuadl.core.updater

import com.hmy0901.yuadl.core.model.UpdateChannel
import com.hmy0901.yuadl.core.network.InMemoryUpdateAuthProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class UpdateManagerTest {

    @Test
    fun semVerAndMonotonicVersionCodeOrderingIsStrict() {
        val b1 = SemVer.parse("v0.1.0-beta.1")!!
        val b2 = SemVer.parse("v0.1.0-beta.2")!!
        val b3 = SemVer.parse("v0.1.0-beta.3")!!
        val rc1 = SemVer.parse("v0.1.0-rc.1")!!
        val s010 = SemVer.parse("v0.1.0")!!
        val b011 = SemVer.parse("v0.1.1-beta.1")!!
        val s020 = SemVer.parse("v0.2.0")!!

        assertEquals(10001, b1.toVersionCode())
        assertEquals(10002, b2.toVersionCode())
        assertEquals(10003, b3.toVersionCode())
        assertEquals(10071, rc1.toVersionCode())
        assertEquals(10099, s010.toVersionCode())
        assertEquals(10101, b011.toVersionCode())
        assertEquals(20099, s020.toVersionCode())

        assertTrue(b1 < b2)
        assertTrue(b2 < b3)
        assertTrue(b3 < rc1)
        assertTrue(rc1 < s010)
        assertTrue(s010 < b011)
        assertTrue(b011 < s020)
    }

    @Test
    fun publicApiUpdateSucceedsWithoutPatAndPrioritizesBrowserDownloadUrl() = runBlocking {
        val apkBytes = "PUBLIC-RELEASE-BETA3-APK-BYTES".toByteArray()
        val expectedSha = sha256(apkBytes)
        val authHeadersSeen = mutableListOf<String?>()

        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                authHeadersSeen += request.getHeader("Authorization")
                return when (request.path) {
                    "/repos/hmy0901/YuaDL/releases?per_page=20" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("ETag", "\"etag-b3\"")
                        .setBody(releaseJson("v0.1.0-beta.3", true, base, apkBytes.size))
                    "/dl/apk" -> MockResponse().setResponseCode(200).setBody(Buffer().write(apkBytes))
                    "/dl/sha" -> MockResponse().setResponseCode(200).setBody("$expectedSha  YuaDL-v0.1.0-beta.3-arm64-v8a.apk\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val tempDir = Files.createTempDirectory("yuadl_upd_pub").toFile()
        try {
            val mgr = UpdateManager(apiBaseUrl = base, retryDelayMs = 0L)
            val check = mgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA)
            assertTrue("Expected UpdateAvailable, got $check", check is UpdateCheckResult.UpdateAvailable)
            val avail = check as UpdateCheckResult.UpdateAvailable
            assertEquals("v0.1.0-beta.3", avail.release.tagName)
            assertFalse("Public API succeeded; must not report PAT fallback", avail.usedPatFallback)

            val outApk = File(tempDir, "beta3.apk")
            val dl = mgr.downloadAndVerifyApk(avail.release, outApk)
            assertTrue("Expected Verified, got $dl", dl is UpdateDownloadResult.Verified)
            assertEquals(expectedSha, (dl as UpdateDownloadResult.Verified).sha256Hex)
            assertTrue("No Authorization header should be sent for public release", authHeadersSeen.all { it == null })
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun configuredPatIsNotUsedWhenPublicApiAndPublicDownloadSucceed() = runBlocking {
        val apkBytes = "PUBLIC-OK-EVEN-WITH-PAT".toByteArray()
        val expectedSha = sha256(apkBytes)
        val authHeadersSeen = mutableListOf<String?>()

        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                authHeadersSeen += request.getHeader("Authorization")
                return when (request.path) {
                    "/repos/hmy0901/YuaDL/releases?per_page=20" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(releaseJson("v0.1.0-beta.3", true, base, apkBytes.size))
                    "/dl/apk" -> MockResponse().setResponseCode(200).setBody(Buffer().write(apkBytes))
                    "/dl/sha" -> MockResponse().setResponseCode(200).setBody("$expectedSha  YuaDL-v0.1.0-beta.3-arm64-v8a.apk\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val tempDir = Files.createTempDirectory("yuadl_upd_pat_unused").toFile()
        try {
            val authProvider = InMemoryUpdateAuthProvider().apply { saveReadOnlyToken("ghp_should_not_be_sent") }
            val mgr = UpdateManager(authProvider = authProvider, apiBaseUrl = base, retryDelayMs = 0L)

            val check = mgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA)
            assertTrue(check is UpdateCheckResult.UpdateAvailable)
            assertFalse((check as UpdateCheckResult.UpdateAvailable).usedPatFallback)

            val dl = mgr.downloadAndVerifyApk(check.release, File(tempDir, "b3.apk"))
            assertTrue(dl is UpdateDownloadResult.Verified)
            assertTrue("PAT must NEVER be sent when public API & public download succeed!", authHeadersSeen.all { it == null })
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun fallsBackToPatOnlyWhenPublicApiRateLimited() = runBlocking {
        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        val calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls.incrementAndGet()
                val auth = request.getHeader("Authorization")
                return if (auth == null) {
                    MockResponse()
                        .setResponseCode(403)
                        .addHeader("X-RateLimit-Remaining", "0")
                        .addHeader("X-RateLimit-Reset", "1798300000")
                        .setBody("""{"message":"API rate limit exceeded"}""")
                } else if (auth == "Bearer ghp_rate_limit_fallback") {
                    MockResponse().setResponseCode(200).setBody(releaseJson("v0.1.0-beta.3", true, base, 1024))
                } else {
                    MockResponse().setResponseCode(401)
                }
            }
        }
        try {
            // Without PAT -> RateLimited (does not crash)
            val noPatMgr = UpdateManager(apiBaseUrl = base, retryDelayMs = 0L)
            val rateLimited = noPatMgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA)
            assertTrue("Expected RateLimited without PAT, got $rateLimited", rateLimited is UpdateCheckResult.RateLimited)
            assertEquals(1798300000L, (rateLimited as UpdateCheckResult.RateLimited).resetAtEpochSec)

            // With optional PAT -> retries with PAT and succeeds
            val authProvider = InMemoryUpdateAuthProvider().apply { saveReadOnlyToken("ghp_rate_limit_fallback") }
            val patMgr = UpdateManager(authProvider = authProvider, apiBaseUrl = base, retryDelayMs = 0L)
            val res = patMgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA)
            assertTrue("Expected UpdateAvailable via PAT fallback, got $res", res is UpdateCheckResult.UpdateAvailable)
            assertTrue((res as UpdateCheckResult.UpdateAvailable).usedPatFallback)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun retriesTransient5xxWithoutSwitchingToPat() = runBlocking {
        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        val attempts = AtomicInteger(0)
        val sawAuth = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                sawAuth += request.getHeader("Authorization")
                val n = attempts.incrementAndGet()
                return if (n <= 2) {
                    MockResponse().setResponseCode(503).setBody("Service Unavailable")
                } else {
                    MockResponse().setResponseCode(200).setBody(releaseJson("v0.1.0-beta.3", true, base, 512))
                }
            }
        }
        try {
            val authProvider = InMemoryUpdateAuthProvider().apply { saveReadOnlyToken("ghp_must_not_trigger_on_5xx") }
            val mgr = UpdateManager(authProvider = authProvider, apiBaseUrl = base, maxTransientRetries = 2, retryDelayMs = 0L)
            val res = mgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA)
            assertTrue("Expected recovery on 3rd attempt, got $res", res is UpdateCheckResult.UpdateAvailable)
            assertEquals(3, attempts.get())
            assertTrue("Must NEVER switch to PAT on transient 5xx!", sawAuth.all { it == null })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cachesReleasesWithinTtlAndRespectsForceRefresh() = runBlocking {
        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        val hitCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hitCount.incrementAndGet()
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("ETag", "\"v1\"")
                    .setBody(releaseJson("v0.1.0-beta.2", true, base, 512))
            }
        }
        try {
            var fakeNow = 1_000_000L
            val mgr = UpdateManager(
                apiBaseUrl = base,
                cacheTtlMs = 60_000L,
                retryDelayMs = 0L,
                clockMs = { fakeNow }
            )
            val first = mgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA, forceRefresh = false)
            assertTrue(first is UpdateCheckResult.UpToDate)
            assertEquals(1, hitCount.get())

            // Within TTL -> served from cache, 0 new network calls
            fakeNow += 10_000L
            val cached = mgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA, forceRefresh = false)
            assertTrue(cached is UpdateCheckResult.UpToDate && cached.fromCache)
            assertEquals(1, hitCount.get())

            // Manual forceRefresh -> bypasses cache
            val manual = mgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.BETA, forceRefresh = true)
            assertTrue(manual is UpdateCheckResult.UpToDate && !manual.fromCache)
            assertEquals(2, hitCount.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun stableChannelDoesNotDowngradeFromNewerBeta() = runBlocking {
        val server = MockWebServer()
        val releasesJson = """
            [
              {
                "tag_name": "v0.1.0-beta.3",
                "name": "Beta 3",
                "body": "Beta changes",
                "draft": false,
                "prerelease": true,
                "assets": [{"id": 1, "name": "YuaDL-v0.1.0-beta.3-arm64-v8a.apk", "size": 1000, "browser_download_url": "https://example/b3.apk"}]
              },
              {
                "tag_name": "v0.0.9",
                "name": "Stable 0.0.9",
                "body": "Older stable",
                "draft": false,
                "prerelease": false,
                "assets": [{"id": 2, "name": "YuaDL-v0.0.9-arm64-v8a.apk", "size": 1000, "browser_download_url": "https://example/s009.apk"}]
              }
            ]
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(releasesJson))
        server.start()
        try {
            val mgr = UpdateManager(apiBaseUrl = server.url("").toString().trimEnd('/'), retryDelayMs = 0L)
            val res = mgr.checkForUpdate("0.1.0-beta.2", 10002, UpdateChannel.STABLE)
            assertTrue("Expected UpToDate waiting for newer stable, got $res", res is UpdateCheckResult.UpToDate)
            assertTrue((res as UpdateCheckResult.UpToDate).waitingForNewerStable)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsTamperedApkOnSha256Mismatch() = runBlocking {
        val apkBytes = "TAMPERED-APK".toByteArray()
        val wrongSha = "0".repeat(64)
        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/dl/apk" -> MockResponse().setResponseCode(200).setBody(Buffer().write(apkBytes))
                else -> MockResponse().setResponseCode(404)
            }
        }
        val tempDir = Files.createTempDirectory("yuadl_upd_badsha").toFile()
        try {
            val mgr = UpdateManager(apiBaseUrl = base, retryDelayMs = 0L)
            val release = ReleaseUpdateInfo(
                tagName = "v0.2.0",
                version = SemVer(0, 2, 0),
                expectedVersionCode = 20099,
                isPreRelease = false,
                title = "0.2.0",
                changelog = "",
                publishedAt = "",
                htmlUrl = "",
                apkAsset = GitHubReleaseAsset(name = "YuaDL-v0.2.0-arm64-v8a.apk", browserDownloadUrl = "$base/dl/apk"),
                sha256Asset = null,
                inlineSha256 = wrongSha
            )
            val res = mgr.downloadAndVerifyApk(release, File(tempDir, "bad.apk"))
            assertTrue(res is UpdateDownloadResult.ChecksumMismatch)
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun stripsAuthorizationHeaderOnCrossOriginAssetRedirectWhenFallingBackToPat() = runBlocking {
        val apkBytes = "FALLBACK-REDIRECTED-APK-BYTES".toByteArray()
        val expectedSha = sha256(apkBytes)

        val cdnServer = MockWebServer()
        val apiServer = MockWebServer()
        var cdnSawAuthHeader: String? = "UNSET"
        var apiSawAuthHeader: String? = null

        cdnServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                cdnSawAuthHeader = request.getHeader("Authorization")
                return when (request.path) {
                    "/signed-apk" -> MockResponse().setResponseCode(200).setBody(Buffer().write(apkBytes))
                    "/signed-sha" -> MockResponse().setResponseCode(200).setBody("$expectedSha  YuaDL-v0.1.0-beta.3-arm64-v8a.apk\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        cdnServer.start()

        val cdnBase = cdnServer.url("").toString().trimEnd('/')
        apiServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    // Simulate public browser_download_url returning 404 (e.g. private fork) -> triggers PAT API fallback
                    "/public-404-apk", "/public-404-sha" -> MockResponse().setResponseCode(404)
                    "/asset/apk" -> {
                        apiSawAuthHeader = request.getHeader("Authorization")
                        MockResponse().setResponseCode(302).addHeader("Location", "$cdnBase/signed-apk")
                    }
                    "/asset/sha" -> {
                        apiSawAuthHeader = request.getHeader("Authorization")
                        MockResponse().setResponseCode(302).addHeader("Location", "$cdnBase/signed-sha")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        apiServer.start()

        val tempDir = Files.createTempDirectory("yuadl_upd_redirect").toFile()
        try {
            val apiBase = apiServer.url("").toString().trimEnd('/')
            val authProvider = InMemoryUpdateAuthProvider().apply { saveReadOnlyToken("ghp_secret_never_leak") }
            val mgr = UpdateManager(authProvider = authProvider, apiBaseUrl = apiBase, retryDelayMs = 0L)
            val release = ReleaseUpdateInfo(
                tagName = "v0.1.0-beta.3",
                version = SemVer.parse("v0.1.0-beta.3")!!,
                expectedVersionCode = 10003,
                isPreRelease = true,
                title = "Beta 3",
                changelog = "",
                publishedAt = "",
                htmlUrl = "",
                apkAsset = GitHubReleaseAsset(
                    id = 1,
                    name = "YuaDL-v0.1.0-beta.3-arm64-v8a.apk",
                    size = apkBytes.size.toLong(),
                    url = "$apiBase/asset/apk",
                    browserDownloadUrl = "$apiBase/public-404-apk"
                ),
                sha256Asset = GitHubReleaseAsset(
                    id = 2,
                    name = "YuaDL-v0.1.0-beta.3-arm64-v8a.apk.sha256",
                    size = 100,
                    url = "$apiBase/asset/sha",
                    browserDownloadUrl = "$apiBase/public-404-sha"
                ),
                inlineSha256 = null
            )
            val res = mgr.downloadAndVerifyApk(release, File(tempDir, "beta3.apk"))
            assertTrue("Expected Verified after cross-origin redirect, got $res", res is UpdateDownloadResult.Verified)
            assertEquals("Bearer ghp_secret_never_leak", apiSawAuthHeader)
            assertNull("Authorization header MUST NOT leak to redirected CDN origin!", cdnSawAuthHeader)
        } finally {
            apiServer.shutdown()
            cdnServer.shutdown()
            tempDir.deleteRecursively()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun releaseJson(tag: String, prerelease: Boolean, base: String, apkSize: Int): String = """
        [
          {
            "tag_name": "$tag",
            "name": "$tag",
            "body": "Release notes",
            "draft": false,
            "prerelease": $prerelease,
            "assets": [
              {"id": 10, "name": "YuaDL-$tag-arm64-v8a.apk", "size": $apkSize, "url": "$base/asset/10", "browser_download_url": "$base/dl/apk"},
              {"id": 11, "name": "YuaDL-$tag-arm64-v8a.apk.sha256", "size": 100, "url": "$base/asset/11", "browser_download_url": "$base/dl/sha"}
            ]
          }
        ]
    """.trimIndent()
}
