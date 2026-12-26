package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class StorageDiagnosisTest {
    private val row="public:8,17 mounted DEAF-BEEF"
    private val local=LocalVolume("deaf-beef",true,"mounted")
    private val both=listOf(local)

    @Test fun differentiatesWhichSideDisappearedAndNeverPrintsIdentifiers() {
        val cases=listOf(
            Pairing.diagnose("",emptyList()),
            Pairing.diagnose("",both),
            Pairing.diagnose(row,emptyList()),
            Pairing.diagnose(row,both),
            Pairing.diagnose(row,listOf(local.copy(uuid="1111-2222"))),
            Pairing.diagnose(row,listOf(local.copy(uuid=null))),
            Pairing.diagnose(row,listOf(local.copy(emulated=true))),
            Pairing.diagnose(row.replace("8,17","179,1"),both),
            Pairing.diagnose(row.replace("mounted","mounted_ro"),both),
            Pairing.diagnose("secret_error_output",both),
            Pairing.diagnose(row.replace("mounted","secret_status"),both),
            Pairing.diagnose(row+"\n"+row,both)
        )
        assertEquals(cases.size,cases.distinctBy { it.reason }.size)
        assertTrue(cases[1].reason.contains("Shizuku"))
        assertTrue(cases[2].reason.contains("Android"))
        assertTrue(cases[3].line.contains("UUID 一致"))
        for(result in cases) for(secret in listOf("DEAF-BEEF","public:","1111-2222","secret_","8,17","179,1")) {
            assertFalse(result.toString().contains(secret,ignoreCase=true))
        }
    }
    @Test fun onlyKnownInternalRowsCanBeRemoved() {
        val start="private mounted null\nemulated;0 mounted null\n"
        assertEquals("",Pairing.publicRows(start))
        assertEquals(row,Pairing.publicRows(start+row))
        assertNull(Pairing.publicRows("unexpected mounted null\n"+row))
        assertNull(Pairing.publicRows("error\n"+row))
        assertNull(Pairing.publicRows(""))
        val two=Pairing.publicRows(start+row+"\n"+row)
        assertNotNull(two)
        assertNull(Pairing.match(requireNotNull(two),both))
    }
    @Test fun lastGuardRequiresSameModeAndExternalDevice() {
        val ro=Target("public:8,17","DEAF-BEEF","mounted_ro")
        val card=local.copy(state="mounted_ro")
        assertTrue(Pairing.pinned(ro,listOf(card)))
        assertFalse(Pairing.pinned(ro,both))
        assertFalse(Pairing.pinned(ro,listOf(card.copy(primary=true))))
        assertFalse(Pairing.pinned(ro,listOf(card.copy(emulated=true))))
        assertFalse(Pairing.pinned(ro,listOf(card.copy(removable=false))))
        assertFalse(Pairing.pinned(ro,listOf(card.copy(uuid="CAFE-BABE"))))
    }
    @Test fun multiVolumeDiagnosisDistinguishesMultiLunDualPartitionAndDuplicateWithoutLeakingIds() {
        val multiLun=Pairing.diagnose(
            "public:8,97 mounted DEAF-BEEF\npublic:8,113 mounted_ro 1111-2222",
            listOf(local,local.copy(state="mounted_ro",uuid="1111-2222"))
        )
        assertEquals("发现多条存储记录",multiLun.reason)
        assertTrue(multiLun.line,multiLun.line.contains("多盘/多LUN"))
        assertTrue(multiLun.guidance.contains("USB LUN"))

        val dualPart=Pairing.diagnose(
            "public:8,97 mounted DEAF-BEEF\npublic:8,98 mounted 1111-2222",
            listOf(local,local.copy(uuid="1111-2222"))
        )
        assertEquals("发现多条存储记录",dualPart.reason)
        assertTrue(dualPart.line,dualPart.line.contains("同盘多分区"))
        assertTrue(dualPart.guidance.contains("格式化"))

        val dup=Pairing.diagnose(
            "public:8,97 mounted DEAF-BEEF\npublic:8,97 mounted DEAF-BEEF",
            listOf(local,local)
        )
        assertTrue(dup.line,dup.line.contains("重复卷条目"))

        for(res in listOf(multiLun,dualPart,dup)) {
            for(secret in listOf("DEAF-BEEF","1111-2222","public:","8,97","8,98","8,113")) {
                assertFalse(res.toString().contains(secret,ignoreCase=true))
            }
        }
    }
}
