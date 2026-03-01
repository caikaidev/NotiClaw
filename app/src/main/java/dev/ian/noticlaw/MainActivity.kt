package dev.ian.noticlaw

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.rememberNavController
import dev.ian.noticlaw.ui.navigation.NotiClawNavGraph
import dev.ian.noticlaw.ui.theme.NotiClawTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            NotiClawTheme {
                val navController = rememberNavController()
                NotiClawNavGraph(navController = navController)
            }
        }
    }
}