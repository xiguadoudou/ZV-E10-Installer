package com.zve10.szcheck

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import javax.net.ssl.HttpsURLConnection

/** Real release metadata + file fetch. Never loads a .so or talks to a camera. */
class GitHubDownloadTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun firstUseRestartAndCorruptionRecovery() {
        val folder = tmp.newFolder("plugins")
        val calls = mutableListOf<String>()
        fun freshClient() = PluginClient(PluginCache(folder), open = { url ->
            calls.add(url.host)
            url.openConnection() as HttpsURLConnection
        })

        val first = freshClient().latest {}
        assertEquals(PluginSource.FIRST, first.source)
        assertTrue(first.cacheSaved)
        assertEquals(first.release.size, first.bytes.size)
        println("Verified ${first.release.tag} / ${first.bytes.size} B / SHA-256 ${first.release.sha256}")
        println("First use: $calls")

        calls.clear()
        val second = freshClient().latest {}
        assertEquals(PluginSource.LOCAL, second.source)
        assertArrayEquals(first.bytes, second.bytes)
        assertEquals(listOf("api.github.com"), calls)
        println("New client, unchanged release: $calls / 0 asset requests")

        val path = PluginCache(folder).entry
        RandomAccessFile(path, "rw").use { file ->
            val offset = file.length() - 7
            file.seek(offset)
            val altered = file.readByte().toInt() xor 1
            file.seek(offset)
            file.writeByte(altered)
        }
        calls.clear()
        val repaired = freshClient().latest {}
        assertEquals(PluginSource.REPLACED, repaired.source)
        assertTrue(calls.contains("github.com"))
        assertArrayEquals(first.bytes, repaired.bytes)
        assertEquals(PluginSource.LOCAL, PluginCache(folder).lookup(first.release).source)
        println("One corrupted byte: $calls / repaired and reverified")
    }
}
