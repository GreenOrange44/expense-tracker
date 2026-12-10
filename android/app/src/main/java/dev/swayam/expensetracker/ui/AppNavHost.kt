package dev.swayam.expensetracker.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.swayam.expensetracker.accounts.AccountsScreen
import dev.swayam.expensetracker.transactions.add.AddTransactionScreen
import dev.swayam.expensetracker.transactions.list.TransactionListScreen

/**
 * The app's map of screens. Each composable("route") is one destination.
 *
 * Every navigation action is wrapped in dropUnlessResumed { }. Why: as soon as a navigation
 * starts, the screen that started it stops being RESUMED, but it stays on screen and
 * tappable while the transition animation plays (~0.4 s). Without the guard, a double tap on
 * Cancel popped TWICE: the second pop removed the list screen itself and left a blank window
 * (test run ISS-05). A double tap on + would likewise open two Add screens. The guard runs
 * the action only while this screen is the resumed one, so each screen can navigate once.
 */
@Composable
fun AppNavHost() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = "transactions") {
        composable("transactions") {
            TransactionListScreen(
                onAddClick = dropUnlessResumed { nav.navigate("add") },
                onAccountsClick = dropUnlessResumed { nav.navigate("accounts") },
            )
        }
        composable("add") {
            AddTransactionScreen(onDone = dropUnlessResumed { nav.popBackStack() })
        }
        composable("accounts") {
            AccountsScreen(onBack = dropUnlessResumed { nav.popBackStack() })
        }
    }
}
