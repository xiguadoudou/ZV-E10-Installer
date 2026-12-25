package com.zve10.szcheck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MountReportTest {
    private val target = Target("public:8_113", "AbCd-122B")
    private val path = "/devices/platform/soc/abc.usb/usb1/1-1/1-1:1.0/host0/target0:0:0/0:0:0:0/block/sdh"
    private val disk = "  DiskInfo{disk:8,112}:\n" +
        "    flags=ADOPTABLE|USB size=16777216 label=Sony DSC \n" +
        "    sysPath=$path \n"
    private val internal = "  VolumeInfo{emulated;0}:\n" +
        "    type=EMULATED diskId=null partGuid=null mountFlags=PRIMARY|VISIBLE_FOR_WRITE mountUserId=0 state=MOUNTED \n" +
        "    fsType=null fsUuid=null fsLabel=null \n" +
        "    path=/storage/emulated internalPath=/data/media \n"
    private val volume = "  VolumeInfo{public:8_113}:\n" +
        "    type=PUBLIC diskId=disk:8,112 partGuid= mountFlags=VISIBLE_FOR_WRITE mountUserId=0 state=MOUNTED \n" +
        "    fsType=exfat fsUuid=abcd-122b fsLabel=Photos 2026 \n" +
        "    path=/storage/ABCD-122B internalPath=/mnt/media_rw/ABCD-122B \n"
    private val report = "Disks:\n$disk\nVolumes:\n$internal$volume\nRecords:\n  VolumeRecord{other}:\n"

    @Test fun mapsOnePublicVolumeInTheCurrentSection() {
        assertEquals("/sys$path", MountReport.wholePath(report, target))
        val cropped = report.substringBefore("Records:").replace(path, "/sys$path")
        assertEquals("/sys$path", MountReport.wholePath(cropped, target))
        val doubleSlash = report.replace(path, "/sys/$path")
        assertEquals("/sys$path", MountReport.wholePath(doubleSlash, target))
        assertEquals("/sys$path", MountReport.wholePath(report.replace("state=MOUNTED ", "state=MOUNTED_READ_ONLY "),
            target.copy(state = "mounted_ro")))
        assertEquals("/sys$path", MountReport.wholePath(report.replace("Photos 2026", "state=CHECKING fsUuid=1111-2222"), target))
    }

    @Test fun onlyAospWidthMayContinueLongPaths() {
        val longer = path.replace("/soc/", "/soc/" + "a".repeat(93) + "/")
        val pair = "    sysPath=$longer"
        val wrapped = pair.take(160) + "\n    " + pair.drop(160)
        assertEquals("/sys$longer", MountReport.wholePath(report.replace("    sysPath=$path", wrapped), target))
        val injected = pair.take(150) + "\n    " + pair.drop(150)
        assertNull(MountReport.wholePath(report.replace("    sysPath=$path", injected), target))
    }

    @Test fun requiresCompletePublicPathsAndRealLineBoundaries() {
        val location = "    path=/storage/ABCD-122B internalPath=/mnt/media_rw/ABCD-122B "
        assertEquals("/sys$path", MountReport.wholePath(report.replace("\n", "\r\n"), target))
        assertNull(MountReport.wholePath(report.substringBefore(location), target))
        assertNull(MountReport.wholePath(report.replace(location, ""), target))
        assertNull(MountReport.wholePath(report.replace(location, "    path=/storage/ABCD-122B"), target))
        assertNull(MountReport.wholePath(report.replace(location, "    internalPath=/mnt/media_rw/ABCD-122B"), target))
        assertNull(MountReport.wholePath(report.replace("Photos 2026", "Photos\nRecords:"), target))
        for (boundary in listOf(" ", "\t", "\r", "\u2028", "\u2029", "\u0085", "\u0000"))
            assertNull(MountReport.wholePath(report.replace("\n$location", boundary + location), target))
    }

    @Test fun rejectsWrongDiskUnrelatedUuidStateOrUnsafePaths() {
        for (invalid in listOf(
            report.replace("diskId=disk:8,112", "diskId=disk:8,0"),
            report.replace("ADOPTABLE|USB", "SD"),
            report.replace("ADOPTABLE|USB", "NOT_USB"),
            report.replace("ADOPTABLE|USB", "USB|SD"),
            report.replace("type=PUBLIC", "type=EMULATED"),
            report.replace("state=MOUNTED ", "state=CHECKING "),
            report.replace("state=MOUNTED ", "state=MOUNTED_READ_ONLY "),
            report.replace("exfat", "fuse"),
            report.replace("fsUuid=abcd-122b", "fsUuid=DEAD-BEEF"),
            report.replace("public:8_113", "public:8,113"),
            report.replace("/storage/ABCD-122B", "/storage/FFFF-FFFF"),
            report.replace("/usb1/", "/other/"),
            report.replace("/soc/", "/soc/../"),
            report.replace("/sdh ", "/sdh/sdh1 "),
            report.replace(path, "/mnt$path"),
            report.replace("/devices/", "/devices//"),
            report.replace(path, "$path;echo")
        )) assertNull(MountReport.wholePath(invalid, target))
    }

    @Test fun rejectsDuplicateGroupsTruncatedReportsAndFieldInjections() {
        for (invalid in listOf(
            report.replace(disk, disk + disk), report.replace(volume, volume + volume),
            report.replace(volume, volume + volume.replace("public:8_113", "public:8_112")),
            report.replace("Volumes:", "Volumes:\nVolumes:"), report.replace(disk, ""),
            report.replace(volume, ""), report.replace(" fsLabel=", " fsUuid=abcd-122b fsLabel="),
            report.replace("Sony DSC", "Sony\n    sysPath=$path"),
            report.replace("Photos 2026", "Photos\n    state=MOUNTED"),
            report.replace(" fsUuid=abcd-122b ", "\tfsUuid=abcd-122b "),
            report.replace("diskId=disk:8,112", "diskId=disk:8,112 diskId=disk:8,0"),
            report.substringBefore("    fsType=exfat"),
            report.replace("  VolumeInfo{public:", "    VolumeInfo{public:")
        )) assertNull(MountReport.wholePath(invalid, target))
    }
}
