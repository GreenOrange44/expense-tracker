package dev.swayam.expensetracker.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.swayam.expensetracker.ExpenseTrackerApp
import dev.swayam.expensetracker.accounts.AccountsViewModel
import dev.swayam.expensetracker.transactions.add.AddTransactionViewModel
import dev.swayam.expensetracker.transactions.list.TransactionListViewModel

/**
 * ViewModels are created by the framework, not by us, because it has to reuse the same
 * instance across screen rotations. This factory tells the framework how to build each
 * one, using the objects in AppContainer.
 */
val AppViewModelFactory: ViewModelProvider.Factory = viewModelFactory {
    initializer {
        val c = app().container
        TransactionListViewModel(
            c.transactionRepository, c.rawEventDao, c.ingestionPipeline, c.ingestionScheduler, c.displayZone,
        )
    }
    initializer {
        val c = app().container
        AddTransactionViewModel(c.transactionRepository, c.setupRepository)
    }
    initializer {
        val c = app().container
        AccountsViewModel(c.setupRepository, c.ingestionPipeline, c.ingestionScheduler)
    }
}

private fun CreationExtras.app(): ExpenseTrackerApp =
    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as ExpenseTrackerApp
