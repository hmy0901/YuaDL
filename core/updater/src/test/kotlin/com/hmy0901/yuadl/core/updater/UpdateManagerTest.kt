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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class UpdateManagerTest {

    @Test
    fun semVerAndMonotonicVersionCodeOrderingIsStrict() {
        val b1 = SemVer.parse("v0.1.0-beta.1")!!
        val b2 = SemVer.parse("v0.1.0-beta.2")!!
        val rc1 = SemVer.parse("v0.1.0-rc.1")!!
        val s010 = SemVer.parse("v0.1.0")!!
        val b011 = SemVer.parse("v0.1.1-beta.1")!!
        val s020 = SemVer.parse("v0.2.0")!!

        assertEquals(10001, b1.toVersionCode())
        assertEquals(10002, b2.toVersionCode())
        assertEquals(10071, rc1.toVersionCode())
        assertEquals(10099, s010.toVersionCode())
        assertEquals(10101, b011.toVersionCode())
        assertEquals(20099, s020.toVersionCode())

        assertTrue(b1 < b2)
        assertTrue(b2 < rc1)
        assertTrue(rc1 < s010)
        assertTrue(s010 < b011)
        assertTrue(b011 < s020)
    }

    @Test
    fun stableChannelDoesNotDowngradeFromNewerBeta() = runBlocking {
        val server = MockWebServer()
        val releasesJson = """
            [
              {
                "tag_name": "v0.1.0-beta.2",
                "name": "Beta 2",
                "body": "Beta changes",
                "draft": false,
                "prerelease": true,
                "assets": [{"id": 1, "name": "YuaDL-v0.1.0-beta.2-arm64-v8a.apk", "size": 1000, "browser_download_url": "https://example/b2.apk"}]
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
            val mgr = UpdateManager(apiBaseUrl = server.url("").toString().trimEnd('/'))
            val res = mgr.checkForUpdate("0.1.0-beta.1", 10001, UpdateChannel.STABLE)
            assertTrue("Expected UpToDate waiting for newer stable, got $res", res is UpdateCheckResult.UpToDate)
            val upToDate = res as UpdateCheckResult.UpToDate
            assertTrue(upToDate.waitingForNewerStable)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun betaChannelFindsNewerBetaAndVerifiesSha256() = runBlocking {
        val apkBytes = "FAKE-APK-BINARY-PAYLOAD-FOR-SHA256-TEST".toByteArray()
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }

        val server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/repos/hmy0901/YuaDL/releases?per_page=20" -> {
                    val auth = request.getHeader("Authorization")
                    if (auth != "Bearer ghp_readonly_test") {
                        MockResponse().setResponseCode(404)
                    } else {
                        val json = """
                            [
                              {
                                "tag_name": "v0.1.0-beta.2",
                                "name": "v0.1.0-beta.2",
                                "body": "Fixes",
                                "draft": false,
                                "prerelease": true,
                                "assets": [
                                  {"id": 10, "name": "YuaDL-v0.1.0-beta.2-arm64-v8a.apk", "size": ${apkBytes.size}, "url": "$base/asset/10", "browser_download_url": "$base/dl/apk"},
                                  {"id": 11, "name": "YuaDL-v0.1.0-beta.2-arm64-v8a.apk.sha256", "size": 100, "url": "$base/asset/11", "browser_download_url": "$base/dl/sha"}
                                ]
                              }
                            ]
                        """.trimIndent()
                        MockResponse().setResponseCode(200).setBody(json)
                    }
                }
                "/asset/10" -> MockResponse().setResponseCode(200).setBody(Buffer().write(apkBytes))
                "/asset/11" -> MockResponse().setResponseCode(200).setBody("$expectedSha  YuaDL-v0.1.0-beta.2-arm64-v8a.apk\n")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val tempDir = Files.createTempDirectory("yuadl_upd_test").toFile()
        try {
            val authProvider = InMemoryUpdateAuthProvider()
            val mgr = UpdateManager(authProvider = authProvider, apiBaseUrl = base)

            // Without PAT on private repo -> PrivateRepoAuthRequired
            val unauth = mgr.checkForUpdate("0.1.0-beta.1", 10001, UpdateChannel.BETA)
            assertTrue(unauth is UpdateCheckResult.PrivateRepoAuthRequired)

            // With user-supplied minimal read-only PAT -> UpdateAvailable + verified SHA-256 download
            authProvider.saveReadOnlyToken("ghp_readonly_test")
            val authRes = mgr.checkForUpdate("0.1.0-beta.1", 10001, UpdateChannel.BETA)
            assertTrue(authRes is UpdateCheckResult.UpdateAvailable)
            val release = (authRes as UpdateCheckResult.UpdateAvailable).release
            assertEquals("v0.1.0-beta.2", release.tagName)

            val outApk = File(tempDir, "update.apk")
            val dlRes = mgr.downloadAndVerifyApk(release, outApk)
            assertTrue("Expected Verified, got $dlRes", dlRes is UpdateDownloadResult.Verified)
            assertEquals(expectedSha, (dlRes as UpdateDownloadResult.Verified).sha256Hex)
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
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
            val mgr = UpdateManager(apiBaseUrl = base)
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
    fun stripsAuthorizationHeaderOnCrossOriginAssetRedirect() = runBlocking {
        val apkBytes = "PRIVATE-RELEASE-REDIRECTED-APK-BYTES".toByteArray()
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }

        val cdnServer = MockWebServer()
        val apiServer = MockWebServer()
        var cdnSawAuthHeader: String? = "UNSET"
        var apiSawAuthHeader: String? = null

        cdnServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                cdnSawAuthHeader = request.getHeader("Authorization")
                return when (request.path) {
                    "/signed-apk" -> MockResponse().setResponseCode(200).setBody(Buffer().write(apkBytes))
                    "/signed-sha" -> MockResponse().setResponseCode(200).setBody("$expectedSha  YuaDL-v0.1.0-beta.2-arm64-v8a.apk\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        cdnServer.start()

        val cdnBase = cdnServer.url("").toString().trimEnd('/')
        apiServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                apiSawAuthHeader = request.getHeader("Authorization")
                return when (request.path) {
                    "/asset/apk" -> MockResponse().setResponseCode(302).addHeader("Location", "$cdnBase/signed-apk")
                    "/asset/sha" -> MockResponse().setResponseCode(302).addHeader("Location", "$cdnBase/signed-sha")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        apiServer.start()

        val tempDir = Files.createTempDirectory("yuadl_upd_redirect").toFile()
        try {
            val apiBase = apiServer.url("").toString().trimEnd('/')
            val authProvider = InMemoryUpdateAuthProvider().apply { saveReadOnlyToken("ghp_secret_never_leak") }
            val mgr = UpdateManager(authProvider = authProvider, apiBaseUrl = apiBase)
            val release = ReleaseUpdateInfo(
                tagName = "v0.1.0-beta.2",
                version = SemVer.parse("v0.1.0-beta.2")!!,
                expectedVersionCode = 10002,
                isPreRelease = true,
                title = "Beta 2",
                changelog = "",
                publishedAt = "",
                htmlUrl = "",
                apkAsset = GitHubReleaseAsset(
                    id = 1,
                    name = "YuaDL-v0.1.0-beta.2-arm64-v8a.apk",
                    size = apkBytes.size.toLong(),
                    url = "$apiBase/asset/apk",
                    browserDownloadUrl = "$cdnBase/unused"
                ),
                sha256Asset = GitHubReleaseAsset(
                    id = 2,
                    name = "YuaDL-v0.1.0-beta.2-arm64-v8a.apk.sha256",
                    size = 100,
                    url = "$apiBase/asset/sha",
                    browserDownloadUrl = "$cdnBase/unused-sha"
                ),
                inlineSha256 = null
            )
            val res = mgr.downloadAndVerifyApk(release, File(tempDir, "beta2.apk"))
            assertTrue("Expected Verified after cross-origin redirect, got $res", res is UpdateDownloadResult.Verified)
            assertEquals("Bearer ghp_secret_never_leak", apiSawAuthHeader)
            assertEquals("Authorization header MUST NOT leak to redirected CDN origin!", null, cdnSawAuthHeader)
        } finally {
            apiServer.shutdown()
            cdnServer.shutdown()
            tempDir.deleteRecursively()
        }
    }
}
