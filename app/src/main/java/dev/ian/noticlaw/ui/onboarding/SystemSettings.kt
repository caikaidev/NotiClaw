package dev.ian.noticlaw.ui.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import dev.ian.noticlaw.service.NotiGatewayService
import dev.ian.noticlaw.ui.utils.PermissionUtils
import java.util.Locale
import timber.log.Timber

object PermissionStatusReader {
    fun granted(context: Context): Set<PermissionStep> = buildSet {
        if (PermissionUtils.isNotificationListenerEnabled(context)) {
            add(PermissionStep.NOTIFICATION_ACCESS)
        }
        if (canPostNotifications(context)) add(PermissionStep.POST_NOTIFICATIONS)
        if (isIgnoringBatteryOptimizations(context)) add(PermissionStep.BATTERY_OPTIMIZATION)
    }

    private fun canPostNotifications(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return false
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }
}

/** Builds and launches the system or OEM screens where each step is granted. */
object SystemSettings {

    /** Tries each intent in order; OEM activities may be missing or unexported. */
    fun open(context: Context, candidates: List<Intent>): Boolean {
        for (intent in candidates) {
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return true
            } catch (e: ActivityNotFoundException) {
                Timber.d("event=settings_intent_unavailable intent=%s", intent)
            } catch (e: SecurityException) {
                Timber.d("event=settings_intent_denied intent=%s", intent)
            }
        }
        Timber.w("event=settings_intent_all_failed count=%d", candidates.size)
        return false
    }

    fun intentsFor(context: Context, step: PermissionStep): List<Intent> {
        val specific = when (step) {
            PermissionStep.NOTIFICATION_ACCESS -> notificationAccess(context)
            PermissionStep.POST_NOTIFICATIONS -> appNotificationSettings(context)
            PermissionStep.BATTERY_OPTIMIZATION -> batteryOptimization(context)
            PermissionStep.BACKGROUND_START -> backgroundStart()
            PermissionStep.LOCK_SCREEN -> lockScreen(context)
        }
        return specific + appDetails(context)
    }

    private fun notificationAccess(context: Context): List<Intent> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val component = ComponentName(context, NotiGatewayService::class.java)
            add(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    component.flattenToString()
                )
            )
        }
        add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun appNotificationSettings(context: Context): List<Intent> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            add(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        }
    }

    // The direct request dialog is only allowed when the permission is declared; the
    // play flavor strips it, so it falls back to the system-wide optimization list.
    @SuppressLint("BatteryLife")
    private fun batteryOptimization(context: Context): List<Intent> = buildList {
        val canRequestDirectly = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (canRequestDirectly) {
            add(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    "package:${context.packageName}".toUri()
                )
            )
        }
        add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    private fun backgroundStart(): List<Intent> {
        val components = when (manufacturer()) {
            "xiaomi", "redmi", "poco" -> listOf(
                "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity"
            )
            "huawei", "honor" -> listOf(
                "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity"
            )
            "oppo", "realme", "oneplus" -> listOf(
                "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
                "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity"
            )
            "vivo", "iqoo" -> listOf(
                "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
            )
            "samsung" -> listOf(
                "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity"
            )
            "meizu" -> listOf(
                "com.meizu.safe" to "com.meizu.safe.permission.SmartBGActivity"
            )
            else -> emptyList()
        }
        return components.map { (pkg, cls) -> Intent().setComponent(ComponentName(pkg, cls)) }
    }

    private fun lockScreen(context: Context): List<Intent> = buildList {
        if (manufacturer() in setOf("xiaomi", "redmi", "poco")) {
            add(
                Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.permissions.PermissionsEditorActivity"
                    )
                    .putExtra("extra_pkgname", context.packageName)
            )
        }
        addAll(appNotificationSettings(context))
    }

    private fun appDetails(context: Context): List<Intent> = listOf(
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
    )

    private fun manufacturer(): String = Build.MANUFACTURER.lowercase(Locale.ROOT)
}
