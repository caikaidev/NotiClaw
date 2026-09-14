package dev.ian.noticlaw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationTest {

    @Test
    fun simplifiedChineseTranslationsAreComplete() {
        val baseDir = findAppSrcDir()
        val defaultStringsFile = File(baseDir, "main/res/values/strings.xml")
        val zhCnStringsFile = File(baseDir, "main/res/values-zh-rCN/strings.xml")
        val zhStringsFile = File(baseDir, "main/res/values-zh/strings.xml")

        assertTrue("Default strings.xml should exist", defaultStringsFile.exists())
        assertTrue("values-zh-rCN/strings.xml should exist", zhCnStringsFile.exists())
        assertTrue("values-zh/strings.xml should exist", zhStringsFile.exists())

        val defaultStrings = parseStringsXml(defaultStringsFile)
        val zhCnStrings = parseStringsXml(zhCnStringsFile)
        val zhStrings = parseStringsXml(zhStringsFile)

        assertTrue("Default strings should not be empty", defaultStrings.isNotEmpty())

        val missingZhCn = defaultStrings.keys - zhCnStrings.keys
        assertTrue("values-zh-rCN missing keys: $missingZhCn", missingZhCn.isEmpty())

        val missingZh = defaultStrings.keys - zhStrings.keys
        assertTrue("values-zh missing keys: $missingZh", missingZh.isEmpty())

        // Check placeholders match
        val placeholderRegex = Regex("%(\\d+\\$[sdf]|s|d)")
        for ((key, englishValue) in defaultStrings) {
            val expectedPlaceholders = placeholderRegex.findAll(englishValue).map { it.value }.toSet()

            val zhCnValue = zhCnStrings[key]
            assertTrue("Key '$key' in zh-rCN should not be blank", !zhCnValue.isNullOrBlank())
            val zhCnPlaceholders = placeholderRegex.findAll(zhCnValue.orEmpty()).map { it.value }.toSet()
            assertEquals("Placeholder mismatch for '$key' in zh-rCN", expectedPlaceholders, zhCnPlaceholders)

            val zhValue = zhStrings[key]
            assertTrue("Key '$key' in zh should not be blank", !zhValue.isNullOrBlank())
            val zhPlaceholders = placeholderRegex.findAll(zhValue.orEmpty()).map { it.value }.toSet()
            assertEquals("Placeholder mismatch for '$key' in zh", expectedPlaceholders, zhPlaceholders)
        }
    }

    private fun findAppSrcDir(): File {
        val cwd = File("").absoluteFile
        val candidateInModule = File(cwd, "src")
        if (candidateInModule.exists()) {
            return candidateInModule
        }
        val candidateInRoot = File(cwd, "app/src")
        if (candidateInRoot.exists()) {
            return candidateInRoot
        }
        error("Could not find app src directory from ${cwd.path}")
    }

    private fun parseStringsXml(file: File): Map<String, String> {
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val doc = builder.parse(file)
        val nodes = doc.getElementsByTagName("string")
        val result = mutableMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val item = nodes.item(i)
            val name = item.attributes.getNamedItem("name")?.nodeValue ?: continue
            val text = item.textContent
            result[name] = text
        }
        return result
    }
}
