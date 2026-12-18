package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class DriverTest {
    @Test fun requestUsesKnownDeviceFdAndZeroInterfaceOnly() {
        val name = driverQuery(43, 0) { fd, code, buffer ->
            assertEquals(43, fd)
            assertEquals(0x41045508, code)
            assertArrayEquals(ByteArray(260), buffer)
            "usb-storage".toByteArray().copyInto(buffer, 4)
            0
        }
        assertEquals("usb-storage", name)
        for ((fd,id) in listOf(-1 to 0, 4 to 1)) {
            assertNotEquals("usb-storage", driverQuery(fd, id) { _,_,_ -> fail("bad fd"); 0 })
        }
    }

    @Test fun unsupportedOrAmbiguousNeverMeansStorageDriver() {
        assertNotEquals("usb-storage", driverQuery(3,0) { _,_,_ -> throw UnsatisfiedLinkError() })
        assertNotEquals("usb-storage", driverQuery(3,0) { _,_,_ -> throw SecurityException() })
        assertNotEquals("usb-storage", driverQuery(3,0) { _,_,data -> data.fill(49); 0 })
        assertNotEquals("usb-storage", driverQuery(3,0) { _,_,_ -> 0 })
        assertTrue(driverQuery(3,0) { _,_,_ -> 13 }.endsWith("errno=13"))
        assertEquals("usbfs", driverQuery(3,0) { _,_,data -> "usbfs".toByteArray().copyInto(data,4); 0 })
    }
}
