package dev.ian.noticlaw.ui.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

data class LaunchableApp(
    val packageName: String,
    val label: String
)

class LauncherAppRepository(
    private val packageManager: PackageManager,
    private val ownPackageName: String
) {
    fun loadApps(): List<LaunchableApp> {
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        return queryLauncherActivities(launcherIntent)
            .mapNotNull { resolveInfo ->
                val packageName = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null
                if (packageName == ownPackageName) {
                    return@mapNotNull null
                }
                val label = resolveInfo.loadLabel(packageManager)
                    .toString()
                    .trim()
                    .ifBlank { packageName }
                LaunchableApp(packageName = packageName, label = label)
            }
            .distinctBy(LaunchableApp::packageName)
            .sortedWith(
                compareBy<LaunchableApp> { it.label.lowercase(Locale.ROOT) }
                    .thenBy(LaunchableApp::packageName)
            )
    }

    @Suppress("DEPRECATION")
    private fun queryLauncherActivities(intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(0)
            )
        } else {
            packageManager.queryIntentActivities(intent, 0)
        }
}
