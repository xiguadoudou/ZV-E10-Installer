package com.zve10.szcheck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SecurityGuardrailTest {

    private fun baseElf(eFlags: Int = 0x05000200): ByteArray {
        val b = ByteArray(64)
        byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 1, 1, 1).copyInto(b)
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(16, 3)  // ET_DYN
        bb.putShort(18, 40) // EM_ARM
        bb.putInt(36, eFlags)
        return b
    }

    @Test
    fun elfVerifierAcceptsSoftFloatEabi5AndRejectsHardFloatOrWrongEabi() {
        assertTrue(ElfAbiVerifier.check(baseElf(0x05000200)).isEmpty())
        assertTrue(ElfAbiVerifier.check(baseElf(0x05000000)).isEmpty())

        val hard = ElfAbiVerifier.check(baseElf(0x05000400))
        assertTrue(hard.any { "hard-float" in it })

        val badEabi = ElfAbiVerifier.check(baseElf(0x04000200))
        assertTrue(badEabi.any { "EABI" in it })
    }

    @Test
    fun elfVerifierRejectsGlibcAbove2112() {
        assertFalse(ElfAbiVerifier.isGlibcAboveLimit("GLIBC_2.4"))
        assertFalse(ElfAbiVerifier.isGlibcAboveLimit("GLIBC_2.11"))
        assertFalse(ElfAbiVerifier.isGlibcAboveLimit("GLIBC_2.11.2"))
        assertTrue(ElfAbiVerifier.isGlibcAboveLimit("GLIBC_2.11.3"))
        assertTrue(ElfAbiVerifier.isGlibcAboveLimit("GLIBC_2.12"))
        assertTrue(ElfAbiVerifier.isGlibcAboveLimit("GLIBC_2.28"))
        assertTrue(ElfAbiVerifier.isGlibcAboveLimit("GLIBC_3.0"))
        assertFalse(ElfAbiVerifier.isGlibcAboveLimit("GCC_3.5"))
    }

    @Test
    fun elfVerifierChecksDynamicRwSegmentAndForbiddenNeededLibs() {
        // Build a tiny ELF32 with 1 PT_LOAD (read-only, PF_R=4), .dynstr, and .dynamic
        val dynstr = "\u0000libc.so.6\u0000libstdc++.so.6\u0000".toByteArray(Charsets.US_ASCII)
        val dynOff = 128
        val strOff = 192
        val shOff = 256
        val phOff = 52
        val total = shOff + 40 * 3
        val bytes = ByteArray(total)
        byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 1, 1, 1).copyInto(bytes)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(16, 3)  // ET_DYN
        bb.putShort(18, 40) // EM_ARM
        bb.putInt(28, phOff)
        bb.putInt(32, shOff)
        bb.putInt(36, 0x05000200)
        bb.putShort(42, 32) // e_phentsize
        bb.putShort(44, 1)  // e_phnum
        bb.putShort(46, 40) // e_shentsize
        bb.putShort(48, 3)  // e_shnum

        // PT_LOAD covering [0..0x1000) with PF_R (4, NOT writable!)
        bb.putInt(phOff + 0, 1) // PT_LOAD
        bb.putInt(phOff + 8, 0) // p_vaddr
        bb.putInt(phOff + 20, 0x1000) // p_memsz
        bb.putInt(phOff + 24, 4) // PF_R only

        // .dynstr at strOff
        dynstr.copyInto(bytes, strOff)
        // .dynamic entries: DT_NEEDED(libstdc++.so.6) + DT_NULL
        bb.putInt(dynOff + 0, 1) // DT_NEEDED
        bb.putInt(dynOff + 4, 11) // offset of "libstdc++.so.6"
        bb.putInt(dynOff + 8, 0) // DT_NULL

        // Section 1: SHT_STRTAB (.dynstr)
        val s1 = shOff + 40
        bb.putInt(s1 + 4, 3) // SHT_STRTAB
        bb.putInt(s1 + 16, strOff)
        bb.putInt(s1 + 20, dynstr.size)

        // Section 2: SHT_DYNAMIC (.dynamic), link = 1
        val s2 = shOff + 80
        bb.putInt(s2 + 4, 6) // SHT_DYNAMIC
        bb.putInt(s2 + 12, dynOff) // sh_addr inside PT_LOAD
        bb.putInt(s2 + 16, dynOff)
        bb.putInt(s2 + 20, 16)
        bb.putInt(s2 + 24, 1) // sh_link = .dynstr

        val errs = ElfAbiVerifier.check(bytes)
        assertTrue("Expected non-writable .dynamic error, got $errs", errs.any { ".dynamic" in it })
        assertTrue("Expected stdc++ error, got $errs", errs.any { "stdc++" in it })

        // Make PT_LOAD writable (PF_R | PF_W = 6) and point DT_NEEDED to libc.so.6 (offset 1)
        bb.putInt(phOff + 24, 6)
        bb.putInt(dynOff + 4, 1)
        assertTrue(ElfAbiVerifier.check(bytes).isEmpty())
    }

    @Test
    fun firmwareAnchorsAndBootGuardParsing() {
        val good = byteArrayOf(0x90.toByte(), 0xb5.toByte(), 0x95.toByte(), 0xb0.toByte(), 0x20)
        assertTrue(PluginInstaller.parseAnchorBytes(good).first)

        val badCaution = byteArrayOf(0x90.toByte(), 0xb5.toByte(), 0x95.toByte(), 0xb0.toByte(), 0x21)
        assertFalse(PluginInstaller.parseAnchorBytes(badCaution).first)

        val badLen = byteArrayOf(0x90.toByte(), 0xb5.toByte())
        assertFalse(PluginInstaller.parseAnchorBytes(badLen).first)

        val bgBytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(PluginInstaller.BOOT_GUARD_MAGIC)
            .putInt(1)
            .putInt(2)
            .putInt(1)
            .array()
        val bg = PluginInstaller.parseBootGuardBytes(bgBytes)
        assertTrue(bg.present && bg.magicOk && bg.tripped)
        assertEquals(2, bg.failCount)
        assertEquals(1, bg.tripCount)
    }

    @Test
    fun failureGuideCoversAnchorAndWarmModeAndAbi() {
        val anchor = FailureGuide.build(InstallMode.SHIZUKU, Phase.INST_PRECHECK, "固件原厂基线字节校验未通过", "", false, false, false)
        assertTrue(anchor.headline.contains("基线字节"))

        val abi = FailureGuide.build(InstallMode.SHIZUKU, Phase.INST_PLUGIN, "插件 ELF/ABI 校验未通过", "", false, false, false)
        assertTrue(abi.headline.contains("ABI"))

        val warm = FailureGuide.build(InstallMode.SHIZUKU, Phase.INST_PRECHECK, "启动设置不符合要求（warm.mode=2）", "", false, false, false)
        assertTrue(warm.steps.any { "冷启动" in it })

        val compat = FailureGuide.build(
            InstallMode.SHIZUKU, Phase.INST_PLUGIN,
            "插件检查版本失败", "插件 v2.0.0 超出本安装器已核对的兼容范围（v1.x）",
            false, false, false
        )
        assertTrue(compat.showOpenReleases)
    }

    @Test
    fun pluginCompatibilityAndInstallerSelfUpdate() {
        assertTrue(PluginCompatibility.isSupportedPluginTag("v1.0.0"))
        assertTrue(PluginCompatibility.isSupportedPluginTag("v1.0.9"))
        assertTrue(PluginCompatibility.isSupportedPluginTag("v1.1.0"))
        assertTrue(PluginCompatibility.isSupportedPluginTag("1.9.12"))
        assertFalse(PluginCompatibility.isSupportedPluginTag("v2.0.0"))
        assertFalse(PluginCompatibility.isSupportedPluginTag("v0.9.9"))
        assertFalse(PluginCompatibility.isSupportedPluginTag("bad"))

        assertTrue(PluginCompatibility.isNewerVersion("v1.0.5", "1.0.4"))
        assertTrue(PluginCompatibility.isNewerVersion("v1.1.0", "1.0.9"))
        assertTrue(PluginCompatibility.isNewerVersion("v2.0.0", "1.9.9"))
        assertFalse(PluginCompatibility.isNewerVersion("v1.0.4", "1.0.4"))
        assertFalse(PluginCompatibility.isNewerVersion("v1.0.3", "1.0.4"))

        val json = """{"tag_name":"v1.0.5","draft":false,"prerelease":false,"html_url":"https://github.com/xiguadoudou/ZV-E10-Installer/releases/tag/v1.0.5"}"""
        val upd = PluginCompatibility.parseInstallerRelease(json, "1.0.4")
        assertEquals("v1.0.5", upd?.tag)
        assertEquals(null, PluginCompatibility.parseInstallerRelease(json, "1.0.5"))

        val evil = """{"tag_name":"v9.9.9","draft":false,"prerelease":false,"html_url":"https://evil.example/tag/v9.9.9"}"""
        assertEquals(null, PluginCompatibility.parseInstallerRelease(evil, "1.0.4"))
    }

    @Test
    fun installManifestParsesDefaultAndEnforcesRedlines() {
        val raw = java.io.File("src/main/assets/default_manifest.json").readText(Charsets.UTF_8)
        val parsed = InstallManifest.parse(raw)
        assertEquals(1, parsed.schemaVersion)
        assertEquals(1, parsed.supportedPluginMajor)
        assertEquals("/log/libzve10plugin.so", parsed.targetPath)
        assertEquals(2, parsed.anchors.size)

        // Reject schema_version > 1
        val futureSchema = raw.replace("\"schema_version\": 1", "\"schema_version\": 2")
        val err1 = org.junit.Assert.assertThrows(ReleaseProblem::class.java) { InstallManifest.parse(futureSchema) }
        assertTrue(err1.message!!.contains("schema v2"))

        // Reject forbidden write to /etc/ld.so.preload
        val etcWrite = raw.replace("/log/libzve10plugin.so", "/etc/ld.so.preload")
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) { InstallManifest.parse(etcWrite) }

        // Reject forbidden extra step on /setting/kemco.txt
        val kemcoRm = raw.replace("/tmp/zvp_boot_guard\"", "/setting/kemco.txt\"")
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) { InstallManifest.parse(kemcoRm) }

        // Reject unknown op (e.g. arbitrary shell command!)
        val shellOp = raw.replace("\"rm_safe\"", "\"shell\"")
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) { InstallManifest.parse(shellOp) }

        // Allow safe path migration inside /setting/zvp/
        val migrated = raw
            .replace("\"/log/.zvp_tmp\"", "\"/setting/zvp/.zvp_tmp\"")
            .replace("/log/libzve10plugin.so", "/setting/zvp/libzve10plugin.so")
        val m2 = InstallManifest.parse(migrated)
        assertEquals("/setting/zvp/libzve10plugin.so", m2.targetPath)
        assertEquals("/setting/zvp", m2.targetDir)
    }

    @Test
    fun waitIdleFallsBackToSettleWaitOnlyWhenKernelCountersDeniedInitially() = kotlinx.coroutines.runBlocking {
        val node = Node("/dev/bus/usb/001/003", MSC)
        val target = Target("public:8:97", "AABB-1234")
        val mountedRow = "public:8:97 mounted AABB-1234\n"
        val mountedLocal = listOf(LocalVolume("AABB-1234", true, "mounted", false, false))
        var now = 1000L
        var bindCalls = 0
        val logs = mutableListOf<String>()
        val fakeMsc = object : Port {
            override fun supported() = true
            override fun devices() = listOf(node)
            override fun granted(n: Node) = n == node
            override fun request(n: Node) = object : Ticket { override val answered = true; override fun close() {} }
            override suspend fun inspect(n: Node, log: (String) -> Unit) {}
            override fun openProbe(n: Node): ProbeLink = error("unused")
        }
        val fakeSenser = object : SenserPort {
            override fun supported() = true
            override fun singleTarget(): Node? = null
            override fun allCount() = 1
            override fun granted(n: Node) = false
            override fun request(n: Node) = object : Ticket { override val answered = true; override fun close() {} }
            override fun openService(n: Node, log: (String) -> Unit): SenserHandle = error("unused")
        }
        val fakeWatch = object : Notices {
            override val notice = Notice.NONE
            override fun close() {}
        }

        // Case 1: SELinux denies counters on first read (Xiaomi HyperOS / Android 16) -> 6s settle fallback + 2nd bindDisk
        val deniedBridge = object : Bridge {
            override suspend fun authorize(log: (String) -> Unit) = 2000
            override suspend fun listing() = mountedRow
            override suspend fun bindDisk(n: Node, t: Target) { bindCalls++ }
            override suspend fun counters(t: Target): List<Long> = throw LinkError("无法读取整盘读写计数，未请求弹出")
            override suspend fun eject(t: Target, finalGuard: () -> Unit) {}
            override fun checkSession() {}
        }
        val run1 = InstallRun(
            action = RunAction.INSPECT,
            bridge = deniedBridge,
            mscPort = fakeMsc,
            senserPort = fakeSenser,
            local = { mountedLocal },
            listen = { fakeWatch },
            loadPlugin = { error("unused") },
            keys = SenserKeys(List(3) { ByteArray(20) }, List(3) { ByteArray(32) }),
            payload = ByteArray(0),
            catalog = VersionCatalog.parse(""),
            front = { true },
            clock = { now },
            pause = { ms -> now += ms },
            emit = { ui -> logs.clear(); logs.addAll(ui.logs) }
        )
        run1.waitIdle(node, target, fakeWatch)
        assertEquals(1, bindCalls)
        assertTrue(now >= 7000L)
        assertTrue(logs.any { "6 秒静置等待" in it })

        // Case 2: Counters worked initially and then failed mid-run -> must still fail closed!
        var countCalls = 0
        val brokenMidRunBridge = object : Bridge {
            override suspend fun authorize(log: (String) -> Unit) = 2000
            override suspend fun listing() = mountedRow
            override suspend fun bindDisk(n: Node, t: Target) {}
            override suspend fun counters(t: Target): List<Long> {
                countCalls++
                if (countCalls == 1) return List(17) { 0L }
                throw LinkError("原计数来源已不可读 · 内核磁盘计数表（diskstats）")
            }
            override suspend fun eject(t: Target, finalGuard: () -> Unit) {}
            override fun checkSession() {}
        }
        val run2 = InstallRun(
            action = RunAction.INSPECT,
            bridge = brokenMidRunBridge,
            mscPort = fakeMsc,
            senserPort = fakeSenser,
            local = { mountedLocal },
            listen = { fakeWatch },
            loadPlugin = { error("unused") },
            keys = SenserKeys(List(3) { ByteArray(20) }, List(3) { ByteArray(32) }),
            payload = ByteArray(0),
            catalog = VersionCatalog.parse(""),
            front = { true },
            clock = { now },
            pause = { ms -> now += ms },
            emit = {}
        )
        var failed = false
        try {
            run2.waitIdle(node, target, fakeWatch)
        } catch (e: LinkError) {
            failed = "原计数来源已不可读" in (e.message ?: "")
        }
        assertTrue(failed)
    }

    @Test
    fun mainstreamOemCompatRulesHold() {
        // 1. ColorOS / OxygenOS / MTK Paragon exFAT kernel driver (ufsd) & exfat_core
        val target = Target("public:8,97", "abcd-9876")
        val ufsdRow = "723 42 8:97 / /mnt/media_rw/abcd-9876 rw,nosuid,nodev - ufsd /dev/block/vold/public:8,97 rw"
        assertEquals("8:97", MountInfo.address(ufsdRow, target))

        // 2. Android 14-17 stub / work profile / dual apps / Samsung Knox internal volumes in sm list-volumes all
        val allVolumes = listOf(
            "private mounted null",
            "emulated;0 mounted null",
            "emulated;999 mounted null",
            "stub:123 unmounted null",
            "public:8,97 mounted ABCD-9876"
        ).joinToString("\n")
        assertEquals("public:8,97 mounted ABCD-9876", Pairing.publicRows(allVolumes))

        // 3. Detached kernel driver (ENODATA errno=61) after verified eject is allowed in runInquiryAndSwitch
        var claimed = false
        var switched = false
        val detachedLink = object : ProbeLink {
            override fun descriptorOk() = true
            override fun driver() = if (claimed) "usbfs" else "查询失败 errno=61"
            override fun claim(force: Boolean): Boolean { claimed = true; return true }
            override fun release() = true
            override fun inquire(log: (String) -> Unit) = InquiryResult.NAME_WARNING
            override fun cameraInfo(guard: () -> Unit, log: (String) -> Unit): CameraInfo = error("unused")
            override fun switchToServiceMode(guard: () -> Unit, log: (String) -> Unit) { switched = true }
            override fun close() {}
        }
        runInquiryAndSwitch(detachedLink, expectedDriver = "usb-storage", guard = {}, log = {})
        assertTrue(claimed && switched)

        // 4. Brand-specific OEM guidance
        assertTrue(FailureGuide.oemTip("OPPO OnePlus")!!.contains("OTG 连接"))
        assertTrue(FailureGuide.oemTip("Xiaomi Redmi")!!.contains("安全设置"))
        assertTrue(FailureGuide.oemTip("vivo iQOO")!!.contains("OTG"))
        assertTrue(FailureGuide.oemTip("samsung")!!.contains("自动拦截程序"))
        assertTrue(FailureGuide.oemTip("HONOR")!!.contains("仅充电模式"))
    }

    @Test
    fun appUpdaterParsesReleaseRejectsTamperedMirrorAndVerifiesSha256() {
        val goodBytes = ByteArray(1024 * 1024 + 64).apply {
            this[0] = 0x50; this[1] = 0x4b; this[2] = 0x03; this[3] = 0x04 // PK\x03\x04
            this[100] = 0x42
        }
        val tamperedBytes = goodBytes.copyOf().apply { this[100] = 0x99.toByte() }
        val expectedSha = sha256Hex(goodBytes)
        val apkUrl = "https://github.com/xiguadoudou/ZV-E10-Installer/releases/download/v1.0.9/ZV-E10-Installer-1.0.9.apk"
        val releaseJson = """
            {
              "tag_name": "v1.0.9",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/xiguadoudou/ZV-E10-Installer/releases/tag/v1.0.9",
              "assets": [
                {
                  "name": "ZV-E10-Installer-1.0.9.apk",
                  "state": "uploaded",
                  "size": ${goodBytes.size},
                  "digest": "sha256:$expectedSha",
                  "browser_download_url": "$apkUrl"
                }
              ]
            }
        """.trimIndent()
        val parsed = PluginCompatibility.parseInstallerRelease(releaseJson, "1.0.8")
        assertEquals("v1.0.9", parsed?.tag)
        assertEquals(apkUrl, parsed?.apkUrl)
        assertEquals(expectedSha, parsed?.apkSha256)
        assertEquals("v1.0.9", PluginCompatibility.parseAtomLatestTag("<entry><link href=\"https://github.com/xiguadoudou/ZV-E10-Installer/releases/tag/v1.0.9\"/></entry>"))
        assertEquals(expectedSha, PluginCompatibility.parseSha256File("$expectedSha  ZV-E10-Installer-1.0.9.apk\n"))

        val dir = java.nio.file.Files.createTempDirectory("zvp-app-updater-test").toFile()
        try {
            val hits = mutableListOf<String>()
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

            val updater = AppUpdater(dir) { u ->
                val s = u.toString()
                hits.add(s)
                when {
                    s.startsWith("https://bad-mirror.example/") -> fakeConn(u, 200, tamperedBytes)
                    s.startsWith("https://ghfast.top/") -> fakeConn(u, 200, goodBytes)
                    else -> fakeConn(u, 502, ByteArray(0))
                }
            }
            val file = updater.downloadAndVerify(
                info = parsed!!,
                mode = DownloadMode.MIRROR_FIRST,
                customMirror = "https://bad-mirror.example/",
                onProgress = {}
            )
            assertTrue(file.isFile)
            assertEquals(goodBytes.size.toLong(), file.length())
            assertTrue(hits.first().startsWith("https://bad-mirror.example/"))
            assertTrue(hits.any { it.startsWith("https://ghfast.top/") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sdCardToolsRecognizesExactUpstreamFlagNamesOnly() {
        assertTrue(SdCardTools.isOffFlagName("ZVP_OFF"))
        assertTrue(SdCardTools.isOffFlagName("zvp_off.txt"))
        assertTrue(SdCardTools.isOffFlagName("ZVP_OFF.TXT"))
        assertFalse(SdCardTools.isOffFlagName("ZVP_OFF.bin"))
        assertFalse(SdCardTools.isOffFlagName("ZVP_UNINSTALL"))

        assertTrue(SdCardTools.isUninstallFlagName("ZVP_UNINSTALL"))
        assertTrue(SdCardTools.isUninstallFlagName("zvp_uninstall.txt"))
        assertTrue(SdCardTools.isUninstallFlagName("ZVP_UNINSTALL.TXT"))
        assertFalse(SdCardTools.isUninstallFlagName("ZVP_UNINSTALL.bin"))

        assertTrue(SdCardTools.isManagedFlagName("ZVP_OFF"))
        assertTrue(SdCardTools.isManagedFlagName("ZVP_UNINSTALL.TXT"))
        assertFalse(SdCardTools.isManagedFlagName("DCIM"))
        assertFalse(SdCardTools.isManagedFlagName("PRIVATE"))
        assertFalse(SdCardTools.isManagedFlagName("ZVP_LOOKS"))
    }

    @Test
    fun pluginEditionAssetMappingAndCustomZipImportAbiValidation() {
        assertEquals("libzve10plugin-full-zh.so", InstallManifest.DEFAULT.assetNameFor(PluginEdition.FULL))
        assertEquals("libzve10plugin-lite-zh.so", InstallManifest.DEFAULT.assetNameFor(PluginEdition.LITE))
        assertEquals("v1.0.10 中文精简版", PluginRelease("v1.0.10", 123, "a".repeat(64), null, PluginEdition.LITE).label)
        assertTrue(PluginRelease("custom.so", 123, "a".repeat(64), null, PluginEdition.CUSTOM).label.contains("自选定制版"))

        val validSo = ByteArray(128).apply {
            this[0] = 0x7f; this[1] = 0x45; this[2] = 0x4c; this[3] = 0x46
            this[4] = 1; this[5] = 1; this[6] = 1
            this[16] = 3; this[18] = 40; this[39] = 5 // ARMv7 soft-float EABI5
        }
        val (_, rawMeta) = CustomPluginStore.validateAndExtract(validSo, "my-custom.so")
        assertEquals("my-custom.so", rawMeta.fileName)
        assertEquals(sha256Hex(validSo), rawMeta.sha256)

        // Nested zip (simulating GitHub Actions Custom Plugin Build artifact download)
        fun zipSingle(entryName: String, content: ByteArray): ByteArray {
            val baos = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry(entryName))
                zos.write(content)
                zos.closeEntry()
            }
            return baos.toByteArray()
        }
        val innerZip = zipSingle("libzve10plugin-custom-zh.so", validSo)
        val outerZip = zipSingle("zve10-plugin-custom-zh.zip", innerZip)
        val (extracted, zipMeta) = CustomPluginStore.validateAndExtract(outerZip, "artifact.zip")
        assertEquals("libzve10plugin-custom-zh.so", zipMeta.fileName)
        assertEquals(sha256Hex(validSo), sha256Hex(extracted))

        // Hard-float ELF inside zip must be rejected by ElfAbiVerifier
        val hardFloat = validSo.copyOf().apply { this[37] = 0x04 } // EF_ARM_ABI_FLOAT_HARD
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) {
            CustomPluginStore.validateAndExtract(zipSingle("libzve10plugin.so", hardFloat), "bad.zip")
        }
    }

    @Test
    fun kemcoWarmModeEnforcesStrictOneBytePatchAndRejectsMalformedFiles() {
        val stock = "foo=bar\r\nwarm.mode=2\r\nother=1\r\n".toByteArray(Charsets.US_ASCII)
        val (cur, off) = KemcoWarmMode.parse(stock)
        assertEquals('2', cur)
        assertEquals('2'.code.toByte(), stock[off])

        val cold = KemcoWarmMode.patch(stock, '0')
        assertEquals(stock.size, cold.size)
        assertEquals(1, stock.indices.count { stock[it] != cold[it] })
        assertEquals("foo=bar\r\nwarm.mode=0\r\nother=1\r\n", cold.toString(Charsets.US_ASCII))

        // Round-trip back to stock warm.mode=2 matches original byte-for-byte
        val restored = KemcoWarmMode.patch(cold, '2')
        assertTrue(stock.contentEquals(restored))

        // Reject missing, duplicate, multi-char, or unsupported warm.mode values
        for (bad in listOf(
            "foo=bar\n",
            "warm.mode=2\nwarm.mode=2\n",
            "warm.mode=1\n",
            "warm.mode=20\n",
            "warm.mode= 2\n"
        )) {
            org.junit.Assert.assertThrows(LinkError::class.java) {
                KemcoWarmMode.patch(bad.toByteArray(Charsets.US_ASCII), '0')
            }
        }
    }

    @Test
    fun sdAssetManagerValidatesHeadersAndFallsBackAcrossMirrors() {
        fun makeValidPose(count: Int = 5): ByteArray {
            val b = ByteArray(64)
            ("ZPPOS01".toByteArray(Charsets.US_ASCII) + byteArrayOf(0)).copyInto(b, 0)
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(8, 1)      // version = 1
            bb.putShort(12, count.toShort())
            bb.putShort(14, 640) // width = 640
            bb.putShort(16, 480) // height = 480
            val crc = java.util.zip.CRC32().apply { update(b, 0, 28) }.value.toInt()
            bb.putInt(28, crc)
            return b
        }

        val validLut = "ZPLOOK01".toByteArray(Charsets.US_ASCII) + ByteArray(64)
        val validPose = makeValidPose(15)
        val badCrcPose = validPose.copyOf().apply { this[28] = (this[28].toInt() xor 0xff).toByte() }
        val validPng = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47) + ByteArray(64)
        val htmlErr = "<html><body>502 Bad Gateway</body></html>".toByteArray(Charsets.UTF_8)

        // Valid headers pass
        SdAssetManager.validateBytes(SdAssetKind.LUT, "demo.zplook", validLut)
        SdAssetManager.validateBytes(SdAssetKind.POSE, "demo.zppose", validPose)
        SdAssetManager.validateBytes(SdAssetKind.POSE, "demo.png", validPng)

        // Browser/WeChat ".bin" renamed files auto-normalize to clean .zppose / .zplook via magic bytes
        assertEquals("demo.zppose", SdAssetManager.validateAndNormalizeName(SdAssetKind.POSE, "demo.zppose.bin", validPose))
        assertEquals("bundle.zppose", SdAssetManager.validateAndNormalizeName(SdAssetKind.POSE, "bundle.bin", validPose))
        assertEquals("look.zplook", SdAssetManager.validateAndNormalizeName(SdAssetKind.LUT, "look.zplook.txt", validLut))

        // ZIP extraction pulls valid .zppose and skips junk
        val zipOut = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("folder/new_pose.zppose.bin"))
            zos.write(validPose)
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("__MACOSX/._new_pose.zppose"))
            zos.write(htmlErr)
            zos.closeEntry()
        }
        val extracted = SdAssetManager.extractAssetsFromZip(SdAssetKind.POSE, zipOut.toByteArray())
        assertEquals(1, extracted.size)
        assertEquals("new_pose.zppose", extracted.first().first)

        // Bundled default_sd_assets.json parses cleanly with 18 live poses and zero deleted starter-* packs
        val catalogRaw = java.io.File("src/main/assets/default_sd_assets.json").readText(Charsets.UTF_8)
        val parsedCatalog = SdAssetManager.parseCatalogJson(catalogRaw, "测试清单")
        assertTrue(parsedCatalog.poses.size >= 18)
        assertTrue(parsedCatalog.poses.none { it.id.startsWith("starter-") })
        assertTrue(parsedCatalog.luts.size >= 3)

        // Corrupt / bad CRC32 / HTML / wrong extension rejected
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) {
            SdAssetManager.validateBytes(SdAssetKind.POSE, "badcrc.zppose", badCrcPose)
        }
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) {
            SdAssetManager.validateBytes(SdAssetKind.LUT, "demo.zplook", htmlErr)
        }
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) {
            SdAssetManager.validateBytes(SdAssetKind.POSE, "demo.zppose", htmlErr)
        }
        org.junit.Assert.assertThrows(ReleaseProblem::class.java) {
            SdAssetManager.validateBytes(SdAssetKind.LUT, "wrong.bin", validLut)
        }

        // Mirror fallback rejects corrupted mirror response and succeeds on healthy mirror
        fun fakeConn(u: java.net.URL, code: Int, body: ByteArray): javax.net.ssl.HttpsURLConnection =
            object : javax.net.ssl.HttpsURLConnection(u) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getCipherSuite() = "TLS_AES_128_GCM_SHA256"
                override fun getLocalCertificates() = null
                override fun getServerCertificates() = null
                override fun getResponseCode() = code
                override fun getInputStream() = java.io.ByteArrayInputStream(body)
            }

        val pack = SdAssetManager.OFFICIAL_POSE_PACKS.first()
        val hits = mutableListOf<String>()
        val (bytes, via) = SdAssetManager.downloadPack(
            pack = pack,
            mode = DownloadMode.MIRROR_FIRST,
            customMirror = "https://bad-mirror.example/"
        ) { u ->
            hits.add(u.toString())
            when {
                u.toString().startsWith("https://bad-mirror.example/") -> fakeConn(u, 200, htmlErr)
                u.toString().startsWith("https://ghfast.top/") -> fakeConn(u, 200, validPose)
                else -> fakeConn(u, 502, ByteArray(0))
            }
        }
        assertTrue(bytes.contentEquals(validPose))
        assertEquals("ghfast.top", via)
        assertTrue(hits.first().startsWith("https://bad-mirror.example/"))
    }

    @Test
    fun manualEjectModeToleratesBackgroundSettingsAndResumesAfterUnmount() = kotlinx.coroutines.runBlocking {
        val node = Node("/dev/bus/usb/001/004", MSC)
        var now = 1000L
        var inFront = true
        var mounted = true
        val fakeMsc = object : Port {
            override fun supported() = true
            override fun devices() = listOf(node)
            override fun granted(n: Node) = n == node
            override fun request(n: Node) = object : Ticket { override val answered = true; override fun close() {} }
            override suspend fun inspect(n: Node, log: (String) -> Unit) {}
            override fun openProbe(n: Node): ProbeLink = error("unused")
        }
        val fakeSenser = object : SenserPort {
            override fun supported() = true
            override fun singleTarget(): Node? = null
            override fun allCount() = 1
            override fun granted(n: Node) = false
            override fun request(n: Node) = object : Ticket { override val answered = true; override fun close() {} }
            override fun openService(n: Node, log: (String) -> Unit): SenserHandle = error("unused")
        }
        val unusedBridge = object : Bridge {
            override suspend fun authorize(log: (String) -> Unit) = error("must not call Shizuku")
            override suspend fun listing() = ""
            override suspend fun bindDisk(n: Node, t: Target) {}
            override suspend fun counters(t: Target) = emptyList<Long>()
            override suspend fun eject(t: Target, finalGuard: () -> Unit) {}
            override fun checkSession() {}
        }

        // Case 1: User switches to background (Settings -> Storage), unmounts SD card, then returns to foreground
        val logs = mutableListOf<String>()
        val run1 = InstallRun(
            action = RunAction.INSPECT,
            bridge = unusedBridge,
            mscPort = fakeMsc,
            senserPort = fakeSenser,
            local = {
                if (mounted) listOf(LocalVolume("AABB-1234", true, "mounted", false, false))
                else listOf(LocalVolume("AABB-1234", true, "unmounted", false, false))
            },
            listen = { error("unused") },
            loadPlugin = { error("unused") },
            keys = SenserKeys(List(3) { ByteArray(20) }, List(3) { ByteArray(32) }),
            payload = ByteArray(0),
            catalog = VersionCatalog.parse(""),
            manualEject = true,
            front = { inFront },
            clock = { now },
            pause = { ms ->
                now += ms
                if (now in 1500L..2500L) inFront = false // user went to Settings
                if (now >= 2200L) mounted = false        // user tapped Eject
                if (now >= 2800L) inFront = true         // user returned to app
            },
            emit = { ui -> logs.clear(); logs.addAll(ui.logs) }
        )
        run1.waitManualEject(node)
        assertTrue(logs.any { "手动弹出复核通过" in it })

        // Case 2: OEM hides external volumes -> after 4.5s button becomes enabled, manual confirm proceeds
        var now2 = 1000L
        var sawCanProceed = false
        lateinit var run2: InstallRun
        run2 = InstallRun(
            action = RunAction.INSPECT,
            bridge = unusedBridge,
            mscPort = fakeMsc,
            senserPort = fakeSenser,
            local = { emptyList() },
            listen = { error("unused") },
            loadPlugin = { error("unused") },
            keys = SenserKeys(List(3) { ByteArray(20) }, List(3) { ByteArray(32) }),
            payload = ByteArray(0),
            catalog = VersionCatalog.parse(""),
            manualEject = true,
            front = { true },
            clock = { now2 },
            pause = { ms -> now2 += ms },
            emit = { ui ->
                if (ui.manualEjectCanProceed && !sawCanProceed) {
                    sawCanProceed = true
                    run2.confirmManualEject()
                }
            }
        )
        run2.waitManualEject(node)
        assertTrue(sawCanProceed)
        assertTrue(now2 >= 5500L)
    }

    @Test
    fun identifyVolumeHandlesTransientAndPersistentMultiVolumeSafely() = kotlinx.coroutines.runBlocking {
        val node = Node("/dev/bus/usb/001/005", MSC)
        val singleRow = "public:8,97 mounted AABB-1234\n"
        val multiRow = "public:8,97 mounted AABB-1234\npublic:8,113 mounted_ro 1111-2222\n"
        val singleLocal = listOf(LocalVolume("AABB-1234", true, "mounted", false, false))
        val multiLocal = listOf(
            LocalVolume("AABB-1234", true, "mounted", false, false),
            LocalVolume("1111-2222", true, "mounted_ro", false, false)
        )
        val fakeMsc = object : Port {
            override fun supported() = true
            override fun devices() = listOf(node)
            override fun granted(n: Node) = n == node
            override fun request(n: Node) = object : Ticket { override val answered = true; override fun close() {} }
            override suspend fun inspect(n: Node, log: (String) -> Unit) {}
            override fun openProbe(n: Node): ProbeLink = error("unused")
        }
        val fakeSenser = object : SenserPort {
            override fun supported() = true
            override fun singleTarget(): Node? = null
            override fun allCount() = 1
            override fun granted(n: Node) = false
            override fun request(n: Node) = object : Ticket { override val answered = true; override fun close() {} }
            override fun openService(n: Node, log: (String) -> Unit): SenserHandle = error("unused")
        }

        // Case 1: Transient dual volume clears within 1s -> recovers cleanly
        var now1 = 1000L
        val bridge1 = object : Bridge {
            override suspend fun authorize(log: (String) -> Unit) = 2000
            override suspend fun listing() = if (now1 < 1800L) multiRow else singleRow
            override suspend fun bindDisk(n: Node, t: Target) {}
            override suspend fun counters(t: Target) = emptyList<Long>()
            override suspend fun eject(t: Target, finalGuard: () -> Unit) {}
            override fun checkSession() {}
        }
        val run1 = InstallRun(
            action = RunAction.INSPECT,
            bridge = bridge1,
            mscPort = fakeMsc,
            senserPort = fakeSenser,
            local = { if (now1 < 1800L) multiLocal else singleLocal },
            listen = { error("unused") },
            loadPlugin = { error("unused") },
            keys = SenserKeys(List(3) { ByteArray(20) }, List(3) { ByteArray(32) }),
            payload = ByteArray(0),
            catalog = VersionCatalog.parse(""),
            front = { true },
            clock = { now1 },
            pause = { ms -> now1 += ms },
            emit = {}
        )
        val matched = run1.identifyVolume(node)
        assertEquals("public:8,97", matched.id)

        // Case 2: Persistent multi-LUN volume >= 2.5s -> fails closed with redacted diagnostic & guidance
        var now2 = 1000L
        val logs2 = mutableListOf<String>()
        val bridge2 = object : Bridge {
            override suspend fun authorize(log: (String) -> Unit) = 2000
            override suspend fun listing() = multiRow
            override suspend fun bindDisk(n: Node, t: Target) {}
            override suspend fun counters(t: Target) = emptyList<Long>()
            override suspend fun eject(t: Target, finalGuard: () -> Unit) {}
            override fun checkSession() {}
        }
        val run2 = InstallRun(
            action = RunAction.INSPECT,
            bridge = bridge2,
            mscPort = fakeMsc,
            senserPort = fakeSenser,
            local = { multiLocal },
            listen = { error("unused") },
            loadPlugin = { error("unused") },
            keys = SenserKeys(List(3) { ByteArray(20) }, List(3) { ByteArray(32) }),
            payload = ByteArray(0),
            catalog = VersionCatalog.parse(""),
            front = { true },
            clock = { now2 },
            pause = { ms -> now2 += ms },
            emit = { ui -> logs2.clear(); logs2.addAll(ui.logs) }
        )
        val err = try {
            run2.identifyVolume(node)
            null
        } catch (e: LinkError) { e }
        assertTrue(err != null && err.message == "发现多条存储记录")
        assertTrue(logs2.any { "多盘/多LUN" in it })

        // FailureGuide dedicated multi-volume advice
        val guide = FailureGuide.build(
            InstallMode.SHIZUKU, Phase.VOLUME, "发现多条存储记录", "",
            false, false, false, "OPPO PKB110"
        )
        assertTrue(guide.headline.contains("多条外接存储记录"))
        assertTrue(guide.steps.any { "USB LUN" in it })
        assertTrue(guide.steps.any { "OPPO" in it })
    }
}
