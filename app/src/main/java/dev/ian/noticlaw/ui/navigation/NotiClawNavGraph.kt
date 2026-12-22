package dev.ian.noticlaw.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import dev.ian.noticlaw.ui.auditlog.AuditLogScreen
import dev.ian.noticlaw.ui.corpus.CorpusScreen
import dev.ian.noticlaw.ui.home.HomeScreen
import dev.ian.noticlaw.ui.messages.MessageSamplesScreen
import dev.ian.noticlaw.ui.onboarding.OnboardingStore
import dev.ian.noticlaw.ui.onboarding.PermissionOnboardingScreen
import dev.ian.noticlaw.ui.settings.SettingsScreen
import dev.ian.noticlaw.ui.status.StatusScreen
import dev.ian.noticlaw.ui.theme.NotiClawMotion

@Composable
fun NotiClawNavGraph(navController: NavHostController, openStatusRequests: Int = 0) {
    val context = LocalContext.current
    val startDestination = remember {
        if (OnboardingStore(context.applicationContext).isCompleted) Routes.HOME else Routes.ONBOARDING
    }
    LaunchedEffect(openStatusRequests) {
        if (openStatusRequests > 0 && startDestination == Routes.HOME) {
            navController.navigate(Routes.STATUS) { launchSingleTop = true }
        }
    }
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = { NotiClawMotion.sharedAxisXEnter(forward = true) },
        exitTransition = { NotiClawMotion.sharedAxisXExit(forward = true) },
        popEnterTransition = { NotiClawMotion.sharedAxisXEnter(forward = false) },
        popExitTransition = { NotiClawMotion.sharedAxisXExit(forward = false) }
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
                onNavigateToSettings = { navController.navigate(Routes.settings()) },
                onNavigateToMonitoredApps = { navController.navigate(Routes.settings("apps")) },
                onNavigateToForwardSettings = { navController.navigate(Routes.settings("forward")) },
                onNavigateToModelSettings = { navController.navigate(Routes.settings("model")) },
                onNavigateToAuditLog = { navController.navigate(Routes.AUDIT_LOG) },
                onNavigateToCorpus = { navController.navigate(Routes.CORPUS) },
                onNavigateToStatus = { navController.navigate(Routes.STATUS) },
                onNavigateToMessageSamples = { navController.navigate(Routes.MESSAGE_SAMPLES) }
            )
        }
        composable(Routes.STATUS) {
            StatusScreen(
                onBack = { navController.popBackStack() },
                onOpenForwardSettings = { navController.navigate(Routes.settings("forward")) }
            )
        }
        composable(Routes.MESSAGE_SAMPLES) {
            MessageSamplesScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = Routes.SETTINGS_ROUTE,
            arguments = listOf(
                navArgument(Routes.SETTINGS_PAGE_ARG) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val initialPageKey = backStackEntry.arguments?.getString(Routes.SETTINGS_PAGE_ARG)
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onOpenPermissions = { navController.navigate(Routes.ONBOARDING) },
                initialPageKey = initialPageKey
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
