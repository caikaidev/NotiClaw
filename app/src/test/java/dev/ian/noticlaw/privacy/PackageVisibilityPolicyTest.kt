package dev.ian.noticlaw.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PackageVisibilityPolicyTest {

    @Test
    fun manifestUsesScopedLauncherVisibilityWithoutQueryAllPackages() {
        val manifest = findManifest().readText()

        assertFalse(manifest.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertTrue(manifest.contains("<queries>"))
        assertTrue(manifest.contains("android.intent.action.MAIN"))
        assertTrue(manifest.contains("android.intent.category.LAUNCHER"))
    }

    private fun findManifest(): File {
        val cwd = File("").absoluteFile
        return listOf(
            File(cwd, "src/main/AndroidManifest.xml"),
            File(cwd, "app/src/main/AndroidManifest.xml")
        ).firstOrNull(File::exists)
            ?: error("Could not find AndroidManifest.xml from ${cwd.path}")
    }
}
