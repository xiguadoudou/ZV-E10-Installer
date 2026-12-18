package com.zve10.szcheck

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class SenserProtocolTest {

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(Locale.ROOT, it) }

    @Test
    fun sha1FaultyMatchesPmcaReference() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", sha1Faulty(byteArrayOf()).hex())
        assertEquals("12dada1fff4d4787ade3333147202c3b443e376f", sha1Faulty(byteArrayOf(1, 2, 3, 4)).hex())
        assertEquals("887d80813c2879086b858915725a8ad62674c1a5", sha1Faulty(ByteArray(32) { it.toByte() }).hex())
        assertEquals("5b5f4e9c2a56be471ce66e2dbed9049dbb502680", sha1Faulty(ByteArray(55) { 'A'.code.toByte() }).hex())
        assertEquals("1201854eb6cd07ed8da784c7e00ec6a5f4e0ea18", sha1Faulty(ByteArray(56) { 'B'.code.toByte() }).hex())
        assertEquals("955d941e4f7cf5ba7ccd9016df4fa73c0fb742dd", sha1Faulty(ByteArray(64) { 'C'.code.toByte() }).hex())
        assertEquals(
            "25651234965bf3bf4b1e380baac8c9320e9f9496",
            sha1Faulty(ByteArray(1024) { ((it * 7 + 3) and 0xff).toByte() }).hex()
        )
    }

    @Test
    fun senserKeysParseValidAndInvalid() {
        val out = ByteArrayOutputStream()
        out.write("SNSK".toByteArray(Charsets.US_ASCII))
        repeat(6) { idx ->
            val len = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4).array()
            out.write(len)
            out.write(byteArrayOf(idx.toByte(), 1, 2, 3))
        }
        val parsed = SenserKeys.parse(out.toByteArray())
        assertEquals(0.toByte(), parsed.sha1[0][0])
        assertEquals(3.toByte(), parsed.sha256[0][0])
        assertEquals(5.toByte(), parsed.sha256[2][0])

        assertThrows(LinkError::class.java) { SenserKeys.parse("BAD!".toByteArray()) }
        assertThrows(LinkError::class.java) { SenserKeys.parse(out.toByteArray() + byteArrayOf(0)) }
    }

    private class FakeTransport(private val onWrite: (ByteArray) -> Unit) : UsbTransport {
        val vendors = mutableListOf<Triple<Int, Int, Int>>()
        val readQueue = ArrayDeque<ByteArray>()
        val zlpReads = mutableListOf<Int>()

        override fun vendorRequestOut(request: Int, value: Int, index: Int, timeoutMs: Int): Int {
            vendors.add(Triple(request, value, index))
            return 0
        }

        override fun write(data: ByteArray, timeoutMs: Int) = onWrite(data)

        override fun read(length: Int, timeoutMs: Int): ByteArray {
            zlpReads.add(length)
            return if (readQueue.isEmpty()) ByteArray(0) else readQueue.removeFirst()
        }

        override fun readExact(length: Int, timeoutMs: Int): ByteArray {
            val out = ByteArrayOutputStream()
            while (out.size() < length) {
                val chunk = readQueue.removeFirst()
                out.write(chunk)
            }
            val all = out.toByteArray()
            assertEquals(length, all.size)
            return all
        }
    }

    private fun authResp(ret: Int, salt: Int = 0, data: ByteArray = ByteArray(0)): ByteArray {
        val rawCmd = ((ret + salt).inv()) and 0xffff
        val pkt = ByteArray(516)
        pkt[0] = ((rawCmd ushr 8) and 0xff).toByte()
        pkt[1] = (rawCmd and 0xff).toByte()
        pkt[2] = ((salt ushr 8) and 0xff).toByte()
        pkt[3] = (salt and 0xff).toByte()
        System.arraycopy(data, 0, pkt, 4, data.size)
        return pkt
    }

    @Test
    fun senserAuthMscUsesFirstFourBytesOnly() {
        val challenges = listOf(
            ByteArray(512) { if (it < 4) (it + 1).toByte() else 0x55 },
            ByteArray(512) { if (it < 4) (it + 10).toByte() else 0x66 },
            ByteArray(512) { if (it < 4) (it + 20).toByte() else 0x77 }
        )
        var step = 0
        lateinit var transport: FakeTransport
        transport = FakeTransport { pkt ->
            assertEquals(516, pkt.size)
            val cmd = (((pkt[0].toInt() and 0xff) shl 8) or (pkt[1].toInt() and 0xff)).inv() and 0xffff
            when (step) {
                0, 2, 4 -> {
                    assertEquals(1, cmd)
                    val round = step / 2
                    val ret = if (round == 1) 8 else 2 // mix SHA1 & SHA256
                    transport.readQueue.add(authResp(ret, salt = round * 3, data = challenges[round]))
                }
                1, 3, 5 -> {
                    assertEquals(3, cmd)
                    val round = step / 2
                    assertEquals(1.toByte(), pkt[4])
                    val four = challenges[round].copyOfRange(0, 4)
                    val expected = if (round == 1) sha256(four) else sha1Faulty(four)
                    assertArrayEquals(expected, pkt.copyOfRange(5, 5 + expected.size))
                    transport.readQueue.add(authResp(4, salt = 7))
                }
                6 -> {
                    assertEquals(5, cmd)
                    transport.readQueue.add(authResp(6, data = byteArrayOf(1)))
                }
                else -> error("Unexpected step $step")
            }
            step++
        }
        val auth = SenserAuth(transport)
        auth.start()
        assertEquals(listOf(Triple(1, 0x37ff, 0xd7aa)), transport.vendors)
        auth.authenticate(MSC, null)
        assertEquals(7, step)
        auth.stop()
        assertEquals(Triple(1, 0xc800, 0x2855), transport.vendors.last())
    }

    @Test
    fun senserAuthServiceUsesKeysAndRejectsErrorCode() {
        val keys = SenserKeys(
            sha1 = List(3) { r -> ByteArray(512) { (r + 1).toByte() } },
            sha256 = List(3) { r -> ByteArray(512) { (r + 11).toByte() } }
        )
        val challenge = ByteArray(512) { 0x2a }
        var step = 0
        lateinit var transport: FakeTransport
        transport = FakeTransport { pkt ->
            val cmd = (((pkt[0].toInt() and 0xff) shl 8) or (pkt[1].toInt() and 0xff)).inv() and 0xffff
            when (step) {
                0, 2, 4 -> {
                    assertEquals(1, cmd)
                    transport.readQueue.add(authResp(2, data = challenge))
                }
                1, 3, 5 -> {
                    assertEquals(3, cmd)
                    val round = step / 2
                    val expected = sha1Faulty(challenge + keys.sha1[round])
                    assertArrayEquals(expected, pkt.copyOfRange(5, 25))
                    transport.readQueue.add(authResp(4))
                }
                6 -> {
                    assertEquals(5, cmd)
                    transport.readQueue.add(authResp(6, data = byteArrayOf(0))) // reject
                }
            }
            step++
        }
        val auth = SenserAuth(transport)
        assertThrows(LinkError::class.java) { auth.authenticate(SERVICE, keys) }
    }

    @Test
    fun senserChannelReads512BoundaryAndDrainsZlp() {
        val payload = ByteArray(512) { (it and 0xff).toByte() }
        lateinit var transport: FakeTransport
        transport = FakeTransport { pkt ->
            val hb = ByteBuffer.wrap(pkt, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(4, hb.int)
            assertEquals(0x40, hb.short.toInt() and 0xffff)
            val seq = hb.short.toInt() and 0xffff
            val respHdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(512).putShort(0x40).putShort(seq.toShort())
                .put(0).put(0).put(0).put(1).array()
            transport.readQueue.add(respHdr)
            transport.readQueue.add(payload)
            transport.readQueue.add(ByteArray(0)) // ZLP
        }
        val ch = SenserChannel(transport, SERVICE)
        val (resp, data) = ch.sendPacket(0x40, byteArrayOf(1, 2, 3, 4))
        assertEquals(1, resp)
        assertArrayEquals(payload, data)
        assertTrue(transport.zlpReads.contains(512))
    }

    @Test
    fun versionCatalogAndParseFields() {
        val sha = "a".repeat(64)
        val cat = VersionCatalog.parse("$sha,v1.2.3,full,zh\n")
        val state = CameraPluginState("2.02", "30110_05.2025031501", "file", sha, true, "3p", "0", "匹配", "ok")
        assertEquals("已安装 · v1.2.3 中文完整版", cat.describe(state, null))

        val parsed = PluginInstaller.parseFields("tok/a=1\ntok/b=two\n", "tok", setOf("a", "b"), "测试")
        assertEquals(mapOf("a" to "1", "b" to "two"), parsed)
        assertThrows(LinkError::class.java) {
            PluginInstaller.parseFields("tok/a=1\nextra\n", "tok", setOf("a"), "测试")
        }
    }
}
