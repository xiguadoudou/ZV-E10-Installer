package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class UsbReportTest {
    private val target=Target("public:8:97","04DE-038F")
    private val path="/devices/platform/soc/ab.usb/usb1/1-1/1-1:1.0/host4/target4:0:0/4:0:0:0/block/sdg"
    private val disk="""  DiskInfo{disk:8:96}:
    flags=ADOPTABLE|USB size=2048000 label=Private photos
    sysPath=$path"""
    private val volume="""  VolumeInfo{public:8:97}:
    type=PUBLIC diskId=disk:8:96 partGuid= mountFlags=VISIBLE_FOR_WRITE mountUserId=0 state=MOUNTED
    fsType=exfat fsUuid=04de-038f fsLabel=Sensitive name
    path=/storage/04DE-038F internalPath=/mnt/media_rw/04de-038f"""
    private val full="""Disks:
$disk

Volumes:
  VolumeInfo{emulated:0}:
    type=EMULATED diskId=null state=MOUNTED owner=0
    fsType=null fsUuid=null fsLabel=null
    path=/storage/emulated internalPath=/data/media
$volume

Records:
  VolumeInfo{public:9:18}:
    type=PUBLIC diskId=disk:9:0 state=UNMOUNTED"""

    private fun inspect(text:String, t:Target=target)=UsbReport.inspect(text,t,"8:96","sdg")
    private fun rejected(text:String) {
        val result=inspect(text)
        assertFalse(result.verified)
        assertTrue(result.reason,result.conflict)
        assertNull(result.path)
    }

    @Test fun colonIdAndUnrelatedOemFields() {
        val result=inspect(full)
        assertTrue(result.reason,result.verified)
        assertFalse(result.conflict)
        assertEquals("/sys$path",result.path)
        assertTrue(inspect(full.replace("disk:8:96","disk:8,96")
            .replace("public:8:97","public:8,97").replace("\n","\r\n"),
            target.copy(id="public:8,97")).verified)
        assertTrue(inspect(full.replace("state=MOUNTED","state=MOUNTED_READ_ONLY"),
            target.copy(state="mounted_ro")).verified)
    }

    @Test fun withNoSystemPathCallerStillNeedsPhysicalProof() {
        for(text in listOf(full.replace("    sysPath=$path\n",""),
            full.replace(path,"null"),full.replace(path,""))) {
            val result=inspect(text)
            assertTrue(result.reason,result.verified)
            assertFalse(result.conflict)
            assertNull(result.path)
        }
    }

    @Test fun rejectsWrongIdentityOrDeviceMode() {
        for(text in listOf(
            full.replace("flags=ADOPTABLE|USB","flags=SD"),
            full.replace("flags=ADOPTABLE|USB","flags=USB|SD"),
            full.replace("flags=ADOPTABLE|USB","flags=NOT_USB"),
            full.replace("DiskInfo{disk:8:96","DiskInfo{disk:8:32"),
            full.replace("diskId=disk:8:96","diskId=disk:8:112"),
            full.replace("public:8:97","public:8:98"),
            full.replace("type=PUBLIC","type=PRIVATE"),
            full.replace("state=MOUNTED","state=MOUNTED_READ_ONLY"),
            full.replace("fsUuid=04de-038f","fsUuid=5678-BBBB"),
            full.replace("/storage/04DE-038F","/storage/AAAA-038F"),
            full.replace("internalPath=/mnt/media_rw/04de-038f","internalPath=/mnt/media_rw/AAAA-038F"),
            full.replace("/sdg","/sdh"),
            full.replace("/sdg","/sdg/sdg1"),
            full.replace(path,"/devices/platform/ufs/block/sdg"),
            full.replace(path,"$path/../sdg"),
            full.replace(path,"$path;rm"),
            full.replace(disk,"$disk\n$disk"),
            full.replace(volume,"$volume\n$volume"),
            full.replace(volume,volume+"\n"+volume.replace("public:8:97","public:8:98"))
        )) rejected(text)
    }

    @Test fun missingFieldsAreNotEvidence() {
        for(text in listOf("", "Permission Denial: unavailable",full.replace("Volumes:","Something:"),
            full.replace(disk,""),full.replace(volume,""),full.replace(" flags="," ignored="),
            full.replace("diskId=","hidden="),full.replace("type=PUBLIC","ignored=PUBLIC"),
            full.replace("fsUuid=04de-038f","fsLabel=Photos fsUuid=04de-038f"),
            full.replace("flags=ADOPTABLE|USB","label=flags=ADOPTABLE|USB"),
            full.replace("state=MOUNTED","extra=MOUNTED"),
            full.substringBefore("    fsType=exfat"))) {
            val result=inspect(text)
            assertFalse(result.verified)
            assertFalse(result.reason,result.conflict)
            assertNull(result.path)
        }
    }

    @Test fun fieldsCannotBeForgedWithLabelsOrOtherGroups() {
        rejected(full.replace("flags=ADOPTABLE|USB","flags=SD").replace("Private photos","flags=USB"))
        rejected(full.replace("04de-038f fsLabel=Sensitive name","0000-0000 fsLabel=fsUuid=04DE-038F"))
        rejected(full.replace("Sensitive name","safe\n  VolumeInfo{public:8:99}:"))
        assertFalse(inspect(full.replace("    sysPath=","    sysPath=/dev/null\n    sysPath=")).verified)
        assertFalse(inspect(full.replace("fsUuid=04de-038f","fsUuid=04de-038f fsUuid=1234-5678")).verified)
        assertFalse(inspect(full.replace("fsUuid=04de-038f","fsLabel=Photo\n    fsUuid=04de-038f")).verified)
        assertFalse(inspect(full.replace("flags=ADOPTABLE|USB","label=Sony\n    flags=USB")).verified)
        val ok=inspect(full.replace("Sensitive name","state=UNMOUNTED fsUuid=0234-EF89"))
        assertTrue(ok.verified)
        for(value in listOf("0234-EF89","Private","04de-038f","/devices/","public:8:97"))
            assertFalse((ok.toString()+ok.reason).contains(value,true))
    }

    @Test fun onlyAospWidthCanSplitLongSysPath() {
        val longPath=path.replace("/soc/","/soc/"+"a".repeat(100)+"/")
        val pair="    sysPath=$longPath"
        val wrapped=pair.take(160)+"\n    "+pair.drop(160)
        assertEquals("/sys$longPath",inspect(full.replace("    sysPath=$path",wrapped)).path)
        val broken=pair.take(140)+"\n    "+pair.drop(140)
        assertFalse(inspect(full.replace("    sysPath=$path",broken)).verified)
    }

    @Test fun acceptsAospVoldDoubleSlashSysPathAndStubInternalVolumes() {
        // Real Android 12-14 vold Disk.cpp output: StringPrintf("/sys/%s", "/devices/...") -> "/sys//devices/..."
        val doubleSlash=full.replace("sysPath=$path","sysPath=/sys/$path")
        val r1=inspect(doubleSlash)
        assertTrue(r1.reason,r1.verified)
        assertFalse(r1.conflict)
        assertEquals("/sys$path",r1.path)

        // Trailing slash & relative devices/ form
        assertEquals("/sys$path",inspect(full.replace("sysPath=$path","sysPath=/sys/$path/")).path)
        assertEquals("/sys$path",inspect(full.replace("sysPath=$path","sysPath=${path.removePrefix("/")}")).path)

        // Android 14+ / MagicOS stub non-public volume alongside target public volume
        val withStub=doubleSlash.replace(
            "  VolumeInfo{emulated:0}:",
            "  VolumeInfo{stub:123}:\n    type=STUB diskId=null state=UNMOUNTED\n  VolumeInfo{emulated:0}:"
        )
        assertTrue(inspect(withStub).verified)

        // Double slash INSIDE /devices// must still be strictly rejected!
        rejected(full.replace("/devices/","/devices//"))
    }
}
