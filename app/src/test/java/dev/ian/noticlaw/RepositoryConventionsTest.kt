package dev.ian.noticlaw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class RepositoryConventionsTest {

    @Test
    fun packageLayerBoundariesAreRespected() {
        val mainRoot = appFile("src/main/java/dev/ian/noticlaw")

        assertNoForbiddenImports(
            dir = File(mainRoot, "privacy"),
            forbiddenPrefixes = listOf(
                "dev.ian.noticlaw.ui.",
                "dev.ian.noticlaw.service.",
                "dev.ian.noticlaw.data.",
                "dev.ian.noticlaw.forward.",
                "dev.ian.noticlaw.ai.",
                "dev.ian.noticlaw.domain."
            )
        )
        assertNoForbiddenImports(
            dir = File(mainRoot, "domain"),
            forbiddenPrefixes = listOf(
                "dev.ian.noticlaw.ui.",
                "dev.ian.noticlaw.service.",
                "dev.ian.noticlaw.data.",
                "dev.ian.noticlaw.forward.",
                "dev.ian.noticlaw.ai.remote."
            )
        )
        assertNoForbiddenImports(
            dir = File(mainRoot, "ai"),
            forbiddenPrefixes = listOf(
                "dev.ian.noticlaw.ui.",
                "dev.ian.noticlaw.service.",
                "dev.ian.noticlaw.data.",
                "dev.ian.noticlaw.forward."
            )
        )
        assertNoForbiddenImports(
            dir = File(mainRoot, "forward"),
            forbiddenPrefixes = listOf(
                "dev.ian.noticlaw.ui.",
                "dev.ian.noticlaw.service.",
                "dev.ian.noticlaw.ai.local."
            )
        )
    }

    @Test
    fun kotlinSourcesUseSpacesNotTabs() {
        val sourceDirs = listOf(
            appFile("src/main/java"),
            appFile("src/dev/java"),
            appFile("src/test/java")
        ).filter(File::exists)

        val filesWithTabs = sourceDirs.flatMap { dir ->
            dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { it.readText().contains('\t') }
                .map(File::getPath)
                .toList()
        }
        assertEquals("Kotlin files must use 4-space indentation, never tabs", emptyList<String>(), filesWithTabs)
    }

    @Test
    fun unitTestsUseJUnit4AndTestSuffix() {
        val testDir = appFile("src/test/java")
        val junit5Import = Regex("""^\s*import\s+org\.junit\.jupiter\.""", RegexOption.MULTILINE)
        val violations = mutableListOf<String>()

        testDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText()
                if (junit5Import.containsMatchIn(text)) {
                    violations += "${file.name} uses JUnit 5 instead of JUnit 4"
                }
                if (Regex("""^\s*@Test\b""", RegexOption.MULTILINE).containsMatchIn(text)) {
                    if (!file.name.endsWith("Test.kt")) {
                        violations += "${file.name} declares @Test but does not end with Test.kt"
                    }
                    if (!text.contains("import org.junit.Test")) {
                        violations += "${file.name} uses @Test without org.junit.Test"
                    }
                }
            }
        assertEquals("Unit test convention violations", emptyList<String>(), violations)
    }

    @Test
    fun resourceNamesFollowSnakeCase() {
        val snakeCase = Regex("^[a-z][a-z0-9_]*$")
        val violations = mutableListOf<String>()

        listOf(
            appFile("src/main/res/values/strings.xml"),
            appFile("src/main/res/values-zh/strings.xml"),
            appFile("src/main/res/values-zh-rCN/strings.xml")
        ).forEach { file ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val name = nodes.item(i).attributes.getNamedItem("name")?.nodeValue.orEmpty()
                if (!snakeCase.matches(name)) {
                    violations += "${file.parentFile?.name}/${file.name}: string '$name' is not snake_case"
                }
            }
        }

        val drawableDir = appFile("src/main/res/drawable")
        drawableDir.listFiles().orEmpty()
            .filter(File::isFile)
            .forEach { file ->
                if (!snakeCase.matches(file.nameWithoutExtension)) {
                    violations += "drawable/${file.name} is not snake_case"
                }
            }

        assertEquals("Resource naming violations", emptyList<String>(), violations)
    }

    @Test
    fun unitReturningComposablesUsePascalCase() {
        val uiDir = appFile("src/main/java/dev/ian/noticlaw/ui")
        val funDecl = Regex("""^\s*(?:(?:private|internal|public)\s+)?fun\s+(?:[A-Za-z0-9_<>.]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(""")
        val violations = mutableListOf<String>()

        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val lines = file.readLines()
                for (i in lines.indices) {
                    if (lines[i].trim() != "@Composable") continue
                    val nextIndex = (i + 1 until lines.size)
                        .firstOrNull { !lines[it].trim().startsWith("@") && lines[it].isNotBlank() }
                        ?: continue
                    val match = funDecl.find(lines[nextIndex]) ?: continue
                    val name = match.groupValues[1]
                    val signature = lines.subList(nextIndex, minOf(nextIndex + 12, lines.size))
                        .joinToString(" ")
                    val headerBeforeBody = signature.substringBefore('{').substringBefore('=')
                    val afterParams = headerBeforeBody.substringAfterLast(')')
                    val returnsValue = afterParams.contains(':') && !afterParams.substringAfter(':').trim().startsWith("Unit")
                    if (!returnsValue && !name.first().isUpperCase()) {
                        violations += "${file.name}:${nextIndex + 1}: Unit @Composable '$name' must use PascalCase"
                    }
                }
            }

        assertEquals("Composable naming violations", emptyList<String>(), violations)
    }

    private fun assertNoForbiddenImports(dir: File, forbiddenPrefixes: List<String>) {
        assertTrue("Expected directory ${dir.path} to exist", dir.exists())
        val violations = mutableListOf<String>()
        dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines()
                    .filter { it.startsWith("import ") }
                    .forEach { line ->
                        val imported = line.removePrefix("import ").trim()
                        forbiddenPrefixes.forEach { forbidden ->
                            if (imported.startsWith(forbidden)) {
                                violations += "${file.name} imports forbidden $imported"
                            }
                        }
                    }
            }
        assertEquals("Architecture boundary violations in ${dir.name}", emptyList<String>(), violations)
    }

    private fun appFile(relativePath: String): File {
        val cwd = File("").absoluteFile
        return listOf(File(cwd, relativePath), File(cwd, "app/$relativePath"))
            .firstOrNull(File::exists)
            ?: error("Could not locate app/$relativePath from ${cwd.path}")
    }
}
