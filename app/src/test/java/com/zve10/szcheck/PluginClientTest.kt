package com.zve10.szcheck

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

class PluginClientTest {
    @get:Rule val folder = TemporaryFolder()
    private val cache by lazy { PluginCache(folder.newFolder("plugins")) }
    private val binary = ByteArray(88).also { a ->
        byteArrayOf(127,69,76,70,1,1,1).copyInto(a)
        a[16] = 3
        a[18] = 40
        a[39] = 5 // EABI5 soft-float
    }
    private val tag = "v9.12.1"
    private val official = ReleasePolicy.url(tag)
    private val redirect = "https://release-assets.githubusercontent.com/test?id=mock"
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun asset() = JSONObject()
        .put("name", ReleasePolicy.FILE).put("state", "uploaded")
        .put("browser_download_url", official).put("size", binary.size)
        .put("digest", "sha256:" + digest(binary))

    private fun metadata(item: JSONObject = asset()) = JSONObject()
        .put("tag_name", tag).put("draft", false).put("prerelease", false)
        .put("html_url", ReleasePolicy.PROJECT+"/releases/tag/"+tag)
        .put("assets", JSONArray().put(item).put(asset().put("name","libzve10plugin-lite-zh.so")))

    private fun invalid(body: JSONObject) {
        assertThrows(ReleaseProblem::class.java) { ReleasePolicy.metadata(body.toString()) }
    }

    @Test fun exactAssetAndDigestOnly() {
        val r = ReleasePolicy.metadata(metadata().toString())
        assertEquals(tag, r.tag)
        assertEquals(binary.size, r.size)
        assertEquals(digest(binary), r.sha256)
        ReleasePolicy.verify(r, binary)
    }

    @Test fun rejectsDraftPrereleaseAndWrongRepository() {
        invalid(metadata().put("draft", true))
        invalid(metadata().put("prerelease", true))
        invalid(metadata().put("html_url", "https://example.invalid"))
        invalid(metadata().put("tag_name", "../invalid"))
        invalid(metadata(asset().put("browser_download_url", "https://github.com/x/y/test")))
        invalid(metadata(asset().put("state", "new")))
    }

    @Test fun noAutomaticSwitchToOtherAssets() {
        invalid(metadata(asset().put("name", "libzve10plugin-full-en.so")))
        invalid(metadata().put("assets", JSONArray().put(asset()).put(asset())))
        invalid(metadata().put("assets", JSONArray()))
    }

    @Test fun missingOrUnsupportedDigestAndInvalidSizesFail() {
        invalid(metadata(asset().put("digest", JSONObject.NULL)))
        invalid(metadata(asset().put("digest","md5:0011")))
        invalid(metadata(asset().put("digest","sha256:aa")))
        invalid(metadata(asset().put("size", 0)))
        invalid(metadata(asset().put("size", ReleasePolicy.MAX_ASSET+1)))
    }

    @Test fun wrongHeaderEvenWithCorrectHash() {
        for (idx in listOf(0, 4, 5, 16, 18, 19)) {
            val bytes = binary.clone().also { it[idx] = 12 }
            assertThrows(ReleaseProblem::class.java) {
                ReleasePolicy.verify(PluginRelease(tag, bytes.size, digest(bytes)), bytes)
            }
        }
    }

    @Test fun interruptedOrCorruptedPayloadCannotPass() {
        val r = ReleasePolicy.metadata(metadata().toString())
        assertThrows(ReleaseProblem::class.java) { ReleasePolicy.verify(r, binary.copyOf(76)) }
        assertThrows(ReleaseProblem::class.java) { ReleasePolicy.verify(r, binary.clone().also { it[77] = 5 }) }
        assertThrows(ReleaseProblem::class.java) { ReleasePolicy.readBounded(ByteArrayInputStream(binary), 62) }
    }

    @Test fun exactHostAndHttpsForRedirect() {
        ReleasePolicy.checkRedirect(URL(redirect))
        for (location in listOf("http://release-assets.githubusercontent.com/a",
                "https://release-assets.githubusercontent.com.evil.invalid/a",
                "https://e.invalid@objects.githubusercontent.com/a",
                "https://objects.githubusercontent.com:1234/a", "https://objects.githubusercontent.com/a#b",
                "https://localhost/", "file:///a")) {
            assertThrows(ReleaseProblem::class.java) { ReleasePolicy.checkRedirect(URL(location)) }
        }
    }

    private open class Reply(url: URL, val status: Int, val body: ByteArray = byteArrayOf(),
                        val dest: String? = null) : HttpsURLConnection(url) {
        var closed = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = if (name == "Location") dest else null
        override fun getContentLengthLong() = body.size.toLong()
        override fun getInputStream() = ByteArrayInputStream(body)
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "mock"
        override fun getLocalCertificates(): Array<Certificate> = emptyArray()
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    @Test fun bothSessionsCheckMetadataAndOnlyTheFirstFetchesThePlugin() {
        val calls = mutableListOf<Reply>()
        val client = PluginClient(cache, open = { u ->
            when (u.toString()) {
                ReleasePolicy.API -> Reply(u, 200, metadata().toString().toByteArray())
                official -> Reply(u, 302, dest = redirect)
                redirect -> Reply(u, 200, binary)
                else -> error("unexpected address")
            }.also { calls += it }
        }, backoff = {})
        val progress = mutableListOf<Transfer>()
        val first = client.latest { progress.add(it) }
        val next = client.latest {}
        assertNotSame(first.bytes, next.bytes)
        assertEquals(PluginSource.FIRST, first.source)
        assertEquals(PluginSource.LOCAL, next.source)
        assertArrayEquals(first.bytes, next.bytes)
        assertEquals(listOf(ReleasePolicy.API, official, redirect, ReleasePolicy.API),
            calls.map { it.url.toString() })
        assertTrue(calls.all { it.closed && !it.useCaches && !it.instanceFollowRedirects })
        assertTrue(calls.all { it.getRequestProperty("Authorization") == null })
        assertTrue(progress.any { it.percent == 100 })
        assertTrue(progress.none { it.message.contains("id=mock") })
    }

    @Test fun retryOnlyOneTransientNetworkFailureBeforeUsb() {
        var tries = 0
        val client = PluginClient(cache, open = {
            tries++
            throw SocketTimeoutException("signed-url-must-not-be-logged")
        }, backoff = {})
        val e = assertThrows(ReleaseProblem::class.java) { client.latest {} }
        assertEquals(2, tries)
        assertFalse(e.message.orEmpty().contains("signed-url"))
    }

    @Test fun firstMetadataTimeoutIsSanitizedRetryableAndNeverPromisesAnExistingFile() = runBlocking {
        var calls = 0
        val client = PluginClient(cache, open = {
            calls++
            throw SocketTimeoutException("token=must-not-appear")
        }, backoff = {})
        val log = mutableListOf<String>()
        val result = client.phoneStatus { log.add(it) }
        assertEquals(2, calls)
        assertEquals(2, log.size)
        assertTrue("正在检查" in log[0] && "重试一次" in log[1])
        assertTrue("检查版本失败" in result && "超时" in result && "手机暂无插件缓存" in result)
        assertTrue(isPluginRetryable(result))
        assertTrue((log + result).none { "token" in it || "已有" in it || "保留" in it })
    }

    @Test fun metadataDnsFailureOrSpentBudgetStopsWithoutAnotherWait() {
        for (dns in listOf(true, false)) {
            var calls = 0
            var now = 0L
            val client = PluginClient(cache, open = {
                calls++
                if (dns) throw UnknownHostException("private")
                now += 19_000
                throw SocketTimeoutException()
            }, backoff = { fail("no retry expected") }, nowMs = { now })
            assertThrows(ReleaseProblem::class.java) { client.latest {} }
            assertEquals(1, calls)
        }
    }

    @Test fun temporaryAssetFailureRetriesOnlyTheSameVerifiedOfficialAsset() = runBlocking {
        val id = 9000000041L
        val api = ReleasePolicy.assetApi(id)
        val signed = "https://release-assets.githubusercontent.com/proof?token=secret"
        val asset = asset().put("id", id).put("url", api)
        val attempts = mutableListOf<String>()
        val replies = mutableListOf<Reply>()
        val client = PluginClient(cache, open = { u ->
            attempts += u.toString()
            when (u.toString()) {
                ReleasePolicy.API -> Reply(u, 200, metadata(asset).toString().toByteArray())
                official -> throw SocketTimeoutException("token=secret")
                api -> Reply(u, 302, dest = signed)
                signed -> Reply(u, 200, binary)
                else -> error("unexpected address")
            }.also { replies.add(it) }
        }, backoff = {})
        val log = mutableListOf<String>()
        val summary = client.phoneStatus { log += it }
        assertFalse(isPluginRetryable(summary))
        assertEquals(listOf(ReleasePolicy.API, official, api, signed), attempts)
        assertEquals(3, log.size)
        assertTrue("首次下载" in log[1] && "官方资产接口重试一次" in log[2])
        assertTrue((log + summary).none { "https" in it || "secret" in it })
        assertTrue(replies.all { it.closed && it.connectTimeout in 1..5000 && it.readTimeout in 1..12000 })
        assertEquals("application/octet-stream", replies[1].getRequestProperty("Accept"))
        assertEquals(PluginSource.LOCAL, cache.lookup(ReleasePolicy.metadata(metadata(asset).toString())).source)
    }

    @Test fun invalidAssetIdsOrMismatchedApiLinksCannotSelectNewOrigins() {
        val url = ReleasePolicy.assetApi(77)
        for ((id, link) in listOf(77 to "https://example.invalid/77", 78 to url, -1 to url,
                "77" to url, 77.5 to url, 77 to "$url?untrusted")) {
            val record = asset().put("id", id).put("url", link)
            assertNull(ReleasePolicy.metadata(metadata(record).toString()).assetId)
        }
    }

    @Test fun alternateAssetResponseStillRequiresOriginalHashAndCannotTriggerThirdAttempt() = runBlocking {
        val api = ReleasePolicy.assetApi(2)
        val record = asset().put("id", 2).put("url", api)
        var calls = 0
        val client = PluginClient(cache, open = { u ->
            calls++
            when (u.toString()) {
                ReleasePolicy.API -> Reply(u, 200, metadata(record).toString().toByteArray())
                official -> Reply(u, 503)
                api -> Reply(u, 200, binary.clone().also { it[80] = 7 })
                else -> error("unexpected address")
            }
        }, backoff = {})
        val result = client.phoneStatus {}
        assertTrue("SHA-256" in result && isPluginRetryable(result))
        assertEquals(3, calls)
        assertFalse(cache.entry.exists())
    }

    @Test fun certificateFailureAndRateLimitStopWithoutDowngrade() {
        for (status in listOf(-1, 403, 429, 404, 302)) {
            var calls = 0
            val client = PluginClient(cache, open = {
                calls++
                if (status == -1) throw SSLException("bad")
                Reply(it, status, dest = redirect)
            }, backoff = {})
            assertThrows(ReleaseProblem::class.java) { client.latest {} }
            assertEquals(1, calls)
        }
    }

    @Test fun inconsistentContentLengthStopsImmediately() {
        var n = 0
        val client = PluginClient(cache, open = {
            n++
            if (n == 1) Reply(it, 200, metadata().toString().toByteArray())
            else Reply(it, 200, binary.copyOf(57))
        }, backoff = {})
        assertThrows(ReleaseProblem::class.java) { client.latest {} }
        assertEquals(2, n)
    }

    @Test fun badMetadataNeverLooksLikeAnUpdate() {
        val client = PluginClient(cache, open = { Reply(it, 200, "<html>error</html>".toByteArray()) })
        assertThrows(ReleaseProblem::class.java) { client.latest {} }
    }

    @Test fun cancelPreventsRequestAndRetry() {
        var attempts = 0
        val client = PluginClient(cache, open = { attempts++; Reply(it, 200) })
        client.cancel()
        assertThrows(ReleaseProblem::class.java) { client.latest {} }
        assertEquals(0, attempts)
    }

    @Test fun cancellingPhoneTaskInterruptsActiveDownloadWithoutSavingOrRetrying() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val interrupted = CompletableDeferred<Boolean>()
        val disconnected = CountDownLatch(1)
        var downloads = 0
        val client = PluginClient(cache, open = { u ->
            if (u.toString() == ReleasePolicy.API) Reply(u, 200, metadata().toString().toByteArray())
            else object : Reply(u, 200, binary) {
                override fun getResponseCode(): Int {
                    downloads++
                    entered.complete(Unit)
                    interrupted.complete(disconnected.await(4, TimeUnit.SECONDS))
                    throw SocketTimeoutException()
                }
                override fun disconnect() {
                    disconnected.countDown()
                    super.disconnect()
                }
            }
        }, backoff = {})
        val request = async(Dispatchers.IO) { client.phoneStatus {} }
        withTimeout(6_000) { entered.await() }
        request.cancelAndJoin()
        assertTrue(request.isCancelled)
        assertTrue(interrupted.await())
        assertEquals(1, downloads)
        assertFalse(cache.entry.exists())
    }
}
