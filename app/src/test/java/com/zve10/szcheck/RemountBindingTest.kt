package com.zve10.szcheck

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Synthetic phone records. No physical USB connection or storage operation is used. */
class RemountBindingTest {
    private val node=Node("/dev/bus/usb/001/003",MSC)
    private val original=Target("public:8:97","AABB-1234")
    private val changed=Target("public:8,113","aabb-1234")

    private class Rig {
        var target:Target?=null
        var host=2
        var ancestor="platform/soc"
        var usbPort="1-1"
        var nodeProof=true
        var attributes=false
        var blockProof=true
        var extraDisk=false
        var sysCounters=false
        var width=17
        var cancelRead=false
        var baselines=0
        val logs=mutableListOf<String>()
        private val disk get()=target?.let { ScsiTable.expected(Pairing.address(it.id)!!)!! }
        private val stats get()=List(width) { "0" }.joinToString(" ")
        private fun row(address:String,name:String,proc:Boolean):String =
            address.replace(':',' ') + if(proc) " $name $stats\n" else " 8192 $name\n"

        private fun series(proc:Boolean):String {
            if(sysCounters && proc) return ""
            val before=row("8:0","sda",proc)
            val d=disk ?: return before
            return before+row(d.whole,d.name,proc)+row(d.address,d.part,proc)+
                (if(extraDisk) row("8:128","sdi",proc) else "")
        }

        val binding=DiskBinding({ args ->
            if(cancelRead) throw CancellationException("read cancelled")
            val path=args.last()
            val d=disk
            val t=target
            val usb="../../devices/$ancestor/usb1/$usbPort"
            when {
                path=="/proc/partitions" -> series(false)
                path=="/proc/diskstats" && "sd[a-z]" in args[2] -> series(true)
                path=="/proc/diskstats" && d!=null && !sysCounters -> row(d.whole,d.name,true)
                path=="/proc/self/mountinfo" && d!=null && t!=null -> {
                    val mode=if(t.state=="mounted_ro") "ro" else "rw"
                    "11 7 ${d.address} / /mnt/media_rw/${t.uuid} $mode - vfat /dev/block/vold/${t.id} $mode"
                }
                d!=null && path=="/sys/class/block/${d.part}" && blockProof ->
                    "$usb/$usbPort:1.0/host$host/target$host:0:0/$host:0:0:0/block/${d.name}/${d.part}"
                path=="/sys/dev/char/189:2" && nodeProof -> usb
                path=="/sys/bus/usb/devices/$usbPort/idProduct" && attributes -> "1\n3\n054c\n0d95\n"
                d!=null && path=="/sys/class/block/${d.name}/stat" && sysCounters -> stats
                else -> ""
            }
        },{ "" },{ logs.add(it) },{
            val d=disk
            if(d==null) { baselines++; "" } else "disk:${d.whole}\n"
        })
    }

    private suspend fun verified(t:Target=original,setup:Rig.()->Unit={}):Rig {
        val r=Rig().apply(setup)
        r.binding.prepare()
        r.target=t
        repeat(2) { r.binding.bind(node,t) }
        r.binding.requireVerified(t)
        return r
    }

    private suspend fun reject(block:suspend ()->Unit) {
        val e=runCatching { block() }.exceptionOrNull()
        assertTrue("expected a rejected binding, got $e",e is LinkError)
    }

    private suspend fun stopped(r:Rig) {
        for(t in listOf(original,changed)) {
            reject { r.binding.requireVerified(t) }
            reject { r.binding.counters(t) }
        }
        // Even good records after a failed transition cannot enable another attempt.
        r.target=original
        reject { r.binding.bindRemount(node,original,original) }
        reject { r.binding.bind(node,original) }
        reject { r.binding.requireVerified(original) }
    }

    @Test fun acceptsReassignedDiskOnPinnedPathAndRequiresFreshChecks() = runBlocking {
        val r=verified()
        val b=r.binding
        assertEquals(17,b.counters(original).size)
        r.target=changed
        r.width=11
        r.host=7
        b.bindRemount(node,original,changed)
        reject { b.requireVerified(original) }
        reject { b.requireVerified(changed) }
        assertEquals(11,b.counters(changed).size)
        b.bind(node,changed)
        b.requireVerified(changed)
        assertEquals(1,r.baselines)
        assertTrue(r.logs.none { original.uuid in it || changed.uuid in it || "/sys/" in it })
        reject { b.bindRemount(node,changed,changed) }
        stopped(r)
    }

    @Test fun acceptsUnchangedPublicIdAndReadOnlyModeWithNewStatsSource() = runBlocking {
        val ro=original.copy(state="mounted_ro")
        val r=verified(ro)
        val b=r.binding
        assertEquals(17,b.counters(ro).size)
        r.sysCounters=true
        r.width=15
        r.nodeProof=false
        r.attributes=true
        b.bindRemount(node,ro,ro)
        reject { b.requireVerified(ro) }
        assertEquals(15,b.counters(ro).size)
        b.bind(node,ro)
        b.requireVerified(ro)
        assertEquals(1,r.baselines)
    }

    @Test fun neverConsumesIncompleteOrMismatchedOriginalProof() = runBlocking {
        for(count in 0..1) {
            val r=Rig()
            r.binding.prepare()
            r.target=original
            repeat(count) { r.binding.bind(node,original) }
            reject { r.binding.bindRemount(node,original,original) }
            stopped(r)
        }
        for(fake in listOf(original.copy(id="public:8:113"),original.copy(uuid="CCCC-1111"),
            original.copy(state="mounted_ro"))) {
            val r=verified()
            reject { r.binding.bindRemount(node,fake,original) }
            stopped(r)
        }
    }

    @Test fun rejectsChangedUsbDeviceCardOrMountMode() = runBlocking {
        for(other in listOf(node.copy(path="/dev/bus/usb/001/004"),node.copy(pid=0x1234))) {
            val r=verified()
            reject { r.binding.bindRemount(other,original,original) }
            stopped(r)
        }
        for(t in listOf(changed.copy(uuid="ABCD-0000"),changed.copy(state="mounted_ro"),
            changed.copy(state="checking"),changed.copy(id="public:../unsafe"))) {
            val r=verified()
            r.target=t
            reject { r.binding.bindRemount(node,original,t) }
            stopped(r)
        }
    }

    @Test fun failsWhenOnlyDiskDeltaIsAvailableOnEitherSide() = runBlocking {
        for(weakFirst in listOf(true,false)) for(block in listOf(true,false)) {
            val r=verified { nodeProof=!weakFirst; blockProof=!weakFirst || block }
            r.target=changed
            r.nodeProof=weakFirst
            r.blockProof=weakFirst || block
            reject { r.binding.bindRemount(node,original,changed) }
            stopped(r)
        }
    }

    @Test fun requiresFullUsbAncestorAndOriginalBaselineEvenForSameIdentifier() = runBlocking {
        for(change in listOf<Rig.()->Unit>({ usbPort="1-2" },{ ancestor="platform/other" },{ extraDisk=true })) {
            val r=verified().apply(change)
            reject { r.binding.bindRemount(node,original,original) }
            stopped(r)
        }
    }

    @Test fun remountFinalProofMustMatchTheNewScsiChainExactly() = runBlocking {
        val r=verified()
        r.target=changed
        r.binding.bindRemount(node,original,changed)
        r.host++
        reject { r.binding.bind(node,changed) }
        stopped(r)
    }

    @Test fun cancelledReadDoesNotLeaveAPreviousGrantOrPermitRetry() = runBlocking {
        val r=verified()
        r.cancelRead=true
        val e=runCatching { r.binding.bindRemount(node,original,original) }.exceptionOrNull()
        assertTrue(e is CancellationException)
        r.cancelRead=false
        stopped(r)
    }
}
