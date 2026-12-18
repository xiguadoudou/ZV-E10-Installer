package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque

/** An ordered script for the storage connection. Unexpected commands fail the test immediately. */
class BusyRecoveryTest {
    private class Script {
        private data class Step(val operation: String, val run: (ByteArray) -> Int)
        private val pending = ArrayDeque<Step>()
        private var tag = 0
        private var revoked = false
        private var afterSense = false
        val pauses = mutableListOf<Long>()
        var onPause: () -> Unit = {}

        private fun expect(operation: String, run: (ByteArray) -> Int) {
            pending.addLast(Step(operation, run))
        }

        private fun next(operation: String, data: ByteArray): Int {
            assertFalse("USB operation after permission loss", revoked)
            afterSense = false
            val step = pending.pollFirst() ?: throw AssertionError("Unexpected $operation")
            assertEquals(step.operation, operation)
            return step.run(data)
        }

        private fun packet(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

        private fun command(input: Boolean, size: Int, group: Int = 0, sense: Boolean = false) {
            expect("CBW or data OUT") { bytes ->
                assertEquals(31, bytes.size)
                tag = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                val cbw = packet(31).putInt(0x43425355).putInt(tag).putInt(size)
                    .put(if (input) 0x80.toByte() else 0.toByte()).put(0)
                if (sense) cbw.put(6).put(byteArrayOf(3, 0, 0, 0, 18, 0))
                else cbw.put(12).put(0x7a).putInt(group)
                assertArrayEquals(cbw.array(), bytes)
                bytes.size
            }
        }

        private fun status(code: Int = 0, residue: Int = 0, wrongTag: Boolean = false, sense: Boolean = false) {
            expect("IN") { bytes ->
                assertEquals(13, bytes.size)
                packet(13).putInt(0x53425355).putInt(if (wrongTag) tag xor 1 else tag)
                    .putInt(residue).put(code.toByte()).array().copyInto(bytes)
                afterSense = sense
                bytes.size
            }
        }

        private fun request(group: Int, id: Int) {
            val size = if (group == 1) 8192 else 32
            command(false, size, group)
            expect("CBW or data OUT") { bytes ->
                val request = packet(size)
                if (group == 1) request.putShort(4, 1)
                else request.putShort(4, 0x100).putShort(6, id.toShort())
                assertArrayEquals(request.array(), bytes)
                bytes.size
            }
            status()
        }

        // The original model request has already succeeded. No retry may repeat it.
        init { request(1, 1) }

        fun failedModelRead(
            stall: Boolean = true, clear: Boolean = true, code: Int = 1, wrongTag: Boolean = false
        ) {
            command(true, 8192, group = 1)
            expect("IN") { bytes ->
                assertEquals(8192, bytes.size)
                if (stall) -1 else bytes.size
            }
            if (stall) {
                expect("clear IN") { if (clear) 1 else 0 }
                if (!clear) return
            }
            status(code, if (stall) 8192 else 0, wrongTag)
        }

        fun sense(key: Int = 9, asc: Int = 0x81, ascq: Int = 0x81, wrongTag: Boolean = false) {
            command(true, 18, sense = true)
            expect("IN") { bytes ->
                assertEquals(18, bytes.size)
                bytes.fill(0)
                bytes[0] = 0x70
                bytes[2] = key.toByte()
                bytes[7] = 10
                bytes[12] = asc.toByte()
                bytes[13] = ascq.toByte()
                bytes.size
            }
            status(wrongTag = wrongTag, sense = true)
        }

        private fun answer(group: Int, reply: ByteBuffer) {
            val size = if (group == 1) 8192 else 512
            command(true, size, group)
            expect("IN") { bytes ->
                assertEquals(size, bytes.size)
                reply.array().copyInto(bytes)
                reply.capacity()
            }
            status(residue = size - reply.capacity())
        }

        fun finish() {
            val model = packet(40).putInt(24)
            model.position(24)
            model.put(6).put("ZV-E10".toByteArray(Charsets.US_ASCII))
            answer(1, model)
            request(0, 1)
            answer(0, packet(52).putInt(20).putShort(0x100).putShort(1).putShort(1))
            request(0, 0x20)
            val firmware = packet(40).putInt(8).putShort(0x100).putShort(0x20).putShort(1)
            firmware.putShort(32, 3).putShort(34, 2).putShort(36, 7).putShort(38, 9)
            answer(0, firmware)
        }

        fun revoke() { revoked = true }

        private fun read() = readCameraInfo(
            send = { next("CBW or data OUT", it) },
            receive = { next("IN", it) },
            guard = { if (revoked) throw SecurityException("Mock grant expired") },
            log = {},
            recoverHalt = { input ->
                assertTrue("Only the failed IN endpoint may be cleared", input)
                next("clear IN", ByteArray(0)) == 1
            },
            pauseMs = { ms ->
                // Do not count ordinary waits between a successful request and its first read.
                if (afterSense) {
                    assertTrue("A busy retry must wait", ms > 0L)
                    pauses.add(ms)
                    onPause()
                }
            }
        )

        fun verify() {
            assertEquals(CameraInfo("ZV-E10", "2.03"), read())
            assertTrue("Incomplete successful script", pending.isEmpty())
            assertTrue(pauses.isNotEmpty())
        }

        fun reject() {
            assertThrows(Exception::class.java) { read() }
            assertTrue("Stopped before ${pending.peekFirst()?.operation}", pending.isEmpty())
        }
    }

    @Test fun stalledModelInputClearsOnlyInAndRetriesOnlyTheFailedPhase() {
        Script().apply {
            failedModelRead()
            sense()
            finish()
            verify()
        }
    }

    @Test fun commandFailureWithoutStallReadsSenseWithoutClearingAnEndpoint() {
        Script().apply {
            failedModelRead(stall = false)
            sense()
            finish()
            verify()
        }
    }

    @Test fun failedClearStopsBeforeReadingStatusOrRetrying() {
        Script().apply {
            failedModelRead(clear = false)
            reject()
            assertTrue(pauses.isEmpty())
        }
    }

    @Test fun missingTrustworthyCommandFailureNeverStartsSenseOrReplay() {
        Script().apply {
            failedModelRead(wrongTag = true)
            reject()
        }
        Script().apply {
            failedModelRead(code = 2)
            reject()
        }
    }

    @Test fun onlyExactBusySenseWithMatchingStatusPermitsRetry() {
        for (field in 0..3) {
            Script().apply {
                failedModelRead()
                when (field) {
                    0 -> sense(key = 5)
                    1 -> sense(asc = 0x20)
                    2 -> sense(ascq = 0x00)
                    else -> sense(wrongTag = true)
                }
                reject()
                assertTrue(pauses.isEmpty())
            }
        }
    }

    @Test fun interruptedBackoffNeverReplaysTheCommand() {
        Script().apply {
            failedModelRead()
            sense()
            onPause = { throw InterruptedException("Mock interruption") }
            reject()
            assertEquals(1, pauses.size)
        }
    }

    @Test fun grantExpiresDuringBackoffBeforeAnyRetry() {
        Script().apply {
            failedModelRead()
            sense()
            onPause = { revoke() }
            reject()
            assertTrue(pauses.isNotEmpty())
        }
    }

    @Test fun fifthAttemptCanStillSucceed() {
        Script().apply {
            repeat(4) {
                failedModelRead()
                sense()
            }
            finish()
            verify()
            assertEquals(4, pauses.size)
        }
    }

    @Test fun persistentBusyStopsAfterFiveModelInputsAndFourPauses() {
        Script().apply {
            repeat(5) {
                failedModelRead()
                sense()
            }
            reject()
            assertEquals(4, pauses.size)
        }
    }
}
