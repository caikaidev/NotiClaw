package dev.ian.noticlaw.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import dev.ian.noticlaw.ui.auditlog.AuditLogScreen
import dev.ian.noticlaw.ui.home.HomeScreen
import dev.ian.noticlaw.ui.settings.SettingsScreen

@Composable
fun NotiClawNavGraph(navController: NavHostController) {
    NavHost(
        navController = navController,
        startDestination = Routes.HOME
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                onNavigateToSettings = { navController.navigate(Routes.SETTINGS) },
                onNavigateToAuditLog = { navController.navigate(Routes.AUDIT_LOG) }
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.AUDIT_LOG) {
            AuditLogScreen(onBack = { navController.popBackStack() })
        }
    }
}
