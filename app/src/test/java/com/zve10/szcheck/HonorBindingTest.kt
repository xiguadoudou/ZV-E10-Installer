package com.zve10.szcheck

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The numeric shape, state and mount address match the phone report. All other records are synthetic. */
class HonorBindingTest {
    private val node=Node("/dev/bus/usb/001/003",MSC)
    private val target=Target("public:8:97","AABB-1234")
    private val initial="8 0 10000000 sda\n8 1 10240 sda1\n"
    private val expected="8 96 600000 sdg\n8 97 590000 sdg1\n"
    private val original="11 7 8:97 / /mnt/media_rw/AABB-1234 rw - vfat /dev/block/vold/public:8:97 rw"
    private class Rig {
        var parts=""
        var stats=""
        var disks:String?=""
        var mount=""
        var report=""
        var partLink=""
        var usbLink=""
        var log=mutableListOf<String>()
        val binding=DiskBinding({ a ->
            when(a.last()){
                "/proc/partitions" -> parts
                "/proc/diskstats" -> stats
                "/proc/self/mountinfo" -> mount
                "/sys/class/block/sdg1" -> partLink
                "/sys/dev/char/189:2" -> usbLink
                else -> ""
            }
        },{report},{log.add(it)},{disks})
    }
    private suspend fun attach(): Rig {
        val r=Rig()
        r.parts=initial
        r.binding.prepare()
        r.parts+=expected
        r.disks="disk:8:96\n"
        r.mount=original
        return r
    }
    @Test fun hiddenLinksRequireCountersEvenAfterTwoDiskChecks() = runBlocking<Unit> {
        val r=attach()
        repeat(2) { r.binding.bind(node,target) }
        r.binding.requireVerified(target)
        assertTrue(runCatching { r.binding.counters(target) }.isFailure)
        assertTrue(r.log.any { "唯一新增匹配" in it })
        assertTrue(r.log.none { target.uuid in it || "/mnt/" in it })
    }
    @Test fun badMappingOrExtraDiskBlocksBeforeAnyRequest() = runBlocking<Unit> {
        val cases=listOf<Rig.()->Unit>(
            { disks="disk:8:80" },{ disks="disk:8:96\ndisk:8:112" },{ disks=null },
            { disks="" },{ mount=original.replace("8:97","8:81") },
            { parts=initial },{ parts+="8 98 12 sdg2\n" },{ parts+="8 112 45 sdh\n" },
            { parts=parts.replace("sdg1","sdf1") },{ parts="" },
            { report="Disks:\n  DiskInfo{disk:8:96}:\n    flags=SD size=17 label=ABC\nVolumes:\n  VolumeInfo{public:8:97}:\n    type=PUBLIC diskId=disk:8:96 state=MOUNTED\n    fsUuid=AABB-1234\nRecords:" }
        )
        cases.forEachIndexed { i,change ->
            val r=attach().apply(change)
            assertTrue("case $i",runCatching { r.binding.bind(node,target) }.isFailure)
            assertThrows(LinkError::class.java){r.binding.requireVerified(target)}
        }
    }
    @Test fun anotherUsbAncestorCannotBeReplacedByTheDelta() = runBlocking<Unit> {
        val r=attach()
        r.partLink="../../devices/platform/usb1/1-1/1-1:1.0/host2/target2:0:0/2:0:0:0/block/sdg/sdg1"
        r.usbLink="../../devices/platform/usb1/1-1"
        r.binding.bind(node,target)
        r.usbLink="../../devices/platform/usb1/1-2"
        assertTrue(runCatching { r.binding.bind(node,target) }.isFailure)
        assertThrows(LinkError::class.java){r.binding.requireVerified(target)}
    }
    @Test fun existingDiskIsNeverAValidBaseline() = runBlocking<Unit> {
        val r=Rig()
        r.disks="disk:8:96"
        assertTrue(runCatching { r.binding.prepare() }.isFailure)
        assertThrows(LinkError::class.java){r.binding.requireVerified(target)}
    }
}
