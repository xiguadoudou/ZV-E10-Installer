package com.zve10.szcheck

import com.zve10.szcheck.InquiryResult.FAILED
import com.zve10.szcheck.InquiryResult.NAME_WARNING
import com.zve10.szcheck.InquiryResult.VERIFIED
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Synthetic BOT responses only. Every test permits exactly one outbound INQUIRY. */
class InquiryTest {
    private class Transport(val tag: Int = 0x89abcdef.toInt()) {
        val data = ByteArray(36).apply {
            this[1] = 0x80.toByte()
            this[2] = 5
            this[3] = 2
            this[4] = 31
            "SONY    ".toByteArray(Charsets.US_ASCII).copyInto(this, 8)
            "ZV-E10".padEnd(16).toByteArray(Charsets.US_ASCII).copyInto(this, 16)
            "1.00".toByteArray(Charsets.US_ASCII).copyInto(this, 32)
        }
        val csw = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
            .put("USBS".toByteArray(Charsets.US_ASCII))
            .putInt(tag).putInt(0).put(0.toByte()).array()
        var sent = 31
        var dataCount = 36
        var statusCount = 13
        var failAt = -1
        var writes = 0
        var reads = 0

        private fun send(bytes: ByteArray): Int {
            assertEquals(0, reads)
            assertEquals(1, ++writes)
            val expected = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
                .put("USBC".toByteArray(Charsets.US_ASCII))
                .putInt(tag).putInt(36)
                .put(byteArrayOf(0x80.toByte(), 0, 6, 0x12, 0, 0, 0, 0x24, 0)).array()
            assertArrayEquals(expected, bytes)
            if (failAt == 0) throw IOException("mock CBW")
            return sent
        }

        private fun receive(buffer: ByteArray): Int {
            assertEquals(1, writes)
            assertTrue(++reads <= 2)
            val response = if (reads == 1) data else csw
            val count = if (reads == 1) dataCount else statusCount
            assertEquals(response.size, buffer.size)
            if (failAt == reads) throw IOException("mock receive")
            response.copyInto(buffer, endIndex = count.coerceIn(0, response.size))
            return count
        }

        fun expect(expected: InquiryResult): String {
            val logs = mutableListOf<String>()
            assertEquals(expected, readInquiry(tag, ::send, ::receive) { logs += it })
            assertEquals(1, writes)
            assertTrue(reads <= 2)
            if (expected != FAILED) assertEquals(2, reads)
            assertTrue(logs.isNotEmpty())
            assertFalse("Raw control character in log", logs.any { line -> line.any { it.isISOControl() } })
            val report = logs.joinToString(" ")
            val compact = report.lowercase().replace("0x", "").filter { it in "0123456789abcdef" }
            for (packet in listOf(data, csw)) {
                val hex = packet.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
                assertFalse("Raw hexadecimal packet in log", hex in compact)
                assertFalse("Raw decimal packet in log", packet.contentToString() in report)
            }
            return report
        }
    }

    @Test fun exactCommandAndMatchingLittleEndianTagIncludingHighBit() {
        for (tag in listOf(0x12345678, 0x89abcdef.toInt(), Int.MIN_VALUE, -1)) {
            Transport(tag).expect(VERIFIED)
        }
    }

    @Test fun longerAdvertisedInquiryIsFineWhenTheRequestedPrefixIsComplete() {
        for (length in listOf(32, 91, 255)) {
            Transport().apply { data[4] = length.toByte() }.expect(VERIFIED)
        }
    }

    @Test fun incompleteCommandFailsWithoutRetry() {
        for (count in listOf(-1, 0, 1, 30, 32)) {
            val transport = Transport().apply { sent = count }
            transport.expect(FAILED)
            assertEquals(0, transport.reads)
        }
    }

    @Test fun evenPlausibleShortDataAndStatusRepliesFail() {
        for (count in listOf(-1, 0, 4, 16, 31, 32, 35, 37)) {
            Transport().apply { dataCount = count }.expect(FAILED)
        }
        for (count in listOf(-1, 0, 4, 8, 11, 12, 14)) {
            Transport().apply { statusCount = count }.expect(FAILED)
        }
    }

    @Test fun everySignatureAndTagByteIsChecked() {
        for (index in 0..7) {
            Transport().apply { csw[index] = (csw[index].toInt() xor 1).toByte() }.expect(FAILED)
        }
    }

    @Test fun nonzeroResidueAndFailureOrPhaseStatusCannotPass() {
        for (index in 8..11) {
            Transport().apply { csw[index] = 1 }.expect(FAILED)
        }
        for (status in listOf(1, 2, 255)) {
            Transport().apply { csw[12] = status.toByte() }.expect(FAILED)
        }
    }

    @Test fun onlyCompleteDirectAccessIdentificationIsAccepted() {
        for (type in listOf(1, 5, 31, 0x20, 0x7f, 255)) {
            Transport().apply { data[0] = type.toByte() }.expect(FAILED)
        }
        for (length in listOf(0, 26, 30)) {
            Transport().apply { data[4] = length.toByte() }.expect(FAILED)
        }
    }

    @Test fun spaceAndNulPaddingAreAllowedAfterTextInEitherFixedWidthField() {
        for (suffix in listOf(12..15, 22..31)) {
            Transport().apply { data.fill(0, suffix.first, suffix.last + 1) }.expect(VERIFIED)
            for (phase in 0..1) {
                Transport().apply {
                    for (i in suffix) data[i] = if ((i + phase) % 2 == 0) 0 else 0x20
                }.expect(VERIFIED)
            }
        }
        Transport().apply {
            data.fill(0, 12, 16)
            data.fill(0, 22, 32)
        }.expect(VERIFIED)
    }

    @Test fun namesWithoutAnyPaddingMayUseTheFullPrintableWidth() {
        Transport().apply {
            "ACME CO!".toByteArray(Charsets.US_ASCII).copyInto(data, 8)
            "USB DEVICE-1234~".toByteArray(Charsets.US_ASCII).copyInto(data, 16)
        }.expect(VERIFIED)
    }

    @Test fun paddingAloneNeverCountsAsAnIdentity() {
        for (field in listOf(8..15, 16..31)) {
            for (value in listOf(0, 0x20)) {
                Transport().apply { data.fill(value.toByte(), field.first, field.last + 1) }.expect(NAME_WARNING)
            }
            Transport().apply {
                for (i in field) data[i] = if (i % 2 == 0) 0 else 0x20
            }.expect(NAME_WARNING)
        }
        Transport().apply { data.fill(0, 8, 32) }.expect(NAME_WARNING)
    }

    @Test fun embeddedNulFollowedByMoreTextWarnsInEitherField() {
        for (field in listOf(8..15, 16..31)) {
            for (index in listOf(field.first, field.first + 2)) {
                Transport().apply { data[index] = 0 }.expect(NAME_WARNING)
            }
            Transport().apply {
                data[field.first + 2] = 0
                data.fill(0x20, field.first + 3, field.last)
                data[field.last] = 'X'.code.toByte()
            }.expect(NAME_WARNING)
        }
    }

    @Test fun nonAsciiOrControlBytesWarnEvenAtTheEndOfEitherField() {
        for (field in listOf(8..15, 16..31)) {
            for (index in listOf(field.first, field.first + 2, field.last)) {
                for (invalid in listOf(1, 9, 10, 13, 31, 127, 128, 255)) {
                    Transport().apply { data[index] = invalid.toByte() }.expect(NAME_WARNING)
                }
            }
        }
    }

    @Test fun warningIdentifiesOnlyTheAffectedFieldAndPreservesTheOtherName() {
        val badVendor = Transport().apply { data[10] = 0 }.expect(NAME_WARNING)
        assertTrue("厂商" in badVendor && "空字节" in badVendor && "ZV-E10" in badVendor)
        val badProduct = Transport().apply { data[17] = 10 }.expect(NAME_WARNING)
        assertTrue("产品" in badProduct && "控制字符" in badProduct && "SONY" in badProduct)
        val padded = Transport().apply { data.fill(0, 22, 32) }.expect(VERIFIED)
        assertTrue("SONY" in padded && "ZV-E10" in padded && "填充" in padded)
    }

    @Test fun aNameWarningCannotHideMalformedStatusOrIncompleteTransfers() {
        for (index in listOf(0, 4, 8, 12)) {
            Transport().apply {
                data[10] = 0
                csw[index] = (csw[index].toInt() xor 1).toByte()
            }.expect(FAILED)
        }
        Transport().apply { data[16] = 9; dataCount = 35 }.expect(FAILED)
        Transport().apply { data[16] = 9; statusCount = 12 }.expect(FAILED)
        Transport().apply { data[16] = 9; data[4] = 30 }.expect(FAILED)
        Transport().apply { data[16] = 9; data[0] = 1 }.expect(FAILED)
    }

    @Test fun exceptionsAtAnyTransferStopTheExchange() {
        for (step in 0..2) {
            val transport = Transport().apply { failAt = step }
            transport.expect(FAILED)
            assertEquals(step, transport.reads)
        }
    }
}
