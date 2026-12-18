package com.zve10.szcheck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MountInfoTest {
    private val target = Target("public:259,38", "ABcd-9876")
    private val row = "723 42 259:38 / /mnt/media_rw/abcd-9876 rw,nosuid,nodev " +
        "shared:65 master:9 - exfat /dev/block/vold/public:259,38 rw,uid=1023,gid=1023"

    @Test fun resolvesExactFilesystemMountWithAndWithoutOptionalFields() {
        assertEquals("259:38", MountInfo.address(row, target))
        for (end in listOf("", "\n", "\r\n")) {
            val basic = row.replace("shared:65 master:9 ", "").replace("exfat", "vfat")
            assertEquals("259:38", MountInfo.address(basic + end, target))
        }
        val ro = row.replace(" rw,", " ro,")
        assertEquals("259:38", MountInfo.address(ro, target.copy(state = "mounted_ro")))
    }

    @Test fun neverDerivesKernelAddressFromTheOpaqueVolumeId() {
        val opaque = target.copy(id = "public:8_113")
        val renamed = row.replace(target.id, opaque.id)
        assertEquals("259:38", MountInfo.address(renamed, opaque))
        assertNull(MountInfo.address(renamed, target))
        assertNull(MountInfo.address(renamed, opaque.copy(id = "public:8,113")))
    }

    @Test fun acceptsOnlyCanonicalInRangeMajorAndMinor() {
        for (value in listOf("1:0", "259:0", "8:113", "4095:1048575"))
            assertEquals(value, MountInfo.address(row.replace("259:38", value), target))
        for (value in listOf("0:1", "08:1", "8:01", "8:+1", "8:-1", "-8:1", "8,1",
            "4096:1", "1:1048576", "1:111111111111111111111", "８:1", "8:１", "8:1:0"))
            assertNull(MountInfo.address(row.replace("259:38", value), target))
    }

    @Test fun refusesAmbiguityErrorsAndMalformedInput() {
        for (bad in listOf("", "\n", row + "\n" + row, row + "\nerror", "error\n" + row,
            row + " trailing", row + "\u0000", row.replace(" - ", " "),
            row.replace("723 42", "abc 42"), row.replace("shared:65", "bogus"),
            row.replace("rw,nosuid", "ro,rw,nosuid"), row.replace("rw,uid", "ro,uid"),
            row.replace(" rw,", " ro,"))) assertNull(MountInfo.address(bad, target))
        assertNull(MountInfo.address(row, target.copy(state = "checking")))
    }

    @Test fun rejectsVirtualDevicesBindRootsMismatchedPathsAndSourcePrefixes() {
        for (bad in listOf(row.replace("/mnt/media_rw/", "/storage/"),
            row.replace(" / /mnt/", " /sub /mnt/"), row.replace("abcd-9876", "abcd-98760"),
            row.replace("abcd-9876", "abcd9876"), row.replace("abcd-9876", "ffff-9876"),
            row.replace("abcd-9876", "abcd-9876/Android"),
            row.replace("/dev/block/vold/", "/dev/block/"),
            row.replace(target.id, target.id + "0"), row.replace(target.id, "public:8,1"),
            row.replace("exfat", "fuse"), row.replace("exfat", "ext4"),
            row.replace("exfat", "fuseblk"), row.replace("exfat", "exfat-fuse")))
            assertNull(MountInfo.address(bad, target))
        assertNull(MountInfo.address(row.replace(target.id, "../sdx"), target.copy(id = "../sdx")))
        assertNull(MountInfo.address(row.replace("abcd-9876", "null"), target.copy(uuid = "null")))
    }
}
