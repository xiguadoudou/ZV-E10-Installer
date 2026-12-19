package com.zve10.szcheck

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedInstallerTest {

    @Test
    fun failureGuideRoutesAllMajorCases() {
        val noShizuku = FailureGuide.build(InstallMode.SHIZUKU, Phase.SHIZUKU, "未连接到 Shizuku", "", false, false, true)
        assertTrue(noShizuku.showOpenShizuku)
        assertTrue(noShizuku.showSwitchToRoot)

        val noRoot = FailureGuide.build(InstallMode.ROOT, Phase.ROOT_AUTH, "没有获得 Root 权限", "", false, false, false)
        assertTrue(noRoot.showSwitchToShizuku)

        val restore = FailureGuide.build(InstallMode.ROOT, Phase.STOPPED, "err", "", false, true, true)
        assertTrue(restore.showRestoreUsb)

        val uncertain = FailureGuide.build(InstallMode.SHIZUKU, Phase.INST_WRITE, "中断", "", true, false, false)
        assertTrue(uncertain.showInspect)

        val notArm64 = FailureGuide.build(InstallMode.ROOT, Phase.ROOT_PREPARE, "此 Root 模式需要 arm64-v8a 手机", "", false, false, true)
        assertTrue(notArm64.showSwitchToShizuku)
    }

    @Test
    fun rootEventParserReadsReadyAndInspection() {
        val obj = JSONObject()
            .put("firmware", "2.03")
            .put("version", "30110_06.2026060501")
            .put("target", "file")
            .put("target_sha256", "a".repeat(64))
            .put("configured", true)
            .put("warm_mode", "0")
        val st = RootEventParser.parseCameraState(obj)
        assertEquals("2.03", st.firmware)
        assertEquals("file", st.target)
        assertEquals(true, st.configured)
        assertEquals("3p", st.dmode)
    }

    @Test
    fun reportTextShowsBeforeAndAfterUpgradeCleanly() {
        val ui = CheckUi(
            phase = Phase.PASSED,
            mode = InstallMode.SHIZUKU,
            install = true,
            title = "安装校验通过 · v1.0.8",
            preInstallLabel = "已安装 · v1.0.7 中文完整版",
            pluginLabel = "已安装 · v1.0.8 中文完整版",
            targetRelease = PluginRelease("v1.0.8", 100, "e".repeat(64))
        )
        val report = ui.reportText()
        assertTrue(report.contains("升级前 · 已安装 · v1.0.7 中文完整版"))
        assertTrue(report.contains("当前插件 · 已安装 · v1.0.8 中文完整版"))
        assertFalse(report.contains("机内插件版本未知"))
    }

    @Test
    fun mirrorPolicyValidationAndOrdering() {
        assertEquals("", MirrorPolicy.normalize("   "))
        assertEquals("https://ghfast.top/", MirrorPolicy.normalize("https://ghfast.top"))
        assertEquals("https://ghfast.top/", MirrorPolicy.normalize("https://ghfast.top/"))
        assertEquals(null, MirrorPolicy.normalize("http://ghfast.top/"))
        assertEquals(null, MirrorPolicy.normalize("https://user:pass@ghfast.top/"))
        assertEquals(null, MirrorPolicy.normalize("https://ghfast.top/?x=1"))
        assertEquals(null, MirrorPolicy.normalize("not-a-url"))

        assertTrue(MirrorPolicy.buildList(DownloadMode.DIRECT_ONLY, "https://custom.example/").isEmpty())
        val list = MirrorPolicy.buildList(DownloadMode.AUTO, "https://custom.example")
        assertEquals("https://custom.example/", list.first())
        assertTrue(list.contains("https://ghfast.top/"))
    }

    @Test
    fun pluginClientFallsBackToMirrorAndRejectsTamperedMirror() {
        val dir = java.nio.file.Files.createTempDirectory("zvp-mirror-test").toFile()
        try {
            val validElf = ByteArray(64).apply {
                this[0] = 0x7f; this[1] = 0x45; this[2] = 0x4c; this[3] = 0x46
                this[4] = 1; this[5] = 1; this[6] = 1
                this[16] = 3; this[18] = 40; this[39] = 5 // EABI5 soft-float
            }
            val tamperedElf = validElf.copyOf().apply { this[63] = 0x55 }
            val sha = sha256Hex(validElf)
            val tag = "v1.0.8"
            val dlUrl = ReleasePolicy.url(tag)
            val meta = JSONObject()
                .put("tag_name", tag)
                .put("draft", false)
                .put("prerelease", false)
                .put("html_url", "${ReleasePolicy.PROJECT}/releases/tag/$tag")
                .put("assets", org.json.JSONArray().put(
                    JSONObject()
                        .put("name", ReleasePolicy.FILE)
                        .put("state", "uploaded")
                        .put("browser_download_url", dlUrl)
                        .put("size", validElf.size)
                        .put("digest", "sha256:$sha")
                )).toString().toByteArray(Charsets.UTF_8)

            fun fakeConn(u: java.net.URL, code: Int, body: ByteArray): javax.net.ssl.HttpsURLConnection =
                object : javax.net.ssl.HttpsURLConnection(u) {
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                    override fun getCipherSuite() = "TLS_AES_128_GCM_SHA256"
                    override fun getLocalCertificates() = null
                    override fun getServerCertificates() = null
                    override fun getResponseCode() = code
                    override fun getContentLengthLong() = body.size.toLong()
                    override fun getInputStream() = java.io.ByteArrayInputStream(body)
                }

            val requested = mutableListOf<String>()
            val client = PluginClient(
                cache = PluginCache(dir),
                open = { u ->
                    val s = u.toString()
                    requested.add(s)
                    when {
                        s == ReleasePolicy.API -> fakeConn(u, 200, meta)
                        s == dlUrl -> fakeConn(u, 503, ByteArray(0)) // direct fails
                        s.startsWith("https://bad.mirror/") -> fakeConn(u, 200, tamperedElf) // tampered!
                        s.startsWith("https://good.mirror/") -> fakeConn(u, 200, validElf) // succeeds
                        else -> error("Unexpected URL $s")
                    }
                },
                backoff = {},
                mirrors = listOf("https://bad.mirror/", "https://good.mirror/"),
                mirrorFirst = false
            )
            val result = client.latest {}
            assertEquals("镜像 good.mirror", result.via)
            assertEquals(sha, sha256Hex(result.bytes))
            assertTrue(requested.any { it.startsWith("https://bad.mirror/") })
            assertTrue(requested.any { it.startsWith("https://good.mirror/") })
        } finally {
            dir.deleteRecursively()
        }
    }
}
