package com.zve10.szcheck

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DiskBindingTest {
    private val node=Node("/dev/bus/usb/001/003",MSC)
    private val target=Target("public:259,42","BCDE-8731",needsProof=true)
    private val block="../../devices/platform/soc/usb1/1-1/1-1:1.0/host2/target2:0:0/2:0:0:0/block/sdb/sdb1"
    private var mount="162 54 259:42 / /mnt/media_rw/BCDE-8731 rw - vfat /dev/block/vold/public:259,42 rw\n"
    private var attrs="1\n3\n054c\n0d95\n"
    private var blockLink=block
    private val logs=mutableListOf<String>()
    private val disk=DiskBinding({ args ->
        when {
            args.last()=="/proc/self/mountinfo" -> mount
            args.last()=="/sys/dev/block/259:42" -> blockLink
            args.last()=="/sys/dev/char/189:2" -> ""
            args.last()=="/sys/bus/usb/devices/1-1/idProduct" -> attrs
            args.last()=="/sys/class/block/sdb/stat" -> ""
            args.last()=="/proc/diskstats" -> "8 16 sdb 0 1 2 3 4 5 6 7 0 9 10\n"
            else -> error("unexpected read")
        }
    },{ "" },{ logs.add(it) })

    @Test fun exactUsbAttributesAndActualDiskStatsWhenCharLinkUnavailable() = runBlocking {
        disk.bind(node,target)
        assertEquals(11,disk.counters(target).size)
        disk.bind(node,target)
        disk.requireVerified(target)
        assertFalse(logs.any { it.contains(target.uuid) || it.contains("devices/") || "sdb" in it })
    }
    @Test fun missingAccessOrDifferentAddressCannotBeTakenAsProof() = runBlocking {
        for(value in listOf("","1\n4\n054c\n0d95\n","1\n3\n054c\n0336\n","1\n3\nabcd\n0d95\n")) {
            attrs=value
            assertTrue(runCatching { disk.bind(node,target) }.isFailure)
            assertThrows(LinkError::class.java) { disk.requireVerified(target) }
        }
        blockLink=""
        assertTrue(runCatching { disk.bind(node,target) }.isFailure)
    }
    @Test fun conflictingOrSwappedEvidenceCannotRearmTheOperation() = runBlocking {
        repeat(2) { disk.bind(node,target) }
        val old=mount
        for(value in listOf(old+old,old.replace("259:42","259:2"),
            old.replace(target.uuid,"FF12-0000"),old.replace(target.id,"public:8,1"))) {
            mount=value
            assertTrue(runCatching { disk.bind(node,target) }.isFailure)
            assertThrows(LinkError::class.java) { disk.requireVerified(target) }
        }
    }
    @Test fun unknownIdentifiersAreMaskedAndCannotBeUsedAsPaths() {
        fun line(id:String) = id+" mounted "+target.uuid
        val card=listOf(LocalVolume(target.uuid,true,"mounted"))
        for(id in listOf("public:../dev","public:8,1;id","private:8,1","disk:8,1","public:\u0000")) {
            assertNull(Pairing.candidate(line(id),card))
            assertTrue(Pairing.unsupportedMountedId(line(id),card))
        }
        val alias="public:PhoneSecret_880140"
        val detail=Pairing.describeId(line(alias))
        assertFalse("PhoneSecret" in detail || "880140" in detail || target.uuid in detail)
        assertEquals("主次号 259:42",Pairing.describeId(line(target.id)))
        assertNull(Pairing.address("public:4096,1"))
        assertNull(Pairing.address("public:259,1048576"))
        assertNotNull(Pairing.candidate(line(target.id),card))
        assertFalse(Pairing.unchanged(target,line("public:259,43"),card))
    }
}
