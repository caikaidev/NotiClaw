package dev.ian.noticlaw.ai.local

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelInfoCacheTest {
    @Test
    fun contentAddressedModelIsNeverHashed() {
        val sha = "a".repeat(64)
        val file = tempModel("noticlaw-$sha.litertlm")
        var hashes = 0
        val cache = ModelInfoCache { hashes++; "unused" }

        repeat(3) { assertEquals(sha, cache.infoFor(file).sha256) }

        assertEquals(0, hashes)
    }

    @Test
    fun otherModelIsHashedOnceWhileUnchanged() {
        val file = tempModel("legacy.litertlm")
        var hashes = 0
        val cache = ModelInfoCache { hashes++; "digest-$hashes" }

        repeat(5) { cache.infoFor(file) }
        assertEquals(1, hashes)

        file.appendBytes(byteArrayOf(1, 2, 3))
        assertEquals("digest-2", cache.infoFor(file).sha256)
        assertEquals(2, hashes)
    }

    @Test
    fun onlyExactDigestNamesAreTrusted() {
        assertEquals(null, ModelInfoCache.sha256FromFileName("noticlaw-abc.litertlm"))
        assertEquals(null, ModelInfoCache.sha256FromFileName("noticlaw-${"A".repeat(64)}.litertlm"))
        assertEquals("0".repeat(64), ModelInfoCache.sha256FromFileName("noticlaw-${"0".repeat(64)}.litertlm"))
    }

    private fun tempModel(name: String): File {
        val dir = Files.createTempDirectory("models").toFile().apply { deleteOnExit() }
        return File(dir, name).apply {
            writeBytes(ByteArray(16))
            deleteOnExit()
        }
    }
}
