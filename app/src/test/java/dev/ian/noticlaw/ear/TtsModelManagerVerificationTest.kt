package dev.ian.noticlaw.ear

import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.TtsModelPackSpec
import dev.ian.noticlaw.domain.ear.TtsModelTier
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TtsModelManagerVerificationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun catalogEntriesAreCommercialSafeAndHaveValidSha256Digests() {
        val hex64 = Regex("^[0-9a-f]{64}$")
        assertTrue(hex64.matches(EarTtsCatalog.US_ENGLISH_LEXICON.sha256))
        assertEquals("Apache-2.0", EarTtsCatalog.US_ENGLISH_LEXICON.licenseName)

        EarTtsCatalog.allSpecs().forEach { spec ->
            assertEquals("Apache-2.0", spec.licenseName)
            assertTrue("Expected 64-char sha256 for ${spec.packId}", hex64.matches(spec.archiveSha256))
            assertTrue(spec.voices.isNotEmpty())
            assertTrue(spec.voices.all { it.licenseName == "Apache-2.0" })
            assertEquals(spec.defaultSpeakerId, spec.resolveSpeakerId(spec.defaultSpeakerId))
            assertEquals(spec.defaultSpeakerId, spec.resolveSpeakerId(999))
        }
    }

    @Test
    fun extractsTarBz2StripsEspeakDataAndVerifiesManifestIntegrity() {
        val root = tempFolder.newFolder("tts_models")
        val lexicon = File(root, "shared/${EarTtsCatalog.US_ENGLISH_LEXICON.fileName}").apply {
            parentFile?.mkdirs()
            writeText("hello h ə l oʊ\n")
        }
        val spec = EarTtsCatalog.LIGHTWEIGHT
        val tarBz2Bytes = buildTarBz2(
            mapOf(
                "${spec.packId}/${spec.modelFileName}" to "MODEL_BYTES".toByteArray(),
                "${spec.packId}/${spec.voicesFileName}" to "VOICES_BYTES".toByteArray(),
                "${spec.packId}/${spec.tokensFileName}" to "a 1\n".toByteArray(),
                "${spec.packId}/espeak-ng-data/phontab" to "SHOULD_SKIP".toByteArray()
            )
        )

        val manager = createTestManager(root)
        val installed = manager.extractAndActivateArchive(
            spec = spec,
            archiveInput = ByteArrayInputStream(tarBz2Bytes),
            lexiconFile = lexicon,
            archiveSha256 = spec.archiveSha256
        )

        assertTrue(installed.modelFile.isFile)
        assertTrue(installed.voicesFile.isFile)
        assertTrue(installed.tokensFile.isFile)
        assertFalse(
            "espeak-ng-data must be skipped on extraction",
            File(installed.directory, "phontab").exists()
        )
        assertNotNull(manager.resolveVerifiedModel(TtsModelTier.LIGHTWEIGHT))

        // Corrupting a model file (size mismatch) must fail integrity check cleanly (returns null, no throw).
        installed.modelFile.writeText("CORRUPTED")
        assertNull(manager.resolveVerifiedModel(TtsModelTier.LIGHTWEIGHT))
    }

    @Test
    fun extractsZipWithEmbeddedLexiconAndRejectsPathTraversal() {
        val root = tempFolder.newFolder("tts_zip")
        val spec = EarTtsCatalog.FLAGSHIP
        val validZip = buildZip(
            mapOf(
                "${spec.packId}/${spec.modelFileName}" to "KOKORO_MODEL".toByteArray(),
                "${spec.packId}/${spec.voicesFileName}" to "KOKORO_VOICES".toByteArray(),
                "${spec.packId}/${spec.tokensFileName}" to "a 1\n".toByteArray(),
                "${spec.packId}/${EarTtsCatalog.US_ENGLISH_LEXICON.fileName}" to "hi h aɪ\n".toByteArray()
            )
        )

        val manager = createTestManager(root)
        val installed = manager.extractAndActivateArchive(
            spec = spec,
            archiveInput = ByteArrayInputStream(validZip),
            lexiconFile = null,
            archiveSha256 = spec.archiveSha256
        )
        assertTrue(installed.lexiconFile.isFile)
        assertNotNull(manager.resolveVerifiedModel(TtsModelTier.FLAGSHIP))

        // Path traversal entry must throw SecurityException and not escape target dir.
        val evilZip = buildZip(
            mapOf(
                "../evil.txt" to "PWN".toByteArray(),
                "${spec.packId}/${spec.modelFileName}" to "M".toByteArray()
            )
        )
        var threwSecurity = false
        try {
            manager.extractAndActivateArchive(
                spec = spec,
                archiveInput = ByteArrayInputStream(evilZip),
                lexiconFile = installed.lexiconFile,
                archiveSha256 = spec.archiveSha256
            )
        } catch (_: SecurityException) {
            threwSecurity = true
        }
        assertTrue("Expected path traversal to be rejected", threwSecurity)
    }

    private fun createTestManager(root: File): TtsModelManager {
        val noAssetSource = object : TtsModelAssetSource {
            override fun resolveBundledPack(spec: TtsModelPackSpec): ResolvedTtsModel.AssetPack? = null
        }
        // Use a reflection-free stub: TtsModelManager only touches appContext in importVoicePack(uri).
        // Pass a dynamic proxy / mock? No, android.content.Context is in android.jar stub, so subclassing works in unit tests.
        val fakeContext = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir(): File = root.parentFile ?: root
        }
        return TtsModelManager(
            context = fakeContext,
            assetSource = noAssetSource,
            modelsRootDir = root
        )
    }

    private fun buildTarBz2(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(baos).use { bz2 ->
            TarArchiveOutputStream(bz2).use { tar ->
                entries.forEach { (name, data) ->
                    val entry = TarArchiveEntry(name).apply { size = data.size.toLong() }
                    tar.putArchiveEntry(entry)
                    tar.write(data)
                    tar.closeArchiveEntry()
                }
            }
        }
        return baos.toByteArray()
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
