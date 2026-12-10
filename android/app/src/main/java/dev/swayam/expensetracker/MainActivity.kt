package dev.swayam.expensetracker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.swayam.expensetracker.ui.AppNavHost
import dev.swayam.expensetracker.ui.ExpenseTrackerTheme

/**
 * The single Activity: the window the OS gives us when the icon is tapped.
 * It only hands that window to Compose. All screens are composables inside it.
 *
 * Note: rotating the phone DESTROYS and recreates this Activity. That's why no state
 * lives here: it lives in ViewModels, which survive the rotation.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ExpenseTrackerTheme {
                AppNavHost()
            }
        }
    }
}
