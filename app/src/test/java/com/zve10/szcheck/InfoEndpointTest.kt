package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class InfoEndpointTest {
    @Test fun acceptsOnlyDocumentedLayouts() {
        assertEquals(12 to 0xc0105502.toInt(),bulkLayout(4))
        assertEquals(16 to 0xc0185502.toInt(),bulkLayout(8))
        assertThrows(LinkError::class.java) {bulkLayout(16)}
    }
    @Test fun epipeClearsOnlyOriginalDataEndpoint() {
        for(ep in listOf(0x81,2)) {
            val cleared=mutableListOf<Int>()
            assertTrue(recoverEndpoint(ep,-32,{error("unnecessary status query")},{ cleared.add(it);0 },{}))
            assertEquals(listOf(ep),cleared)
        }
    }
    @Test fun timeoutDisconnectAndUnconfirmedErrorsNeverClear() {
        for(rc in listOf(-110,-19,-71,-5,0,13,-1)) for(flags in listOf(-1,0,2)) {
            assertFalse(recoverEndpoint(129,rc,{flags},{error("unexpected clear")},{}))
        }
        for(ep in listOf(-1,0,128,0x9f,0x10,0x181))
            assertFalse(recoverEndpoint(ep,-32,{error("unexpected")},{error("unexpected")},{}))
    }
    @Test fun frameworkErrorNeedsExactHaltAndSuccessfulClear() {
        for(errno in listOf(0,13)) {
            val events=mutableListOf<Int>()
            assertEquals(errno==0,recoverEndpoint(129,-1,{events.add(it);1},{events.add(it);errno},{}))
            assertEquals(listOf(129,129),events)
        }
    }
}
