package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Simulates just the three public information requests on the original storage interface. */
class CameraInfoTest {
    private class Camera(model: String = "ZV-E10", private val padded: Boolean = false) {
        private val secret = "PRIVATE_93817"
        private val plist = "<plist>$secret</plist>".toByteArray(Charsets.US_ASCII)
        private val name = model.toByteArray(Charsets.US_ASCII)
        private fun packet(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

        val identity = packet(16 + 4 + plist.size + 4 + 1 + name.size + 9).apply {
            putInt(capacity() - 16)
            position(16)
            putInt(plist.size).put(plist).putInt(0).put(name.size.toByte()).put(name)
            put("SN4321987".toByteArray(Charsets.US_ASCII))
        }

        private fun response(code: Int, size: Int) = packet(32 + size).apply {
            putInt(size).putShort(0x100).putShort(code.toShort()).putShort(1)
            position(32)
        }

        val initRecord = response(1, 20)
        val version = response(0x20, 8).apply {
            putShort(0x03).putShort(2).putShort(7).putShort(9)
        }
        private val replies = listOf(identity, initRecord, version)
        private val logs = mutableListOf<String>()
        var changeStatus: (Int, ByteBuffer) -> Unit = { _, _ -> }
        var loseAccessAt = Int.MAX_VALUE
        var transfers = 0
            private set
        private var tag = 0
        private var residue = 0

        // Each request comprises OUT [CBW, request, CSW] then IN [CBW, reply, CSW].
        private fun transfer(out: Boolean, bytes: ByteArray): Int {
            assertTrue("Unexpected transfer after guard failure", transfers < loseAccessAt)
            assertTrue("Unexpected extra command", transfers < 18)
            val command = transfers / 3
            val index = command / 2
            val incoming = command % 2 == 1
            val size = if (index == 0) 8192 else if (incoming) 512 else 32
            val phase = transfers++ % 3
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            when (phase) {
                0 -> {
                    assertTrue(out)
                    assertEquals(31, bytes.size)
                    tag = buffer.getInt(4)
                    residue = 0
                    val expected = packet(31).putInt(0x43425355).putInt(tag).putInt(size)
                        .put(if (incoming) 0x80.toByte() else 0.toByte()).put(0).put(12)
                        .put(0x7a).putInt(if (index == 0) 1 else 0)
                    assertArrayEquals(expected.array(), bytes)
                }
                1 -> {
                    assertEquals(!incoming, out)
                    assertEquals(size, bytes.size)
                    if (incoming) {
                        val data = replies[index].array()
                        data.copyInto(bytes)
                        if (!padded) residue = size - data.size
                        return size - residue
                    }
                    val expected = packet(size)
                    if (index == 0) expected.putShort(4, 1)
                    else expected.putShort(4, 0x100).putShort(6, (if (index == 1) 1 else 0x20).toShort())
                    assertArrayEquals(expected.array(), bytes)
                }
                else -> {
                    assertFalse(out)
                    assertEquals(13, bytes.size)
                    buffer.putInt(0x53425355).putInt(tag).putInt(residue).put(0)
                    changeStatus(command, buffer)
                }
            }
            return bytes.size
        }

        private fun read() = readCameraInfo(
            send = { transfer(true, it) },
            receive = { transfer(false, it) },
            guard = { if (transfers >= loseAccessAt) throw SecurityException("Access revoked") },
            log = { logs.add(it) }, pauseMs = {}
        )

        private fun checkPrivacy() {
            val report = logs.joinToString(" ")
            assertFalse(logs.any { line -> line.any { it.isISOControl() } })
            for (value in listOf(secret, "SN4321987")) {
                assertFalse(value in report)
                val bytes = value.toByteArray(Charsets.US_ASCII)
                val hex = bytes.joinToString("") { it.toInt().toString(16) }
                assertFalse(hex in report.lowercase().replace("0x", "").filter { it in "0123456789abcdef" })
                assertFalse(bytes.joinToString() in report)
            }
        }

        fun verify(firmware: String) {
            assertEquals(CameraInfo("ZV-E10", firmware), read())
            assertEquals(18, transfers)
            checkPrivacy()
        }

        fun reject(stopAt: Int) {
            assertThrows(Exception::class.java) { read() }
            assertEquals("Must stop without retry or a subsequent command", stopAt, transfers)
            checkPrivacy()
        }
    }

    @Test fun paddedAndShortRepliesReportCurrentVersionOnly() {
        Camera().verify("2.03")
        Camera(padded = true).verify("2.03")
        Camera().apply { version.putShort(32, 0x12) }.verify("2.12")
    }

    @Test fun eachCommandRequiresValidStatusSignatureTagResidueAndSuccess() {
        for (command in 0..5) {
            for (offset in listOf(0, 4, 8, 12)) {
                Camera().apply {
                    changeStatus = { current, buffer ->
                        if (current == command) buffer.put(offset, (buffer.get(offset).toInt() xor (if (offset == 12) 2 else 1)).toByte())
                    }
                }.reject((command + 1) * 3)
            }
        }
    }

    @Test fun otherModelsStopBeforeFirmwareQueries() {
        for (model in listOf("ZV-E10M2", "ILCE-7", "ZV-E10\u0000X")) Camera(model).reject(6)
    }

    @Test fun invalidBodyPlistAndRecordLengthsCannotUsePadding() {
        for (length in listOf(-1, Int.MAX_VALUE)) {
            Camera().apply { identity.putInt(0, length) }.reject(6)
            Camera().apply { identity.putInt(16, length) }.reject(6)
            Camera().apply { initRecord.putInt(0, length) }.reject(12)
            Camera().apply { version.putInt(0, length) }.reject(18)
        }
        Camera(padded = true).apply { identity.putInt(0, 4) }.reject(6)
        Camera(padded = true).apply { version.putInt(0, 7) }.reject(18)
    }

    @Test fun mismatchedReplyCodesAndRejectedRequestsStopImmediately() {
        for (offset in listOf(4, 6)) {
            Camera().apply { initRecord.putShort(offset, 0x7f) }.reject(12)
            Camera().apply { version.putShort(offset, 0x7f) }.reject(18)
        }
        Camera().apply { initRecord.putShort(8, 0) }.reject(12)
        Camera().apply { version.putShort(8, 0) }.reject(18)
    }

    @Test fun omittedRequestEchoDoesNotHideValidStatusAndVersion() {
        Camera().apply {
            initRecord.putInt(4, 0)
            version.putInt(4, 0)
        }.verify("2.03")
    }

    @Test fun nonBcdDigitsCannotBePresentedAsFirmwareNumbers() {
        for (offset in listOf(32, 34)) {
            for (value in listOf(0x0a, 0xb1)) {
                Camera().apply { version.putShort(offset, value.toShort()) }.reject(18)
            }
        }
    }

    @Test fun foregroundOrPermissionLossStopsBeforeFirstOrNextRequest() {
        for (stop in 0..15 step 3) Camera().apply { loseAccessAt = stop }.reject(stop)
    }
}
