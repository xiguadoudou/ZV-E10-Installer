package com.zve10.szcheck

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

class PluginCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val path by lazy { tmp.newFolder("plugin-cache") }
    private val stored get() = PluginCache(path)
    private val initial = ByteArray(256).also {
        byteArrayOf(127, 69, 76, 70, 1, 1, 1).copyInto(it)
        it[16] = 3
        it[18] = 40
        it[39] = 5 // EABI5 soft-float
    }
    private val different = initial.clone().also { it[180] = 55 }
    private var tag = "v2.0.0"
    private var approved = initial
    private var served = initial
    private var apiStatus = 200
    private var fileStatus = 200
    private var queries = 0
    private var downloads = 0
    private fun current() = PluginRelease(tag, approved.size,
        MessageDigest.getInstance("SHA-256").digest(approved).joinToString("") { "%02x".format(it) })

    private fun metadata(): ByteArray {
        val item = JSONObject()
            .put("name", ReleasePolicy.FILE).put("state", "uploaded")
            .put("browser_download_url", ReleasePolicy.url(tag)).put("size", approved.size)
            .put("digest", "sha256:" + current().sha256)
        return JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", false)
            .put("html_url", ReleasePolicy.PROJECT+"/releases/tag/"+tag)
            .put("assets", JSONArray().put(item)).toString().toByteArray()
    }

    private class Response(url: URL, val code: Int, val data: ByteArray) : HttpsURLConnection(url) {
        override fun getResponseCode() = code
        override fun getInputStream() = ByteArrayInputStream(data)
        override fun getContentLengthLong() = data.size.toLong()
        override fun disconnect() = Unit
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates(): Array<Certificate> = emptyArray()
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }

    // Instantiate a new client and cache object each time, as after a restart.
    private fun client(cache: PluginCache = stored) = PluginClient(cache, open = { url ->
        when (url.toString()) {
            ReleasePolicy.API -> {
                queries++
                Response(url, apiStatus, metadata())
            }
            ReleasePolicy.url(tag) -> {
                downloads++
                Response(url, fileStatus, served)
            }
            else -> error("unexpected address")
        }
    }, backoff = {})

    @Test fun firstFetchThenRestartChecksWithoutFetchingAgain() {
        val file = client().latest {}
        assertTrue(file.cacheSaved)
        assertEquals(PluginSource.FIRST, file.source)
        file.bytes[211] = 76
        val transfer = mutableListOf<Transfer>()
        val again = client().latest { transfer.add(it) }
        assertEquals(PluginSource.LOCAL, again.source)
        assertArrayEquals(initial, again.bytes)
        assertTrue(transfer.all { it.percent == -1 })
        assertEquals(2, queries)
        assertEquals(1, downloads)
    }

    @Test fun phoneSummaryDistinguishesReuseUpdateRepairAndOfflineFailure() = runBlocking {
        val reports = mutableListOf<String>()
        suspend fun check() = client().phoneStatus { reports += it }
        val first = check()
        assertEquals("手机插件缓存 · v2.0.0 中文完整版 · 首次下载完成 · 校验通过", first)
        assertFalse(isPluginRetryable(first))
        assertTrue(check().contains("使用本地插件 · 校验通过"))
        tag = "v2.0.1"
        assertTrue(check().contains("已更新插件 · 校验通过"))
        stored.entry.writeBytes(byteArrayOf(1))
        assertTrue(check().contains("已重新下载插件 · 校验通过"))
        val old = stored.entry.readBytes()
        apiStatus = 429
        val failure = check()
        assertTrue(failure.startsWith("手机插件缓存 · ") && "429" in failure)
        assertTrue(isPluginRetryable(failure))
        assertTrue("已有缓存，本次未确认可用" in failure && "检查版本失败" in failure)
        assertFalse("校验通过" in failure)
        assertArrayEquals(old, stored.entry.readBytes())
        assertEquals(5, queries)
        assertEquals(3, downloads)
        assertEquals(8, reports.size)
        assertEquals(5, reports.count { "正在检查" in it })
        assertEquals(3, reports.count { "下载" in it })
        assertTrue(reports.none(::isPluginRetryable))
    }

    @Test fun unavailableDownloadShowsCorrectStageAndActualLocalState() = runBlocking {
        fileStatus = 404
        val failure = client().phoneStatus {}
        assertTrue("下载插件失败" in failure && "手机暂无插件缓存" in failure)
        assertTrue(isPluginRetryable(failure))
        fileStatus = 200
        client().latest {}
        tag = "v2.0.1"
        served = different
        val badHash = client().phoneStatus {}
        assertTrue("校验下载文件失败" in badHash && "SHA-256" in badHash)
        assertTrue("已有缓存" in badHash && isPluginRetryable(badHash))
        assertEquals(3, downloads)
    }

    @Test fun missingFileAndInvalidPathAreNotReportedAsSaved() = runBlocking {
        assertEquals("手机暂无插件缓存", stored.notice())
        assertTrue(stored.entry.mkdir())
        val failure = client().phoneStatus {}
        assertTrue("核对本地文件失败" in failure && "缓存状态未知" in failure)
        assertTrue(isPluginRetryable(failure))
        assertEquals(0, downloads)
    }

    @Test fun newVersionWithNewBytesDownloadsOnceAndReplacesOldEntry() {
        client().latest {}
        tag = "v2.0.1"
        approved = different
        served = different
        val newer = client().latest {}
        assertEquals(PluginSource.UPDATED, newer.source)
        assertEquals(tag, newer.release.tag)
        assertArrayEquals(different, newer.bytes)
        assertEquals(PluginSource.LOCAL, client().latest {}.source)
        assertEquals(2, downloads)
        assertEquals(3, queries)
        assertEquals(listOf("full-zh.cache"), path.list()!!.toList())
    }

    @Test fun newTagEvenWithSameBytesRefreshesOnce() {
        client().latest {}
        tag = "v2.1.0"
        assertEquals(PluginSource.UPDATED, client().latest {}.source)
        assertEquals(PluginSource.LOCAL, client().latest {}.source)
        assertEquals(2, downloads)
    }

    @Test fun sameTagButChangedPublishedHashRefreshes() {
        client().latest {}
        approved = different
        served = different
        val replacement = client().latest {}
        assertEquals(PluginSource.REPLACED, replacement.source)
        assertArrayEquals(different, replacement.bytes)
        assertEquals(PluginSource.LOCAL, client().latest {}.source)
        assertEquals(2, downloads)
    }

    @Test fun sameLengthCorruptionRequiresVerifiedRepair() {
        client().latest {}
        val cached = stored.entry.readBytes()
        cached[cached.lastIndex] = 4
        stored.entry.writeBytes(cached)
        assertEquals(PluginSource.REPLACED, client().latest {}.source)
        assertArrayEquals(initial, client().latest {}.bytes)
        assertEquals(2, downloads)
    }

    @Test fun damagedHeadersMissingAndExtraBytesAreRejected() {
        client().latest {}
        val valid = stored.entry.readBytes()
        val cases = listOf(byteArrayOf(), valid.copyOf(3), valid.copyOf(5), valid.copyOf(38),
            valid+byteArrayOf(1), valid.clone().also { it[0] = 0 })
        for (case in cases) {
            stored.entry.writeBytes(case)
            assertEquals(PluginSource.REPLACED, client().latest {}.source)
            assertArrayEquals(valid, stored.entry.readBytes())
        }
        assertEquals(cases.size+1, downloads)
    }

    @Test fun removalAndAbandonedTempFileCauseOneNewDownload() {
        client().latest {}
        val temp = File(path, "zvp-interrupted.part")
        stored.entry.copyTo(temp)
        assertTrue(stored.entry.delete())
        assertEquals(PluginSource.FIRST, client().latest {}.source)
        assertEquals(PluginSource.LOCAL, client().latest {}.source)
        assertEquals(2, downloads)
    }

    @Test fun failedMetadataCheckCannotUseStaleContentOrDeleteCache() {
        client().latest {}
        val old = stored.entry.readBytes()
        apiStatus = 429
        assertThrows(ReleaseProblem::class.java) { client().latest {} }
        assertArrayEquals(old, stored.entry.readBytes())
        apiStatus = 200
        assertEquals(PluginSource.LOCAL, client().latest {}.source)
        assertEquals(1, downloads)
        assertEquals(3, queries)
    }

    @Test fun failedUpdateCannotReturnOrOverwriteOldFile() {
        client().latest {}
        val old = stored.entry.readBytes()
        tag = "v2.0.2"
        approved = different
        fileStatus = 404
        assertThrows(ReleaseProblem::class.java) { client().latest {} }
        assertArrayEquals(old, stored.entry.readBytes())
        fileStatus = 200
        // The server sent the old data for a new release, with the same length.
        assertThrows(ReleaseProblem::class.java) { client().latest {} }
        assertArrayEquals(old, stored.entry.readBytes())
        served = different
        assertEquals(PluginSource.UPDATED, client().latest {}.source)
        assertEquals(PluginSource.LOCAL, client().latest {}.source)
    }

    @Test fun cancelBetweenSyncAndRenamePreservesCommittedFile() {
        client().latest {}
        val old = stored.entry.readBytes()
        approved = different
        tag = "v2.0.3"
        var callbacks = 0
        assertThrows(ReleaseProblem::class.java) {
            stored.save(current(), different) {
                if (++callbacks == 2) throw ReleaseProblem("cancelled")
            }
        }
        assertEquals(2, callbacks)
        assertEquals(listOf("full-zh.cache"), path.list()!!.toList())
        assertArrayEquals(old, stored.entry.readBytes())
    }

    @Test fun cannotCacheWrongBytesEvenWhenStorageIsUnavailable() {
        val notFolder = tmp.newFile("not-a-directory")
        val cache = PluginCache(notFolder)
        served = different
        assertThrows(ReleaseProblem::class.java) { client(cache).latest {} }
        served = initial
        val verified = client(cache).latest {}
        assertArrayEquals(initial, verified.bytes)
        assertFalse(verified.cacheSaved)
        assertEquals(0L, notFolder.length())
    }

    @Test fun checkCancelledBeforeReadingCacheCannotReturnIt() {
        client().latest {}
        val attempt = client()
        assertThrows(ReleaseProblem::class.java) {
            attempt.latest { if (it.message.contains("本地插件")) attempt.cancel() }
        }
        assertEquals(1, downloads)
        assertEquals(PluginSource.LOCAL, client().latest {}.source)
    }
}
