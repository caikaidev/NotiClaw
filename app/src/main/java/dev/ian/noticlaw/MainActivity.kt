package dev.ian.noticlaw

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.navigation.compose.rememberNavController
import dev.ian.noticlaw.ear.EarPlaybackService
import dev.ian.noticlaw.service.KeepAliveService
import dev.ian.noticlaw.ui.navigation.NotiClawNavGraph
import dev.ian.noticlaw.ui.theme.NotiClawTheme

class MainActivity : ComponentActivity() {
    /** Bumped each time an intent asks for the status page, so the nav graph reacts once per request. */
    private val openStatusRequests = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) consumeOpenStatus(intent)
        setContent {
            NotiClawTheme {
                val navController = rememberNavController()
                NotiClawNavGraph(
                    navController = navController,
                    openStatusRequests = openStatusRequests.intValue
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeOpenStatus(intent)
    }

    override fun onResume() {
        super.onResume()
        // Starting from the foreground is always allowed, so this repairs a keep-alive
        // service that a background start could not bring back.
        val app = application as NotiClawApp
        KeepAliveService.sync(this, app.reliabilityConfigStore.config.value.keepAliveEnabled)
        // Reconcile changes missed while the process was cached, even with briefing off.
        app.headphoneStateMonitor.start()
        EarPlaybackService.sync(this, app.earConfigStore.config.value.enabled)
    }

    private fun consumeOpenStatus(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_STATUS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_STATUS)
            openStatusRequests.intValue += 1
        }
    }

    companion object {
        const val EXTRA_OPEN_STATUS = "dev.ian.noticlaw.OPEN_STATUS"
    }
}
