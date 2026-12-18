package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class ResultStateTest {
    private val result=CheckUi(phase=Phase.PASSED,title="ADB · ZV-E10 · 固件 2.03",
        camera=CameraInfo("ZV-E10","2.03"),storageLine="正在处理",
        phonePlugin="手机插件缓存 · v1.0.7 中文完整版 · 首次下载完成 · 校验通过")

    @Test fun supportIsBoundToModelAndTwoVerifiedVersions() {
        for(v in listOf("2.02","2.03"))
            assertEquals("固件在项目支持范围内",result.copy(camera=CameraInfo("ZV-E10",v)).compatibilityLine)
        for(v in listOf("2.01","2.04","3.00","2.3","2.03 "))
            assertEquals("固件不在项目已验证范围内",result.copy(camera=CameraInfo("ZV-E10",v)).compatibilityLine)
        assertEquals("机型不在项目支持范围内",result.copy(camera=CameraInfo("ZV-E10M2","2.03")).compatibilityLine)
        for(phase in Phase.entries.filterNot { it in setOf(Phase.PASSED,Phase.FINISH,Phase.FINISH_EJECT,Phase.FINISH_VERIFY) })
            assertNull(result.copy(phase=phase).compatibilityLine)
    }
    @Test fun releaseAndLaterRemountNeverImplyInstallReadiness() {
        val obs=ResultObserver()
        fun vol(s:String)=storageAdvice(listOf(LocalVolume("ABCD-1234",true,s)))
        val checking=obs.sample(result,UsbObservation.STORAGE_GRANTED,vol("checking"))
        val mounted=obs.sample(checking,UsbObservation.STORAGE_GRANTED,vol("mounted"))
        assertTrue(mounted.storageLine!!.contains("重新挂载"))
        assertSame(mounted,obs.sample(mounted,UsbObservation.STORAGE_GRANTED,vol("mounted")))
        val after=obs.sample(mounted,UsbObservation.SERVICE_NEEDS_GRANT,storageAdvice(emptyList()))
        val msg=after.reportText()
        assertTrue(msg.contains("0336") && msg.contains("未授权"))
        assertTrue(msg.contains("机内插件版本未知") && msg.contains("手机插件缓存 · v1.0.7"))
        assertFalse("可刷入" in msg || "安装成功" in msg || "ABCD-1234" in msg)
        assertEquals("ADB · ZV-E10 · 固件 2.03",msg.lines().first())
    }
    @Test fun stableReportRemainsBoundedAndNeverChangesDuringNewCheck() {
        val obs=ResultObserver()
        var ui=result
        repeat(75) { ui=obs.sample(ui,UsbObservation.ABSENT,"state $it") }
        assertTrue(ui.logs.size<=13)
        assertEquals("state 74",ui.storageLine)
        val running=ui.copy(phase=Phase.VOLUME)
        assertSame(running,obs.sample(running,UsbObservation.SERVICE_GRANTED,"other"))
    }
    @Test fun storageAdviceConservativeOnUnknownAndMultipleVolumes() {
        val card=LocalVolume("ABCD-1234",true,"mounted_ro")
        assertTrue("安全弹出" in storageAdvice(listOf(card)))
        assertTrue("请保持接线" in storageAdvice(listOf(card.copy(state="ejecting"))))
        assertTrue("勿直接拔线" in storageAdvice(listOf(card,card)))
        assertTrue("勿直接拔线" in storageAdvice(null))
    }
}
