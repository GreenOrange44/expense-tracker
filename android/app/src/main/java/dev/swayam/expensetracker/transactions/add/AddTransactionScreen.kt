@file:OptIn(ExperimentalMaterial3Api::class)

package dev.swayam.expensetracker.transactions.add

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.swayam.expensetracker.data.db.TransactionKind
import dev.swayam.expensetracker.setup.Choice
import dev.swayam.expensetracker.ui.AppViewModelFactory

@Composable
fun AddTransactionScreen(
    onDone: () -> Unit,
    viewModel: AddTransactionViewModel = viewModel(factory = AppViewModelFactory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // A "side effect": when `saved` becomes true, navigate back once.
    // LaunchedEffect re-runs only when its key (saved) changes, not on every redraw.
    LaunchedEffect(state.form.saved) {
        if (state.form.saved) onDone()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add transaction") },
                navigationIcon = { TextButton(onClick = onDone) { Text("Cancel") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.form.kind == TransactionKind.EXPENSE,
                    onClick = { viewModel.onKindChange(TransactionKind.EXPENSE) },
                    label = { Text("Expense") },
                )
                FilterChip(
                    selected = state.form.kind == TransactionKind.INCOME,
                    onClick = { viewModel.onKindChange(TransactionKind.INCOME) },
                    label = { Text("Income") },
                )
            }

            OutlinedTextField(
                value = state.form.amountText,
                onValueChange = viewModel::onAmountChange,
                label = { Text("Amount (₹)") },
                isError = state.form.amountError != null,
                supportingText = { state.form.amountError?.let { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            ChipPicker("Account", state.accounts, state.selectedAccountId, viewModel::onAccountChange)
            ChipPicker("Category", state.categories, state.form.categoryId, viewModel::onCategoryChange)

            OutlinedTextField(
                value = state.form.note,
                onValueChange = viewModel::onNoteChange,
                label = { Text("Note (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = viewModel::save,
                enabled = !state.form.isSaving,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }
        }
    }
}

@Composable
private fun ChipPicker(title: String, choices: List<Choice>, selectedId: String?, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(choices, key = { it.id }) { choice ->
                FilterChip(
                    selected = choice.id == selectedId,
                    onClick = { onSelect(choice.id) },
                    label = { Text(choice.label) },
                )
            }
        }
    }
}
