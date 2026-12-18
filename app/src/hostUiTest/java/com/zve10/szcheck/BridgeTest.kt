package com.zve10.szcheck

import android.os.Binder
import android.os.ParcelFileDescriptor
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import rikka.shizuku.Shizuku

/** Real SDK through a local in-memory AIDL double. No system command is executed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BridgeTest {
    private val cmds=mutableListOf<List<String>>()
    private var granted=true
    private var permission=0
    private var uid=2000
    private var observed="2000"
    private var rc=0
    private var stderr=""
    private var filtered="public:8,113 mounted 1234-AAAA\n"
    private var combined="private mounted null\nemulated;0 mounted null\n"
    private val target=Target("public:8,113","1234-AAAA")
    private val shell=PhoneBridge()
    private val node=Node("/dev/bus/usb/001/002",MSC)
    private val usb="/sys/devices/platform/usb1/1-1"
    private val disk="$usb/1-1:1.0/host1/target1:0:0/1:0:0:0/block/sdh"
    private var usbLink=usb
    private var partition="$disk/sdh1"
    private var mountedRecord=""
    private var mountReport=""
    private var disks=""
    private var parts=""
    private var stats=""
    private var sysCat=" 0 1 2 3 4 5 6 7 0 9 10\n"
    private val logs=mutableListOf<String>()

    private fun fd(raw:String): ParcelFileDescriptor {
        val pair=ParcelFileDescriptor.createPipe()
        ParcelFileDescriptor.AutoCloseOutputStream(pair[1]).use { it.write(raw.toByteArray()) }
        return pair[0]
    }
    private fun result(stdout:String) = Proxy.newProxyInstance(javaClass.classLoader,
        arrayOf(IRemoteProcess::class.java)) { _,method,_ ->
        when(method.name) {
            "alive" -> false
            "getInputStream" -> fd(stdout)
            "getErrorStream" -> fd(stderr)
            "exitValue" -> rc
            else -> error("Unexpected remote process method ${method.name}")
        }
    } as IRemoteProcess

    @Before fun attach() {
        val binder=Binder()
        val service=Proxy.newProxyInstance(javaClass.classLoader,arrayOf(IShizukuService::class.java)) { _,m,args ->
            when(m.name) {
                "getVersion" -> 13
                "getUid" -> uid
                "checkSelfPermission" -> granted
                "checkPermission" -> permission
                "newProcess" -> {
                    check(args[1]==null && args[2]==null)
                    val argv=(args[0] as Array<*>).map { it as String }
                    cmds.add(argv)
                    result(when(argv.first()) {
                        "/system/bin/id" -> observed+"\n"
                        "/system/bin/sm" -> when(argv[1]) {
                            "list-disks" -> disks
                            "list-volumes" -> if(argv[2]=="public") filtered else combined
                            "unmount" -> ""
                            else -> error("Unexpected sm subcommand")
                        }
                        "/system/bin/grep" -> when(argv.last()) {
                            "/proc/partitions" -> parts
                            "/proc/diskstats" -> if(argv[2].contains("sdg[")) stats.lines().filter {
                                it.trim().split(Regex("\\s+")).getOrNull(2)=="sdg"
                            }.joinToString("\n") else stats
                            else -> mountedRecord
                        }
                        "/system/bin/dumpsys" -> mountReport
                        "/system/bin/readlink" -> if(argv[1].contains("/char/")) usbLink else partition
                        "/system/bin/cat" -> sysCat
                        else -> error("Unexpected command")
                    })
                }
                else -> error("Unexpected service call ${m.name}")
            }
        } as IShizukuService
        binder.attachInterface(service,"moe.shizuku.server.IShizukuService")
        Shizuku.onBinderReceived(binder,"com.zve10.szcheck")
    }

    @After fun disconnect() { Shizuku.onBinderReceived(null,"com.zve10.szcheck") }

    @Test fun serviceCheckNeedsNoStoragePermissionOrMountOperation()=runBlocking {
        permission=-1
        assertEquals(2000,shell.authorizePortCheck { logs.add(it) })
        assertEquals(usb,shell.portLocation(node))
        val service=Node("/dev/bus/usb/001/003",SERVICE)
        assertEquals(usb,shell.portLocation(service))
        assertEquals(listOf(
            listOf("/system/bin/id","-u"),
            listOf("/system/bin/readlink","/sys/dev/char/189:1"),
            listOf("/system/bin/readlink","/sys/dev/char/189:2")
        ),cmds)
        assertNull(shell.portLocation(service.copy(pid=0x9999)))
        assertEquals(3,cmds.size)
        assertFalse(logs.any { it.contains(usb) })
    }

    @Test fun serviceCheckDropsInvalidOrDeniedLinkAndExpiredGrant()=runBlocking {
        shell.authorizePortCheck {}
        usbLink=usb+":1.0"
        assertNull(shell.portLocation(node))
        rc=1
        stderr="Permission denied"
        assertNull(shell.portLocation(node))
        granted=false
        assertTrue(runCatching { shell.portLocation(node) }.isFailure)
        assertTrue(cmds.none { it.first().endsWith("/sm") })
    }

    @Test fun onlyValidatedArgumentsAndOneEject() = runBlocking {
        assertEquals(uid,shell.authorize { logs.add(it) })
        assertTrue(shell.listing().contains("mounted"))
        shell.bindDisk(node,target)
        assertTrue(runCatching { shell.eject(target){} }.isFailure)
        assertEquals(11,shell.counters(target).size)
        shell.bindDisk(node,target)
        var guards=0
        shell.eject(target){guards++}
        val duplicate=runCatching { shell.eject(target){guards++} }
        assertTrue(duplicate.isFailure)
        assertEquals(1,guards)
        assertEquals(listOf(
            listOf("/system/bin/id","-u"),
            listOf("/system/bin/sm","list-volumes","public"),
            listOf("/system/bin/cat","/sys/class/block/sdh/stat"),
            listOf("/system/bin/sm","unmount",target.id)
        ),cmds.filter { it.first() !in listOf("/system/bin/readlink","/system/bin/grep") })
        assertEquals(2,cmds.count { it.last()=="/sys/dev/block/8:113" })
        assertEquals(2,cmds.count { it.last()=="/sys/dev/char/189:1" })
        assertFalse(logs.any { it.contains(target.uuid) || it.contains(target.id) })
    }

    @Test fun remountedVolumeRequiresFreshBindingAndCannotBeEjectedThreeTimes() = runBlocking {
        shell.authorize {}
        repeat(2) { shell.bindDisk(node,target) }
        assertTrue(runCatching { shell.ejectRemount(target){} }.isFailure)
        shell.eject(target){}
        assertTrue(runCatching { shell.ejectRemount(target){} }.isFailure)
        shell.bindRemount(node,target,target)
        shell.counters(target)
        shell.bindDisk(node,target)
        var finalGuards=0
        shell.ejectRemount(target){ finalGuards++ }
        assertEquals(1,finalGuards)
        assertTrue(runCatching { shell.ejectRemount(target){} }.isFailure)
        assertTrue(runCatching { shell.bindRemount(node,target,target) }.isFailure)
        assertTrue(runCatching { shell.eject(target){} }.isFailure)
        assertEquals(2,cmds.count { it==listOf("/system/bin/sm","unmount",target.id) })
    }

    @Test fun firstProofCannotAuthorizeNewUnmountAndARejectedGuardIsNotRetried() = runBlocking {
        shell.authorize {}
        repeat(2) { shell.bindDisk(node,target) }
        shell.eject(target){}
        shell.bindRemount(node,target,target)
        shell.bindDisk(node,target)
        assertTrue(runCatching { shell.ejectRemount(target){throw LinkError("已跳过")} }.isFailure)
        assertTrue(runCatching { shell.ejectRemount(target){} }.isFailure)
        assertEquals(1,cmds.count { "unmount" in it })
    }

    @Test fun revokedAfterPositiveSdkCacheBlocksDispatch() = runBlocking {
        shell.authorize {}
        repeat(2) { shell.bindDisk(node,target) }
        granted=false
        assertTrue(runCatching { shell.eject(target){} }.isFailure)
        assertFalse(cmds.any { "unmount" in it })
    }

    @Test fun backendPermissionDeniedBeforeProcess() = runBlocking {
        permission=-1
        assertTrue(runCatching { shell.authorize {} }.isFailure)
        assertTrue(cmds.isEmpty())
    }

    @Test fun mismatchedRemoteIdentityIsRejected() = runBlocking {
        observed="0"
        assertTrue(runCatching { shell.authorize {} }.isFailure)
        assertEquals(1,cmds.size)
    }

    @Test fun malformedIdAndLastMomentRefusalBlockUnmount() = runBlocking {
        shell.authorize {}
        assertTrue(runCatching { shell.eject(target.copy(id="public:8,1 extra")){} }.isFailure)
        repeat(2) { shell.bindDisk(node,target) }
        assertTrue(runCatching { shell.eject(target){throw LinkError("权限已变化")} }.isFailure)
        assertFalse(cmds.any { "unmount" in it })
    }

    @Test fun errorMessageCannotBeMistakenForEmptyVolumeList() = runBlocking {
        shell.authorize {}
        stderr="Permission denied"
        assertTrue(runCatching { shell.listing() }.isFailure)
        stderr=""
        rc=1
        assertTrue(runCatching { shell.listing() }.isFailure)
    }

    @Test fun emptyFilterCanUseVerifiedAlternativeWithoutConfusingInternalVolumes() = runBlocking {
        shell.authorize { logs.add(it) }
        filtered=""
        assertEquals("",shell.listing())
        combined+="public:65,33 mounted_ro 1234-AAAA\n"
        val row=shell.listing()
        assertEquals("public:65,33 mounted_ro 1234-AAAA",row)
        val ro=Target("public:65,33","1234-AAAA","mounted_ro")
        assertEquals(ro,Pairing.match(row,listOf(LocalVolume("1234-aaaa",true,"mounted_ro"))))
        shell.bindDisk(node,ro)
        assertTrue(cmds.any { it.last()=="/sys/dev/block/65:33" })
        shell.counters(ro)
        assertEquals("/sys/class/block/sdh/stat",cmds.last()[1])
        assertTrue(logs.none { it.contains("public:") || it.contains("1234-AAAA") })
        filtered="public:8,15 mounted 1234-AAAA\n"
        assertEquals(row,shell.listing())
        assertEquals("all",cmds.last().last())
        combined="Error"
        assertTrue(runCatching { shell.listing() }.isFailure)
    }

    @Test fun ambiguousBaselineDoesNotEnableAlternateSource() = runBlocking {
        shell.authorize {}
        filtered=""
        combined="unknown record\n"
        assertEquals("",shell.listing())
        combined="public:8,1 mounted 1234-AAAA\n"
        assertEquals("",shell.listing())
        assertEquals("public",cmds.last().last())
    }

    @Test fun hiddenExistingVolumeBlocksEmptyBaseline() = runBlocking {
        shell.authorize {}
        filtered=""
        combined+="public:8,1 mounted 1234-AAAA\n"
        assertFalse(Pairing.empty(shell.listing(),emptyList()))
    }

    @Test fun dynamicBlockNumberDoesNotGetRoundedAndOriginalIdIsPreserved() = runBlocking {
        shell.authorize { logs.add(it) }
        val item=Target("public:259,78","1234-AAAA",needsProof=true)
        mountedRecord="162 54 259:78 / /mnt/media_rw/1234-AAAA rw - exfat /dev/block/vold/public:259,78 rw\n"
        repeat(2) { shell.bindDisk(node,item) }
        shell.counters(item)
        shell.eject(item){}
        assertEquals(2,cmds.count { it.last()=="/sys/dev/block/259:78" })
        assertEquals(listOf("/system/bin/sm","unmount",item.id),cmds.last())
        assertFalse(logs.any { it.contains("1234-AAAA") || it.contains("/sys/") })
    }

    @Test fun changedPhysicalParentBlocksSecondCheck() = runBlocking {
        shell.authorize {}
        shell.bindDisk(node,target)
        usbLink=usb.replace("1-1","1-2")
        assertTrue(runCatching { shell.bindDisk(node,target) }.isFailure)
        assertTrue(runCatching { shell.eject(target){} }.isFailure)
        assertFalse(cmds.any { "unmount" in it })
    }
    @Test fun unrecognizedAliasCanOnlyUseAConfirmedVolumeMapping() = runBlocking {
        shell.authorize {}
        partition=""
        val item=Target("public:8_113","1234-AAAA",needsProof=true)
        assertTrue(runCatching { shell.bindDisk(node,item) }.isFailure)
        mountReport="""Disks:
  DiskInfo{disk:8,112}:
    flags=USB size=1000000 label=Private
    sysPath=$disk

Volumes:
  VolumeInfo{public:8_113}:
    type=PUBLIC diskId=disk:8,112 state=MOUNTED
    fsType=exfat fsUuid=1234-AAAA fsLabel=Private
    path=/storage/1234-AAAA internalPath=/mnt/media_rw/1234-AAAA

Records:
never print me"""
        repeat(2) { shell.bindDisk(node,item) }
        assertTrue(cmds.any { "/system/bin/dumpsys" in it })
        shell.eject(item){}
        assertEquals(item.id,cmds.last().last())
    }

    @Test fun honorRealIdAndHiddenLinksUseBothIndependentInventoriesAndOnlyOneSystemRequest() = runBlocking {
        shell.authorize { logs.add(it) }
        partition=""
        usbLink=""
        sysCat=""
        filtered=""
        parts="8 0 4000000 sda\n8 1 250000 sda1\n"
        val idle="1 2 3 4 5 6 7 8 0 10 11 0 0 0 0 0 0"
        stats="8 0 sda $idle\n8 1 sda1 $idle\n"
        shell.prepareDisks()
        assertEquals("",shell.listing())
        disks="disk:8:96\n"
        parts+="8 96 3000000 sdg\n8 97 2999940 sdg1\n"
        stats+="8 96 sdg $idle\n8 97 sdg1 $idle\n"
        filtered="public:8:97 mounted 1234-AAAA\n"
        val t=Target("public:8:97","1234-AAAA")
        mountedRecord="12 7 8:97 / /mnt/media_rw/1234-AAAA rw - exfat /dev/block/vold/public:8:97 rw\n"
        mountReport="OEM format unavailable"
        assertEquals(t,Pairing.candidate(shell.listing(),listOf(LocalVolume(t.uuid,true,"mounted"))))
        shell.bindDisk(node,t)
        val start=shell.counters(t)
        assertEquals(0L,start[8])
        shell.bindDisk(node,t)
        assertEquals(start,shell.counters(t))
        assertFalse(cmds.any { it.last().endsWith("/stat") })
        assertTrue(logs.any { it.contains("已选用") && it.contains("（diskstats）") })
        shell.eject(t){}
        assertTrue(runCatching { shell.eject(t){} }.isFailure)
        assertEquals(1,cmds.count { "unmount" in it })
        assertEquals(listOf("/system/bin/sm","unmount","public:8:97"),cmds.last())
        assertTrue(logs.none { "1234-AAAA" in it || "sdg" in it || "/proc/" in it })
        assertTrue(logs.any { it.contains("唯一新增匹配") })
    }

    @Test fun deniedDiskListMustNeverBeUsedAsEmptyBaseline() = runBlocking {
        shell.authorize {}
        rc=1
        stderr="Permission denied"
        shell.prepareDisks()
        rc=0
        stderr=""
        partition=""
        disks="disk:8:96"
        parts="8 96 100 sdg\n8 97 90 sdg1\n"
        val t=Target("public:8:97","1234-AAAA")
        mountedRecord="12 7 8:97 / /mnt/media_rw/1234-AAAA rw - exfat /dev/block/vold/public:8:97 rw\n"
        assertTrue(runCatching { shell.bindDisk(node,t) }.isFailure)
        assertTrue(runCatching { shell.eject(t){} }.isFailure)
        assertFalse(cmds.any { "unmount" in it })
    }

    @Test fun inaccessibleSysfsTriesOnceThenUsesAndPinsProc() = runBlocking {
        shell.authorize { logs.add(it) }
        shell.bindDisk(node,target)
        sysCat=""
        stats="8 112 sdh 1 2 3 4 5 6 7 8 0 10 11\n"
        repeat(3) { assertEquals(11,shell.counters(target).size) }
        assertEquals(1,cmds.count { it.last().endsWith("/stat") })
        assertEquals(3,cmds.count { it.last()=="/proc/diskstats" })
        assertEquals(1,logs.count { it.contains("已选用") })
        sysCat="1 2 3 4 5 6 7 8 0 10 11"
        stats=""
        assertTrue(runCatching { shell.counters(target) }.isFailure)
        assertEquals(1,cmds.count { it.last().endsWith("/stat") })
        assertTrue(cmds.none { "unmount" in it })
    }

    @Test fun mixedOrChangedRecordCannotMasqueradeAsAnIdleDisk() = runBlocking {
        shell.authorize {}
        shell.bindDisk(node,target)
        sysCat=""
        val one="8 112 sdh 1 2 3 4 5 6 7 8 0 10 11\n"
        stats=one
        shell.counters(target)
        for(row in listOf(one+one,one.replace("112","96"),one.replace("sdh","sdg"),
            one.trimEnd()+" 0 0 0 0\n",one.replace("10","oops"),"")) {
            stats=row
            assertTrue(runCatching { shell.counters(target) }.isFailure)
        }
        assertTrue(cmds.none { "unmount" in it })
    }
}
