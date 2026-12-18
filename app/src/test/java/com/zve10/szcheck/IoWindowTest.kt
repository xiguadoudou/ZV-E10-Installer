package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class IoWindowTest {
    private fun counts(pending:Long=0, read:Long=0, written:Long=0, clock:Long=0)=
        listOf(81L+read,0,130L+read,clock,32L+written,0,800L+written,clock,pending,clock,clock)

    @Test fun onlyTimingChangesAllowProgressButDoNotCountAsData() {
        val w=IoWindow()
        for(i in 0L..4L) assertFalse(w.observe(counts(clock=i),500*i))
        assertTrue(w.observe(counts(clock=5),2500))
        assertTrue(w.observe(counts(clock=6),3700,confirming=true))
        assertTrue(w.summary().contains("读 +0 次 / +0 扇区"))
        assertTrue(w.summary().contains("写 +0 次 / +0 扇区"))
        assertTrue(w.summary().contains("仅计时项变化 6 次"))
    }
    @Test fun startsCountingQuietFromFirstIdleSampleAndLogsDeltasOnly() {
        val w=IoWindow()
        assertFalse(w.observe(counts(4),0))
        assertFalse(w.observe(counts(0,3,4),1500))
        for(t in 2000L..3500L step 500) assertFalse(w.observe(counts(0,3,4),t))
        assertTrue(w.observe(counts(0,3,4),4000))
        assertTrue(w.summary().contains("在途 0，峰值 4"))
        assertTrue(w.summary().contains("读 +3 次"))
        assertTrue(w.summary().contains("写 +4 次"))
        assertFalse(w.summary().contains("800"))
    }
    @Test fun aSamplingGapCannotPassByTimeAlone() {
        val w=IoWindow()
        w.observe(counts(),1)
        assertFalse(w.observe(counts(),9000))
        for(t in 9500L..11000L step 500) assertFalse(w.observe(counts(),t))
        assertTrue(w.observe(counts(),11500))
        assertFalse(w.observe(counts(),20500,confirming=true))
    }
    @Test fun recheckNeverHidesLateActivityOrMalformedData() {
        val w=IoWindow()
        for(i in 0L..5L) w.observe(counts(),500*i)
        assertFalse(w.observe(counts(written=1),2600,confirming=true))
        assertThrows(LinkError::class.java) { w.observe(counts(),3100) }
        assertThrows(LinkError::class.java) { IoWindow().observe(counts(-1),0) }
        assertThrows(LinkError::class.java) { IoWindow().observe(counts()+0L,0) }
    }
}
