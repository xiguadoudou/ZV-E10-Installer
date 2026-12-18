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
}
