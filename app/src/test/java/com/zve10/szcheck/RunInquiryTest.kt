package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

/** The caller owns the connection. Only the claimed interface belongs to runInquiry. */
class RunInquiryTest {
    private class Link : ProbeLink {
        var owner = "usb-storage"
        var descriptor = true
        var foreground = true
        var ordinary = false
        var forced = true
        var failClaim: Boolean? = null
        var afterRefusal: Link.() -> Unit = {}
        var afterClaim: Link.() -> Unit = {}
        var answer = InquiryResult.VERIFIED
        var failQuery = false
        var failRelease = false
        var released = true
        val claims = mutableListOf<Boolean>()
        var held = false
        var queries = 0
        var releases = 0
        var closes = 0

        override fun descriptorOk() = descriptor
        override fun driver() = owner

        override fun claim(force: Boolean): Boolean {
            assertFalse(held)
            claims.add(force)
            if (failClaim == force) throw IllegalStateException("simulated claim failure")
            if (!(if (force) forced else ordinary)) {
                if (!force) afterRefusal(this)
                return false
            }
            held = true
            owner = "usbfs"
            afterClaim(this)
            return true
        }

        override fun inquire(log: (String) -> Unit): InquiryResult {
            assertTrue(held)
            assertEquals("usbfs", owner)
            assertTrue(foreground)
            queries++
            if (failQuery) throw IllegalStateException("simulated transfer failure")
            return answer
        }

        override fun cameraInfo(guard:()->Unit,log:(String)->Unit):CameraInfo {
            guard()
            assertTrue(held && owner=="usbfs")
            return CameraInfo("ZV-E10","2.03")
        }

        override fun release(): Boolean {
            assertTrue(held)
            releases++
            if (failRelease) throw IllegalStateException("simulated release failure")
            if (released) {
                held = false
                owner = "usb-storage"
            }
            return released
        }

        override fun close() { closes++ }

        fun runOnce() = runInquiry(this, {
            if (!foreground) throw IllegalStateException("simulated foreground loss")
        }, {})

        fun rejected() {
            val error = runCatching { runOnce() }.exceptionOrNull()
            assertTrue("expected an operational failure, got $error", error is Exception)
            assertEquals(0, closes)
        }

        fun counts(expected: List<Boolean>, sent: Int, releasedCount: Int) {
            assertEquals(expected, claims)
            assertEquals(sent, queries)
            assertEquals(releasedCount, releases)
            assertEquals(0, closes)
        }
    }

    @Test fun ordinarySuccessNeedsNoForcedClaim() {
        val link = Link().apply { ordinary = true }
        assertEquals(CameraInfo("ZV-E10","2.03"), link.runOnce())
        link.counts(listOf(false), 1, 1)
        assertFalse(link.held)
    }

    @Test fun oneForcedClaimAfterRefusalRequiresCompleteInquiry() {
        for (result in listOf(InquiryResult.VERIFIED, InquiryResult.NAME_WARNING)) {
            val link = Link().apply { answer = result }
            if(result==InquiryResult.VERIFIED) assertEquals(CameraInfo("ZV-E10","2.03"),link.runOnce()) else link.rejected()
            link.counts(listOf(false, true), 1, 1)
            assertFalse(link.held)
        }
    }

    @Test fun unsafeInitialConditionsBlockEvenAnOrdinaryClaim() {
        val changes = listOf<Link.() -> Unit>(
            { foreground = false }, { descriptor = false }, { owner = "usbfs" }, { owner = "" }
        )
        for (change in changes) {
            val link = Link().apply(change)
            link.rejected()
            link.counts(emptyList(), 0, 0)
        }
    }

    @Test fun guardDescriptorAndDriverMustBeRecheckedBeforeForcedClaim() {
        val changes = listOf<Link.() -> Unit>(
            { foreground = false }, { descriptor = false }, { owner = "other-app" }
        )
        for (change in changes) {
            val link = Link().apply { afterRefusal = change }
            link.rejected()
            link.counts(listOf(false), 0, 0)
        }
    }

    @Test fun failedOrUncertainClaimDoesNotStartTransfersOrRetry() {
        val ordinaryError = Link().apply { failClaim = false }
        ordinaryError.rejected()
        ordinaryError.counts(listOf(false), 0, 0)
        for (link in listOf(Link().apply { failClaim = true }, Link().apply { forced = false })) {
            link.rejected()
            link.counts(listOf(false, true), 0, 0)
        }
    }

    @Test fun lostForegroundOrWrongDriverAfterEitherClaimStillReleases() {
        val changes = listOf<Link.() -> Unit>({ foreground = false }, { owner = "usb-storage" })
        for (normal in listOf(false, true)) for (change in changes) {
            val link = Link().apply { ordinary = normal; afterClaim = change }
            link.rejected()
            link.counts(if (normal) listOf(false) else listOf(false, true), 0, 1)
            assertFalse(link.held)
        }
    }

    @Test fun queryRefusalAndTransferExceptionAlwaysRelease() {
        for (link in listOf(Link().apply { answer = InquiryResult.FAILED },
            Link().apply { failQuery = true })) {
            link.rejected()
            link.counts(listOf(false, true), 1, 1)
            assertFalse(link.held)
        }
    }

    @Test fun failedOrUncertainReleaseCannotBeReportedAsSuccess() {
        for (link in listOf(Link().apply { released = false }, Link().apply { failRelease = true })) {
            link.rejected()
            link.counts(listOf(false, true), 1, 1)
        }
    }
}
