package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class ScsiTableTest {
    private val disk=ScsiDisk("8:97","sdg1","8:96","sdg")
    private val before=mapOf("8:0" to "sda","8:1" to "sda1","259:32" to "sda16")
    private val camera=mapOf("8:96" to "sdg","8:97" to "sdg1")
    private val after=before+camera
    private val row="8 97 31267840 sdg1"
    private fun stats(n:Int)=List(n) { it.toString() }.joinToString(" ")

    @Test fun mapsCanonicalScsiBlocksAndPartitionsOnly() {
        assertEquals(disk,ScsiTable.expected("8:97"))
        assertEquals(ScsiDisk("8:96","sdg","8:96","sdg"),ScsiTable.expected("8:96"))
        for((key,name) in mapOf("8:0" to "sda","8:255" to "sdp15","65:0" to "sdq",
            "65:159" to "sdz15","65:160" to "sdaa","71:255" to "sddx15",
            "128:0" to "sddy","135:255" to "sdiv15"))
            assertEquals(name,ScsiTable.expected(key)?.part)
        for(key in listOf("8:256","259:0","179:1","64:0","72:0","127:0","136:0",
            "08:97","8:097","8:97 ","8 97","8,97","8:97\n","8:+1","8:-1","8:９７"))
            assertNull(ScsiTable.expected(key))
    }

    @Test fun parsesBothTablesWithHighUnrelatedDevices() {
        val partitions=" 8   0  1234 sda\r\n8\t1\t42\tsda1\r\n259 32 999 sda16\r\n"+
            " 8  96  31267841   sdg \r\n$row\r\n"
        assertEquals(after,ScsiTable.parse(partitions,false))
        for(n in listOf(11,15,17)) {
            val text=after.entries.joinToString("\n") { (addr,name) ->
                "  "+addr.replace(':',' ')+"\t"+name+"  "+stats(n)
            }
            assertEquals(after,ScsiTable.parse(text,true))
        }
        assertEquals(mapOf("4095:1048575" to "sdabc255"),
            ScsiTable.parse("4095 1048575 123456 sdabc255",false))
    }

    @Test fun rejectsMalformedRowsDuplicateNumbersAndDuplicateNames() {
        for(raw in listOf("","\n"," ","\n$row","$row\n\n","$row\n$row","$row\n8 97 25 sdh1",
            "$row\n259 3 123 sdg1","$row\nwarning","$row extra","$row\u0000","$row\r",
            "08 97 12 sdg1","8 097 12 sdg1","8 97 -1 sdg1","8 97 123 sdg01","8 97 123 sdg0",
            "8 97 123 sdg256","8 97 123 ../sdg1","8 97 123 nvme0n1","8 97 123 sdAB",
            "0 97 123 sdg1","4096 0 123 sdg","8 1048576 123 sdg","8 97 ١٢٣ sdg1"))
            assertNull(raw,ScsiTable.parse(raw,false))
        val statsLine="8 97 sdg1 "+stats(11)
        for(raw in listOf("8 97 sdg1 "+stats(10), "8 97 sdg1 "+stats(12), statsLine+" -1",
            statsLine.replace(" 10"," +1"), statsLine.replace(" 10"," 18446744073709551616"),
            statsLine+"\n"+statsLine, row))
            assertNull(ScsiTable.parse(raw,true))
        assertNull(ScsiTable.parse(statsLine,false))
    }

    @Test fun requiresBothMatchingNamesAndAUniquePartition() {
        assertTrue(ScsiTable.confirms(after,disk))
        assertTrue(ScsiTable.confirms(after+("259:41" to "sdga1"),disk))
        for(bad in listOf(after-"8:96",after-"8:97",after+("8:96" to "sdh"),
            after+("8:97" to "sdg2"),after+("8:98" to "sdg2"),after+("259:8" to "sdg16"),
            after+("259:8" to "sdg1")))
            assertFalse(ScsiTable.confirms(bad,disk))
        assertFalse(ScsiTable.confirms(after,disk.copy(part="sdg2")))
    }

    @Test fun exactDeltaExcludesReusedDevicesDisappearanceOrSecondDisk() {
        assertTrue(ScsiTable.newDisk(before,after,disk))
        assertFalse(ScsiTable.newDisk(after,after,disk))
        assertFalse(ScsiTable.newDisk(before+("8:96" to "sdg"),after,disk))
        assertFalse(ScsiTable.newDisk(before,after-"8:1",disk))
        assertFalse(ScsiTable.newDisk(before,after+("8:1" to "sdb1"),disk))
        assertFalse(ScsiTable.newDisk(before,after+("8:112" to "sdh"),disk))
        assertFalse(ScsiTable.newDisk(before,after+("8:98" to "sdg2"),disk))
    }

    @Test fun unpartitionedDiskIsOneRowOnly() {
        val whole=requireNotNull(ScsiTable.expected("8:96"))
        assertTrue(ScsiTable.newDisk(before,after-"8:97",whole))
        assertFalse(ScsiTable.newDisk(before,after,whole))
    }
}
