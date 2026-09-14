package dev.ian.noticlaw.privacy

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import dev.ian.noticlaw.BuildConfig

data class PrivacyStatus(
    val distribution: String,
    val networkPermissionGranted: Boolean,
    val remoteAiEnabled: Boolean,
    val telemetryEnabled: Boolean,
    val modelMode: String
) {
    companion object {
        fun from(context: Context): PrivacyStatus {
            val internetPermission = context.packageManager.checkPermission(
                Manifest.permission.INTERNET,
                context.packageName
            ) == PackageManager.PERMISSION_GRANTED
            return PrivacyStatus(
                distribution = BuildConfig.DISTRIBUTION,
                networkPermissionGranted = internetPermission,
                remoteAiEnabled = BuildConfig.REMOTE_AI_ENABLED,
                telemetryEnabled = BuildConfig.TELEMETRY_ENABLED,
                modelMode = "LOCAL"
            )
        }
    }
}
