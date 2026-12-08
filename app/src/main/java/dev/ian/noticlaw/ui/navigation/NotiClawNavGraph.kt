package dev.ian.noticlaw.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import dev.ian.noticlaw.ui.auditlog.AuditLogScreen
import dev.ian.noticlaw.ui.corpus.CorpusScreen
import dev.ian.noticlaw.ui.home.HomeScreen
import dev.ian.noticlaw.ui.onboarding.OnboardingStore
import dev.ian.noticlaw.ui.onboarding.PermissionOnboardingScreen
import dev.ian.noticlaw.ui.settings.SettingsScreen

@Composable
fun NotiClawNavGraph(navController: NavHostController) {
    val context = LocalContext.current
    val startDestination = remember {
        if (OnboardingStore(context.applicationContext).isCompleted) Routes.HOME else Routes.ONBOARDING
    }
    NavHost(
        navController = navController,
        startDestination = startDestination
    ) {
        composable(Routes.ONBOARDING) {
            PermissionOnboardingScreen(
                onFinish = {
                    if (navController.previousBackStackEntry != null) {
                        navController.popBackStack()
                    } else {
                        navController.navigate(Routes.HOME) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                        }
                    }
                }
            )
        }
        composable(Routes.HOME) {
            HomeScreen(
                onNavigateToSettings = { navController.navigate(Routes.SETTINGS) },
                onNavigateToAuditLog = { navController.navigate(Routes.AUDIT_LOG) },
                onNavigateToCorpus = { navController.navigate(Routes.CORPUS) }
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onOpenPermissions = { navController.navigate(Routes.ONBOARDING) }
            )
        }
        composable(Routes.AUDIT_LOG) {
            AuditLogScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.CORPUS) {
            CorpusScreen(onBack = { navController.popBackStack() })
        }
    }
}
