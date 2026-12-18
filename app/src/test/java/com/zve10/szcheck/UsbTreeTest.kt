package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class UsbTreeTest {
    private val camera = Node("/dev/bus/usb/001/002", MSC)
    private val host = "/sys/devices/platform/soc@0/a600000.ssusb/a600000.dwc3/xhci-hcd.0.auto"
    private val usb = host + "/usb1/1-1"
    private val disk = usb + "/1-1:1.0/host14/target14:0:0/14:0:0:0/block/sda"
    private val part = disk + "/sda1"

    @Test fun usbfsAddressComesFromCameraOnly() {
        assertEquals("189:1", UsbTree.charAddress(camera))
        assertEquals("189:130", UsbTree.charAddress(Node("/dev/bus/usb/002/003", MSC)))
        assertEquals("189:126", UsbTree.charAddress(Node("/dev/bus/usb/001/127", MSC)))
        for (name in listOf("000/002","256/002","001/000","001/001","001/128","1/002",
            "001/2","001/002/","001/002\n","001/002;","001/00２","0001/002")) {
            assertNull(UsbTree.charAddress(Node("/dev/bus/usb/" + name, MSC)))
        }
        assertNull(UsbTree.charAddress(camera.copy(pid = 0x0336)))
        assertNull(UsbTree.charAddress(camera.copy(path = "/dev/usb/001/002")))
    }

    @Test fun normalizeOnlyAcceptsPathsUnderTheRealDeviceHierarchy() {
        assertEquals(usb, UsbTree.normalize(usb + "/\r\n"))
        assertEquals(usb, UsbTree.normalize(usb.replace("/sys/", "../../") + "\n"))
        for (raw in listOf("", "/sys/devices", "/sys/devices/", "/sys/class/block/sda",
            "../devices/usb1", "../../../devices/usb1", "/sys/devicesx/x", usb + "//",
            usb + "/../1-2", usb + "/./1-2", usb + "/x y", usb + "\n" + usb,
            usb + "/a\nb", usb + "\u0000", usb + "/|", usb + "/;", usb + "/a*",
            usb + "/" + "a".repeat(256), usb + "/a".repeat(2200))) {
            assertNull(UsbTree.normalize(raw))
        }
    }

    @Test fun directCameraAndPartitionPointToTheSameWholeDisk() {
        val parsed = requireNotNull(UsbTree.block(part.replace("/sys/", "../../") + "\n"))
        assertEquals(UsbBlock(usb, "1-1", "sda", disk), parsed)
        assertEquals(parsed, UsbTree.block(disk))
        assertTrue(UsbTree.matches(camera, usb, parsed))
        assertTrue(UsbTree.matches(camera, usb.replace("/sys/", "../../"), parsed))
        assertFalse(parsed.toString().contains("sda"))
        assertFalse(parsed.toString().contains("usb1"))
    }

    @Test fun hubAndMultiLetterScsiNamesMatchExactly() {
        val branch = "/sys/devices/pci0000:00/0000:00:14.0/usb2/2-1/2-1.3"
        val whole = branch + "/2-1.3:1.0/host7/target7:0:1/7:0:1:2/block/sdaa"
        val parsed = requireNotNull(UsbTree.block(whole + "/sdaa255"))
        assertEquals(UsbBlock(branch, "2-1.3", "sdaa", whole), parsed)
        assertTrue(UsbTree.matches(Node("/dev/bus/usb/002/017", MSC), branch, parsed))
        assertFalse(UsbTree.matches(camera, branch, parsed))
        assertNull(UsbTree.block(whole.replace("2-1/2-1.3", "2-9/2-1.3")))
    }

    @Test fun noPrefixConfusionAndNoSyntheticBlockSubstitution() {
        val parsed = requireNotNull(UsbTree.block(part))
        for (other in listOf(usb + "0", usb + ":1.0", usb + "/1-1.1", host + "/usb1", host)) {
            assertFalse(UsbTree.matches(camera, other, parsed))
        }
        assertFalse(UsbTree.matches(camera.copy(pid = 0x0336), usb, parsed))
        assertFalse(UsbTree.matches(camera, usb, parsed.copy(disk = "sdb")))
        assertFalse(UsbTree.matches(camera, usb, parsed.copy(port = "1-2")))
        assertFalse(UsbTree.matches(camera, usb, parsed.copy(wholePath = disk + "/sda1")))
    }

    @Test fun malformedHierarchyOrWrongInterfaceCannotBeUsed() {
        for (bad in listOf(part.replace("/usb1/", "/usb2/"), part.replace("/usb1/", "/usb1/usb1/"),
            part.replace("/usb1/", "/notusb1/"), part.replace("/usb1/", "/usb1/1-3/"),
            part.replace("/1-1/", "/1-2/"), part.replace("1-1:1.0", "1-1:1.1"),
            part.replace("1-1:1.0", "1-1:2.0"), part.replace("1-1:1.0", "1-1:1.00"),
            part.replace("target14:0:0", "target14:0:1"), part.replace("host14", "host13"),
            part.replace("host14", ".."), part.replace("1-1", "1-000"),
            part.replace("1-1", "1-256"), "/sys/devices/virtual/block/sda/sda1",
            part.replace("host14", "block/host14"), part + "/more")) {
            assertNull(UsbTree.block(bad))
        }
    }

    @Test fun noOtherDiskOrInvalidPartitionCanSubstitute() {
        for (bad in listOf("sdb1", "sdaa1", "sda0", "sda01", "sda256", "sda-1", "sda+1",
            "sda1x", "sda1/extra", "sda1\nsda2", "sda١", "sda1;id", "sda")) {
            assertNull(UsbTree.block(disk + "/" + bad))
        }
        for (other in listOf("dm-0", "mmcblk0", "nvme0n1", "sda1", "sd", "sdA", "sd*")) {
            assertNull(UsbTree.block(disk.replace("/block/sda", "/block/" + other)))
        }
    }
}
