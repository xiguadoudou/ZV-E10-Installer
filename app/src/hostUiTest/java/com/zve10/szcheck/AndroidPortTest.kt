package com.zve10.szcheck

import android.app.Application
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.hardware.usb.*
import android.os.Parcelable
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowUsbManager
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Test-only simulated hardware. No real camera, Shizuku or storage operation is used. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [AndroidPortTest.DescriptorConnection::class])
class AndroidPortTest {
    private val app = RuntimeEnvironment.getApplication() as Application
    private val usb = shadowOf(app.getSystemService(UsbManager::class.java))
    private val port = AndroidPort(app)
    private val address = "/dev/bus/usb/001/005"
    private val otherAddress = "/dev/bus/usb/001/006"
    private val secret = "PRIVATE_TEST_SERIAL_987"
    private val node = Node(address, MSC)

    private fun device(
        vid: Int = SONY, pid: Int = MSC, path: String = address,
        id: Int = 0, alt: Int = 0, cls: Int = 8, sub: Int = 6, protocol: Int = 80,
        count: Int = 1, endpoints: List<Pair<Int, Int>> = listOf(129 to 2, 2 to 2)
    ): UsbDevice {
        val config = UsbConfiguration::class.java.constructors.single { it.parameterCount == 4 }
            .newInstance(1, "Mock", 128, 50) as UsbConfiguration
        val ep = UsbEndpoint::class.java.constructors.single { it.parameterCount == 4 }
        val interfaces = Array<Parcelable>(count) { index ->
            val intf = UsbInterface::class.java.constructors.single { it.parameterCount == 6 }
                .newInstance(id + index, alt, "Mock", cls, sub, protocol) as UsbInterface
            val objects = endpoints.map { (addr, type) ->
                ep.newInstance(addr, type, 512, 0) as Parcelable
            }.toTypedArray()
            intf.javaClass.getMethod("setEndpoints", Array<Parcelable>::class.java).invoke(intf, objects as Any)
            intf
        }
        config.javaClass.getMethod("setInterfaces", Array<Parcelable>::class.java)
            .invoke(config, interfaces as Any)
        val builder = Class.forName("android.hardware.usb.UsbDevice\$Builder")
        val ctor = builder.constructors.maxBy { it.parameterCount }
        val args = mutableListOf<Any>(path, vid, pid, 0, 0, 0, "Sony", "DSC", "1.0", arrayOf(config), secret)
        while (args.size < ctor.parameterCount) args.add(false)
        val type = Class.forName("android.hardware.usb.IUsbSerialReader")
        val reader = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            if (method.name == "getSerial") secret else null
        }
        return builder.getMethod("build", type).invoke(ctor.newInstance(*args.toTypedArray()), reader) as UsbDevice
    }

    @Before fun resetCounters() {
        DescriptorConnection.vid = SONY
        DescriptorConnection.pid = MSC
        DescriptorConnection.length = 18
        DescriptorConnection.reads = 0
        DescriptorConnection.closes = 0
        DescriptorConnection.claims = 0
        DescriptorConnection.releases = 0
        DescriptorConnection.bulk = 0
        DescriptorConnection.probeTest = false
        DescriptorConnection.held = false
    }

    @After fun inspectionNeverClaimsOrTransfersStorageData() {
        if (DescriptorConnection.probeTest) return
        assertEquals(0, DescriptorConnection.claims)
        assertEquals(0, DescriptorConnection.releases)
        assertEquals(0, DescriptorConnection.bulk)
    }

    private fun checkPrivate(report: String) {
        assertFalse(report.contains(address))
        assertFalse(report.contains(otherAddress))
        assertFalse(report.contains(secret))
    }

    private fun rejectInspection() {
        val logs = mutableListOf<String>()
        val error = assertThrows(LinkError::class.java) {
            runBlocking { port.inspect(node) { logs.add(it) } }
        }
        checkPrivate(logs.joinToString("\n") + error.title + error.guidance)
    }

    @Test fun emptyBusAndSingleKnownCamera() {
        val pm = shadowOf(app.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_USB_HOST, false)
        assertFalse(port.supported())
        pm.setSystemFeature(PackageManager.FEATURE_USB_HOST, true)
        assertTrue(port.supported())
        assertTrue(port.devices().isEmpty())
        usb.addOrUpdateUsbDevice(device(), true)
        assertEquals(listOf(node), port.devices())
        assertTrue(port.granted(node))
    }

    // Observe permission changes without requesting a grant or even opening a device.
    @Implements(UsbManager::class)
    class ObservationManager : ShadowUsbManager() {
        var permissionRequests = 0
        var opens = 0
        @Implementation
        fun requestPermission(device: UsbDevice, result: PendingIntent) {
            permissionRequests++
        }

        @Implementation
        override fun openDevice(device: UsbDevice): UsbDeviceConnection? {
            opens++
            return null
        }
    }

    private fun expectPassive(expected: UsbObservation) {
        val manager = usb as ObservationManager
        val receivers = shadowOf(app).registeredReceivers.size
        assertEquals(expected, observeUsb(app))
        assertEquals(receivers, shadowOf(app).registeredReceivers.size)
        assertEquals(0, manager.permissionRequests)
        assertEquals(0, manager.opens)
        assertEquals(0, DescriptorConnection.reads)
        assertEquals(0, DescriptorConnection.claims)
        assertEquals(0, DescriptorConnection.bulk)
        assertEquals(0, DescriptorConnection.closes)
    }

    @Test
    @Config(shadows = [ObservationManager::class])
    fun passiveObservationTracksGrantAndRevocationWithoutPrompting() {
        expectPassive(UsbObservation.ABSENT)
        val original = device()
        usb.addOrUpdateUsbDevice(original, false)
        expectPassive(UsbObservation.STORAGE_NEEDS_GRANT)
        usb.addOrUpdateUsbDevice(original, true)
        expectPassive(UsbObservation.STORAGE_GRANTED)
        usb.revokePermission(original, app.packageName)
        expectPassive(UsbObservation.STORAGE_NEEDS_GRANT)
        usb.removeUsbDevice(original)
        expectPassive(UsbObservation.ABSENT)
    }

    @Test
    @Config(shadows = [ObservationManager::class])
    fun rapidPidChangeRequiresIndependentGrantEvenAtReusedAddress() {
        for (path in listOf(otherAddress, address)) {
            val original = device()
            val next = device(pid = 0x0336, path = path)
            usb.addOrUpdateUsbDevice(original, true)
            expectPassive(UsbObservation.STORAGE_GRANTED)
            // A single polling interval can contain both detach and attach.
            usb.removeUsbDevice(original)
            usb.addOrUpdateUsbDevice(next, false)
            expectPassive(UsbObservation.SERVICE_NEEDS_GRANT)
            usb.addOrUpdateUsbDevice(next, true)
            expectPassive(UsbObservation.SERVICE_GRANTED)
            assertThrows(LinkError::class.java) { port.devices() }
            assertThrows(LinkError::class.java) { port.granted(node) }
            assertThrows(LinkError::class.java) { port.openProbe(node).close() }
            assertThrows(LinkError::class.java) { port.openProbe(Node(path, 0x0336)).close() }
            rejectInspection()
            usb.revokePermission(next, app.packageName)
            expectPassive(UsbObservation.SERVICE_NEEDS_GRANT)
            usb.removeUsbDevice(next)
            expectPassive(UsbObservation.ABSENT)
        }
    }

    @Test
    @Config(shadows = [ObservationManager::class])
    fun multipleOrUnrelatedDevicesAreNeverReportedAsOneAuthorizedCamera() {
        val original = device()
        usb.addOrUpdateUsbDevice(original, true)
        for (other in listOf(device(path = otherAddress), device(pid = 0x0336, path = otherAddress),
            device(vid = 0x1234, path = otherAddress))) {
            usb.addOrUpdateUsbDevice(other, true)
            expectPassive(UsbObservation.OTHER)
            usb.removeUsbDevice(other)
            expectPassive(UsbObservation.STORAGE_GRANTED)
        }
        usb.removeUsbDevice(original)
        for (other in listOf(device(vid = 0x1234, pid = 0x0336), device(pid = 0x4242))) {
            usb.addOrUpdateUsbDevice(other, true)
            expectPassive(UsbObservation.OTHER)
            usb.removeUsbDevice(other)
        }
    }

    @Test fun unknownVendorOrPidIsNeverSilentlyFiltered() {
        for (other in listOf(device(vid = 1234, path = otherAddress), device(pid = 0x4242, path = otherAddress))) {
            usb.addOrUpdateUsbDevice(other, true)
            assertThrows(LinkError::class.java) { port.devices() }
            val camera = device()
            usb.addOrUpdateUsbDevice(camera, true)
            assertThrows(LinkError::class.java) { port.devices() }
            rejectInspection()
            usb.removeUsbDevice(camera)
            usb.removeUsbDevice(other)
        }
        assertEquals(0, DescriptorConnection.reads)
    }

    @Test fun twoValidCamerasAreAmbiguousEvenWithPermissions() {
        usb.addOrUpdateUsbDevice(device(), true)
        usb.addOrUpdateUsbDevice(device(path = otherAddress), true)
        assertEquals(setOf(node, Node(otherAddress, MSC)), port.devices().toSet())
        assertThrows(LinkError::class.java) { port.granted(node) }
        assertThrows(LinkError::class.java) { port.request(node).close() }
        rejectInspection()
        assertEquals(0, DescriptorConnection.reads)
    }

    @Test fun staleAddressAndReplacementAreRejected() {
        val camera = device()
        usb.addOrUpdateUsbDevice(camera, true)
        assertTrue(port.granted(node))
        usb.removeUsbDevice(camera)
        assertThrows(LinkError::class.java) { port.granted(node) }
        val replacement = device(path = otherAddress)
        usb.addOrUpdateUsbDevice(replacement, true)
        assertThrows(LinkError::class.java) { port.request(node).close() }
        rejectInspection()
        usb.removeUsbDevice(replacement)
        usb.addOrUpdateUsbDevice(device(pid = 0x4242), true)
        rejectInspection()
        assertEquals(0, DescriptorConnection.reads)
    }

    @Test fun revocationPreventsAnyTransfer() {
        val camera = device()
        usb.addOrUpdateUsbDevice(camera, true)
        assertTrue(port.granted(node))
        usb.revokePermission(camera, app.packageName)
        assertFalse(port.granted(node))
        rejectInspection()
        assertEquals(0, DescriptorConnection.reads)
    }

    @Test fun backgroundAppCannotRequestOrUseAnExistingGrant() {
        val background = AndroidPort(app) { false }
        usb.addOrUpdateUsbDevice(device(), true)
        val baseline = shadowOf(app).registeredReceivers.size
        assertThrows(LinkError::class.java) { background.request(node).close() }
        assertEquals(baseline, shadowOf(app).registeredReceivers.size)
        assertThrows(LinkError::class.java) { runBlocking { background.inspect(node) {} } }
        assertEquals(0, DescriptorConnection.reads)
    }

    @Test fun videoInterfaceCannotRequestCameraAccess() {
        usb.addOrUpdateUsbDevice(device(cls = UsbConstants.USB_CLASS_VIDEO), false)
        val baseline = shadowOf(app).registeredReceivers.size
        assertThrows(LinkError::class.java) { port.request(node).close() }
        assertEquals(baseline, shadowOf(app).registeredReceivers.size)
        rejectInspection()
        assertEquals(0, DescriptorConnection.reads)
    }

    @Test fun ticketLifetimeMatchesReceiverLifetimeAndDoesNotGrantAccess() {
        usb.addOrUpdateUsbDevice(device(), false)
        val baseline = shadowOf(app).registeredReceivers.size
        repeat(2) {
            port.request(node).use { ticket ->
                assertEquals(baseline + 1, shadowOf(app).registeredReceivers.size)
                assertFalse(ticket.answered)
                assertFalse(port.granted(node))
            }
            assertEquals(baseline, shadowOf(app).registeredReceivers.size)
        }
    }

    @Test fun inspectionRejectsWrongOrAmbiguousInterface() {
        for (invalid in listOf(device(id = 1), device(alt = 1), device(cls = 6),
            device(sub = 5), device(protocol = 98), device(count = 2))) {
            usb.addOrUpdateUsbDevice(invalid, true)
            rejectInspection()
            usb.removeUsbDevice(invalid)
        }
    }

    @Test fun inspectionRequiresBulkInAndBulkOut() {
        for (bad in listOf(listOf(129 to 2), listOf(2 to 2), listOf(129 to 2, 130 to 2),
            listOf(1 to 2, 2 to 2), listOf(129 to 3, 2 to 2), listOf(129 to 2, 2 to 3))) {
            val invalid = device(endpoints = bad)
            usb.addOrUpdateUsbDevice(invalid, true)
            rejectInspection()
            usb.removeUsbDevice(invalid)
        }
    }

    @Test fun correctDescriptorIsReadOnceAndConnectionClosedWithoutClaiming() {
        usb.addOrUpdateUsbDevice(device(), true)
        val logs = mutableListOf<String>()
        runBlocking { port.inspect(node) { logs.add(it) } }
        assertEquals(1, DescriptorConnection.reads)
        assertEquals(1, DescriptorConnection.closes)
        checkPrivate(logs.joinToString("\n"))
    }

    @Test fun shortFailedAndMismatchingDescriptorReadsAllClose() {
        usb.addOrUpdateUsbDevice(device(), true)
        DescriptorConnection.vid = 1234
        rejectInspection()
        DescriptorConnection.vid = SONY
        DescriptorConnection.pid = 0x4242
        rejectInspection()
        DescriptorConnection.pid = MSC
        for (length in listOf(-1, 0, 12, 17)) {
            DescriptorConnection.length = length
            rejectInspection()
        }
        assertEquals(6, DescriptorConnection.reads)
        assertEquals(6, DescriptorConnection.closes)
    }

    @Test fun probeClaimsAfterOrdinaryRefusalSendsOneInquiryAndRestoresDriver() {
        usb.addOrUpdateUsbDevice(device(), true)
        DescriptorConnection.probeTest = true
        val drivers = mutableListOf<String>()
        val probePort = AndroidPort(app, readResponse={_,_,_->null}, owner = { fd, id ->
            assertEquals(42, fd)
            assertEquals(0, id)
            val driver = if (DescriptorConnection.held) "usbfs" else "usb-storage"
            drivers.add(driver)
            driver
        })
        val logs = mutableListOf<String>()
        probePort.openProbe(node).use { link ->
            assertEquals("usb-storage", link.driver())
            val result = runInquiry(link, { assertTrue(probePort.granted(node)) }) { logs.add(it) }
            assertEquals(CameraInfo("ZV-E10","2.03"), result)
            assertTrue(drivers.contains("usbfs"))
            assertEquals("usb-storage", link.driver())
            assertEquals(1, DescriptorConnection.releases)
            assertEquals(0, DescriptorConnection.closes)
        }
        assertEquals(2, DescriptorConnection.claims)
        assertEquals(21, DescriptorConnection.bulk)
        assertEquals(1, DescriptorConnection.releases)
        assertEquals(1, DescriptorConnection.closes)
        assertTrue(logs.any { "Sony" in it })
        assertTrue(logs.any { "DSC" in it })
        checkPrivate(logs.joinToString("\n"))
    }

    @Test fun nativeStallClearsOnlyClaimedInputAndAStatusFailureStillReleasesIt() {
        usb.addOrUpdateUsbDevice(device(),true)
        DescriptorConnection.probeTest=true
        val calls=mutableListOf<String>()
        val probe=AndroidPort(app,owner={_,_->if(DescriptorConnection.held) "usbfs" else "usb-storage"},
            readResponse={fd,ep,bytes->
                assertTrue(DescriptorConnection.held)
                assertEquals(7,DescriptorConnection.bulk)
                calls.add("read $fd $ep ${bytes.size}")
                -32
            },clearPipe={fd,ep->
                assertTrue(DescriptorConnection.held)
                calls.add("clear $fd $ep")
                13 // rejected by the simulated phone
            })
        val logs=mutableListOf<String>()
        probe.openProbe(node).use { link ->
            assertThrows(LinkError::class.java) {
                runInquiry(link,{assertTrue(probe.granted(node))}) {logs.add(it)}
            }
            assertEquals("usb-storage",link.driver())
        }
        assertEquals(listOf("read 42 129 8192","clear 42 129"),calls)
        assertTrue(logs.any { "EPIPE" in it })
        assertTrue(logs.any { "CLEAR_HALT" in it && "13" in it })
        assertEquals(7,DescriptorConnection.bulk)
        assertEquals(1,DescriptorConnection.releases)
        assertEquals(1,DescriptorConnection.closes)
    }

    @Implements(UsbDeviceConnection::class)
    class DescriptorConnection {
        companion object {
            var vid = SONY
            var pid = MSC
            var length = 18
            var reads = 0
            var claims = 0
            var releases = 0
            var bulk = 0
            var closes = 0
            var probeTest = false
            var held = false
        }
        private var tag = 0

        @Implementation fun getFileDescriptor(): Int = 42

        @Implementation
        fun controlTransfer(type: Int, request: Int, value: Int, index: Int, data: ByteArray,
                            count: Int, timeout: Int): Int =
            controlTransfer(type, request, value, index, data, 0, count, timeout)

        @Implementation
        fun controlTransfer(type: Int, request: Int, value: Int, index: Int, data: ByteArray,
                            offset: Int, count: Int, timeout: Int): Int {
            assertEquals(0x80, type)
            assertEquals(6, request)
            assertEquals(0x0100, value)
            assertEquals(0, index)
            assertEquals(18, count)
            assertTrue(timeout > 0)
            data.fill(0, offset, offset + count)
            data[offset] = 18
            data[offset + 1] = 1
            data[offset + 8] = vid.toByte()
            data[offset + 9] = (vid ushr 8).toByte()
            data[offset + 10] = pid.toByte()
            data[offset + 11] = (pid ushr 8).toByte()
            reads++
            return length
        }

        @Implementation fun claimInterface(intf: UsbInterface, force: Boolean): Boolean {
            claims++
            assertTrue(probeTest)
            assertEquals(0, intf.id)
            assertEquals(claims == 2, force)
            held = force
            return held
        }
        @Implementation fun releaseInterface(intf: UsbInterface): Boolean {
            releases++
            assertEquals(0, intf.id)
            assertTrue(held)
            held = false
            return true
        }
        @Implementation fun bulkTransfer(ep: UsbEndpoint, data: ByteArray, count: Int, timeout: Int): Int =
            bulkTransfer(ep, data, 0, count, timeout)

        @Implementation fun bulkTransfer(ep: UsbEndpoint, data: ByteArray, offset: Int, count: Int, timeout: Int): Int {
            assertTrue(held)
            assertTrue(timeout > 0)
            val packet = ByteBuffer.wrap(data, offset, count).order(ByteOrder.LITTLE_ENDIAN)
            when (++bulk) {
                1 -> {
                    assertEquals(2, ep.address)
                    assertEquals(31, count)
                    assertEquals(0x43425355, packet.int)
                    tag = packet.int
                    assertEquals(36, packet.int)
                    assertArrayEquals(byteArrayOf(0x80.toByte(), 0, 6, 0x12, 0, 0, 0, 36, 0) + ByteArray(10),
                        data.copyOfRange(offset + 12, offset + count))
                }
                2 -> {
                    assertEquals(129, ep.address)
                    assertEquals(36, count)
                    val reply = ByteArray(36)
                    reply[4] = 31
                    "Sony    DSC".toByteArray(Charsets.US_ASCII).copyInto(reply, 8)
                    packet.put(reply)
                }
                3 -> {
                    assertEquals(129, ep.address)
                    assertEquals(13, count)
                    packet.putInt(0x53425355).putInt(tag).putInt(0).put(0)
                }
                in 4..21 -> {
                    val pair=(bulk-4)/6
                    val part=(bulk-4)%6
                    val answer=part>=3
                    val msgSize=if(pair==0) 8192 else if(answer) 512 else 32
                    val op=if(pair==2) 32 else 1
                    when(part%3) {
                        0 -> {
                            assertEquals(2,ep.address)
                            assertEquals(31,count)
                            assertEquals(0x43425355,packet.int)
                            tag=packet.int
                            assertEquals(msgSize,packet.int)
                            assertEquals(if(answer) 128 else 0,packet.get().toInt() and 255)
                            assertEquals(0,packet.get().toInt())
                            assertEquals(12,packet.get().toInt())
                            assertEquals(0x7a,packet.get().toInt())
                            assertEquals(if(pair==0) 1 else 0,packet.int)
                        }
                        1 -> {
                            assertEquals(msgSize,count)
                            assertEquals(if(answer) 129 else 2,ep.address)
                            if(!answer) assertEquals(op,packet.getShort(if(pair==0) 4 else 6).toInt())
                            else if(pair==0) {
                                packet.putInt(24).putShort(4,1)
                                packet.position(24)
                                packet.put(6).put("ZV-E10".toByteArray())
                            } else {
                                packet.putInt(if(pair==1) 20 else 8).putShort(0x100)
                                    .putShort(op.toShort()).putShort(1)
                                if(pair==2) packet.putShort(32,3).putShort(34,2)
                            }
                        }
                        2 -> {
                            assertEquals(129,ep.address)
                            assertEquals(13,count)
                            packet.putInt(0x53425355).putInt(tag).putInt(0).put(0)
                        }
                    }
                }
                else -> fail("Unexpected additional USB transfer")
            }
            return count
        }
        @Implementation fun close() { closes++ }
    }
}
