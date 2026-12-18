package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Test

class PairingTest {
    private val target = Target("public:8,1", "1234-abCd")
    private val local = LocalVolume("1234-ABCD", true, "mounted")
    private val out = local.copy(state = "unmounted")
    private val mounted = "public:8,1 mounted 1234-abCd"
    private val unmounted = "public:8,1 unmounted 1234-abCd"

    @Test fun exactSingleRecordAcceptsAllUuidFormatsAndLineEndings() {
        for (uuid in listOf(target.uuid, "aaBB1234-0a1b-42cD-8eF0-0123456789aB", "1234abCd",
            "AbCd1234Ef567890", "aabb12340a1b42cd8ef00123456789ab")) {
            for (end in listOf("", "\n", "\r\n")) {
                val listing = "public:8,1 mounted " + uuid + end
                val volumes = listOf(local.copy(uuid = uuid.uppercase()))
                assertEquals(Target(target.id, uuid), Pairing.match(listing, volumes))
                assertTrue(Pairing.unchanged(target.copy(uuid = uuid.lowercase()), listing, volumes))
                assertTrue(Pairing.gone(target.copy(uuid = uuid.lowercase()),
                    listing.replace(" mounted ", " unmounted "), listOf(out.copy(uuid = uuid.uppercase()))))
            }
        }
    }

    @Test fun acceptsOnlyCanonicalScsiDiskIds() {
        val supported = listOf(8) + (65..71) + (128..135)
        val names = mutableSetOf<String>()
        for (major in supported) {
            for (minor in 0..255) {
                val id = "public:$major,$minor"
                val disk = target.copy(id = id)
                assertEquals(major, Pairing.diskMajor(disk))
                assertEquals(minor / 16 * 16, Pairing.diskMinor(disk))
                assertEquals(disk, Pairing.match(mounted.replace(target.id, id), listOf(local)))
                val name = Pairing.diskName(disk)
                if (minor % 16 == 0) assertTrue(names.add(name))
                else assertEquals(Pairing.diskName(target.copy(id = "public:$major," + (minor / 16 * 16))), name)
            }
        }
        assertEquals(256, names.size)
        for (major in (0..256).filterNot { it in supported }) {
            val id = "public:$major,1"
            assertNull(Pairing.match(mounted.replace(target.id, id), listOf(local)))
            assertFalse(Pairing.gone(target.copy(id = id), "", emptyList()))
        }
        for (id in listOf("public:8,256", "public:8,999", "public:8,-1", "public:8,+1", "public:8,01",
            "public:08,1", "public:179,1", "public:065,1", "private:8,1", "public:8::1", "PUBLIC:8,1",
            "public:65,00", "public:+8,1", "public:135,256", "public:128,0255", "public:8,4294967297",
            "public:4294967304,1", "public:65,1,0", "public:135,1.0", "public:8,1:2", "public:８,1",
            "public:8,１", "public:8,1x", "public:8,1;id", "public:8,1\u0000", "")) {
            assertNull(Pairing.match(mounted.replace(target.id, id), listOf(local)))
            assertFalse(Pairing.gone(target.copy(id = id), "", emptyList()))
        }
    }

    @Test fun diskNamesRollOverBetweenLettersAndAcrossTheGapInMajorNumbers() {
        val examples = mapOf("8,0" to "sda", "8,15" to "sda", "8,16" to "sdb",
            "8,255" to "sdp", "65,0" to "sdq", "65,159" to "sdz", "65,160" to "sdaa",
            "65,255" to "sdaf", "66,0" to "sdag", "71,255" to "sddx", "128,0" to "sddy",
            "132,255" to "sdgz", "133,0" to "sdha", "135,240" to "sdiv", "135,255" to "sdiv")
        for ((pair, name) in examples) {
            assertEquals(name, Pairing.diskName(target.copy(id = "public:$pair")))
        }
    }

    @Test fun punctuationIsPartOfTheIdentityEvenWhenTheSameHexDigitsArePresent() {
        for (uuid in listOf(target.uuid, "aaBB1234-0a1b-42cD-8eF0-0123456789aB")) {
            val compact = uuid.replace("-", "")
            val expected = target.copy(uuid = uuid)
            val row = mounted.replace(target.uuid, uuid)
            val alternate = mounted.replace(target.uuid, compact)
            assertNull(Pairing.match(row, listOf(local.copy(uuid = compact))))
            assertNull(Pairing.match(alternate, listOf(local.copy(uuid = uuid))))
            assertFalse(Pairing.unchanged(expected, alternate, listOf(local.copy(uuid = compact))))
            assertFalse(Pairing.gone(expected, "", listOf(out.copy(uuid = compact))))
            assertFalse(Pairing.gone(expected, alternate.replace(" mounted ", " unmounted "), emptyList()))
        }
    }

    @Test fun matchingMalformedIdsCannotBecomeValidThroughComparison() {
        for (uuid in listOf("", "null", "-", "123-ABCD", "1234-abcde", "1234-abcZ", "１２３４-ABCD",
            " ", "1234abcdg0000000", " 1234-abcd", "1234-abcd ", "1234-abcd\u0000", "1234-abcd\t",
            "aabb1234-0a1b-42cd-8ef0-0123456789a", "aabb1234-0a1b-42cd-8ef0-0123456789ag",
            "aabb1234_0a1b_42cd_8ef0_0123456789ab", "12345678-12345678",
            "1234567", "123456789", "a".repeat(15), "a".repeat(17), "a".repeat(31), "a".repeat(33))) {
            val listing = mounted.replace(target.uuid, uuid)
            val volumes = listOf(local.copy(uuid = uuid))
            assertNull(Pairing.match(listing, volumes))
            assertFalse(Pairing.unchanged(target.copy(uuid = uuid), listing, volumes))
            assertFalse(Pairing.gone(target.copy(uuid = uuid), "", emptyList()))
        }
    }

    @Test fun horizontalPaddingAndBlankLinesDoNotChangeSingleRecordIdentity() {
        for (row in listOf(mounted + "\n\n", "\n" + mounted, " " + mounted + "\t",
            mounted.replace(" mounted ", "  mounted  "), mounted.replace(" mounted ", "\tmounted\t"),
            "\t \r\n  public:8,1\t  mounted\t 1234-ABCD  \t\r\n\t \r\n")) {
            assertTrue(Pairing.unchanged(target, row, listOf(local)))
            assertTrue(Pairing.gone(target, row.replace("mounted", "unmounted"), listOf(out)))
        }
    }

    @Test fun errorsDuplicateRecordsAndExtraTokensInvalidateTheWholeListing() {
        for (listing in listOf("Error: permission denied", "warning\n" + mounted, mounted + "\nerror",
            mounted + "\n" + mounted, mounted + "\npublic:8,2 mounted 1234-AAAA",
            "\t" + mounted + "\r\n \t\r\n" + mounted + "\t", mounted + " extra", mounted + "\textra",
            mounted.replace(" mounted ", "\nmounted "), mounted.replace(" mounted ", " mounted\r\n"),
            mounted.replace(" mounted ", "\u000bmounted "), mounted.replace(" mounted ", "\u000cmounted "),
            "public:8,1 mounted  \t", "public:8,1 mounted null", "public:8,1 mounted 1234-abCd\u0000",
            mounted.replace(" mounted ", " MOUNTED "), "public:8,1 mounted")) {
            assertNull(Pairing.match(listing, listOf(local)))
            assertFalse(Pairing.gone(target, listing.replace(" mounted", " unmounted"), listOf(out)))
        }
    }

    @Test fun onlyTwoAgreedMountedStatesAreValidAndTheOriginalModeIsPinned() {
        val readOnly = target.copy(state = "mounted_ro")
        val row = mounted.replace("mounted", "mounted_ro")
        val roVolume = local.copy(state = "mounted_ro")
        assertEquals(readOnly, Pairing.match(row, listOf(roVolume)))
        assertTrue(Pairing.unchanged(readOnly, row, listOf(roVolume)))
        assertFalse(Pairing.unchanged(readOnly, mounted, listOf(local)))
        assertFalse(Pairing.unchanged(target, row, listOf(roVolume)))
        assertNull(Pairing.match(row, listOf(local)))
        assertNull(Pairing.match(mounted, listOf(roVolume)))
        assertTrue(Pairing.gone(readOnly, unmounted, listOf(out)))
        assertTrue(Pairing.gone(readOnly, "", emptyList()))
        assertFalse(Pairing.gone(readOnly, row, emptyList()))
        assertFalse(Pairing.gone(readOnly, "", listOf(roVolume)))
        for (state in listOf("checking", "ejecting", "mounted_rw", "unmounted", "unknown", "MOUNTED_RO")) {
            val invalid = mounted.replace("mounted", state)
            assertNull(Pairing.match(invalid, listOf(local.copy(state = state))))
            assertFalse(Pairing.gone(target.copy(state = state), "", emptyList()))
        }
    }

    @Test fun matchingRequiresExactlyOneRemovableMountedVolume() {
        assertNull(Pairing.match("", listOf(local)))
        assertNull(Pairing.match(mounted, emptyList()))
        assertNull(Pairing.match(mounted, listOf(local, local)))
        assertNull(Pairing.match(mounted, listOf(local, out.copy(removable = false))))
        for (v in listOf(local.copy(uuid = null), local.copy(uuid = "AAAA-BBBB"),
            local.copy(uuid = "1234-ABCD "), local.copy(removable = false))) {
            assertNull(Pairing.match(mounted, listOf(v)))
        }
        for (state in listOf("unmounted", "mounted_ro", "ejecting", "checking", "removed", "unknown")) {
            assertNull(Pairing.match(mounted.replace("mounted", state), listOf(local)))
            assertNull(Pairing.match(mounted, listOf(local.copy(state = state))))
        }
    }

    @Test fun baselineRequiresBothSourcesEmpty() {
        for (blank in listOf("", "\n", " \t\r\n\n")) {
            assertTrue(Pairing.empty(blank, emptyList()))
            assertFalse(Pairing.empty(blank, listOf(out)))
        }
        for (line in listOf(mounted, unmounted, "error", "null", "\u0000", "\u200b")) {
            assertFalse(Pairing.empty(line, emptyList()))
        }
    }

    @Test fun unchangedPinsBothIdentityComponentsAndBothMountedStates() {
        assertTrue(Pairing.unchanged(target, mounted, listOf(local)))
        assertFalse(Pairing.unchanged(target, mounted.replace("8,1", "8,2"), listOf(local)))
        assertFalse(Pairing.unchanged(target, mounted.replace(target.uuid, "AAAA-BBBB"),
            listOf(local.copy(uuid = "AAAA-BBBB"))))
        assertFalse(Pairing.unchanged(target, mounted, listOf(out)))
        assertFalse(Pairing.unchanged(target, unmounted, listOf(local)))
        assertFalse(Pairing.unchanged(target, "", emptyList()))
    }

    @Test fun disappearanceAndConfirmedUnmountCanArriveInEitherOrder() {
        for (listing in listOf("", "\r\n", unmounted.replace(target.uuid, "1234-ABCD") + "\n")) {
            assertTrue(Pairing.gone(target, listing, emptyList()))
            assertTrue(Pairing.gone(target, listing, listOf(out)))
        }
    }

    @Test fun oneUnsettledSourceAlwaysBlocksGone() {
        for (state in listOf("mounted", "mounted_ro", "ejecting", "checking", "removed", "unknown")) {
            val listing = unmounted.replace("unmounted", state)
            assertFalse(Pairing.gone(target, listing, emptyList()))
            assertFalse(Pairing.gone(target, listing, listOf(out)))
            assertFalse(Pairing.gone(target, "", listOf(out.copy(state = state))))
            assertFalse(Pairing.gone(target, unmounted, listOf(out.copy(state = state))))
        }
    }

    @Test fun anotherIdentityOrAmbiguousUnmountIsNeverAccepted() {
        for (listing in listOf(unmounted.replace("8,1", "8,2"), unmounted.replace(target.uuid, "AAAA-BBBB"),
            unmounted + "\n" + unmounted, unmounted + "\nmalformed", "public:8,1 unmounted null")) {
            assertFalse(Pairing.gone(target, listing, listOf(out)))
            assertFalse(Pairing.gone(target, listing, emptyList()))
        }
        for (volumes in listOf(listOf(out, out), listOf(out.copy(removable = false)),
            listOf(out.copy(uuid = null)), listOf(out.copy(uuid = "AAAA-BBBB")))) {
            assertFalse(Pairing.gone(target, unmounted, volumes))
            assertFalse(Pairing.gone(target, "", volumes))
        }
    }

    @Test fun accidentalStringFormattingDoesNotIncludeIdentifiers() {
        assertFalse(target.toString().contains(target.uuid))
        assertFalse(target.toString().contains(target.id))
        assertFalse(local.toString().contains(requireNotNull(local.uuid)))
    }

    @Test fun honorColonAddressIsDecodedButOriginalTokenIsPinned() {
        val item=Target("public:8:97", "ABCD-0198")
        val data="public:8:97 mounted ABCD-0198"
        val list=listOf(LocalVolume("abcd-0198",true,"mounted"))
        assertEquals(item,Pairing.match(data,list))
        assertEquals("8:97",Pairing.address(item.id))
        assertEquals("sdg",Pairing.diskName(item))
        assertEquals(96,Pairing.diskMinor(item))
        assertEquals(data,Pairing.publicRows("emulated:0 mounted null\n"+data))
        assertFalse(Pairing.unchanged(item,data.replace("8:97","8,97"),list))
        assertTrue(Pairing.gone(item,"public:8:97 unmounted ABCD-0198",emptyList()))
        assertFalse(Pairing.gone(item,"public:8,97 unmounted ABCD-0198",emptyList()))
    }
}
