@file:OptIn(ExperimentalMaterial3Api::class)

package dev.swayam.expensetracker.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.swayam.expensetracker.data.db.IdentifierKind
import dev.swayam.expensetracker.ui.AppViewModelFactory

@Composable
fun AccountsScreen(
    onBack: () -> Unit,
    viewModel: AccountsViewModel = viewModel(factory = AppViewModelFactory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val f = state.form

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Accounts") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionTitle("My accounts") }
            items(state.accounts, key = { it.id }) { a ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(a.name, style = MaterialTheme.typography.bodyLarge)
                        val bank = SUPPORTED_BANKS.firstOrNull { it.first == a.institution }?.second
                        val detail = listOfNotNull(bank, a.last4.firstOrNull()?.let { "ending $it" }).joinToString(" · ")
                        Text(detail.ifEmpty { "Cash" }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Add a bank account", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SUPPORTED_BANKS.forEach { (id, label) ->
                                FilterChip(selected = f.bank == id, onClick = { viewModel.onBank(id) }, label = { Text(label) })
                            }
                        }
                        OutlinedTextField(
                            value = f.accountName, onValueChange = viewModel::onAccountName,
                            label = { Text("Name (optional), e.g. HDFC Savings") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = f.last4, onValueChange = viewModel::onLast4,
                            label = { Text("Last 4 digits of account number") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(onClick = viewModel::addAccount, modifier = Modifier.fillMaxWidth()) { Text("Add account") }
                        FeedbackLine(f.accountFeedback)
                    }
                }
            }

            item { SectionTitle("This is me") }
            item {
                Text(
                    "Payments to these are transfers between your own accounts, not spending. " +
                        "Stored only in this app's private database on your phone.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            items(state.selfIdentifiers, key = { it.id }) { row ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                            Text(row.value, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (row.kind == IdentifierKind.VPA) "UPI ID" else "Name as banks print it",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = { viewModel.removeIdentifier(row.id) }) { Text("Remove") }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = f.identifierKind == IdentifierKind.HOLDER_NAME,
                                onClick = { viewModel.onIdentifierKind(IdentifierKind.HOLDER_NAME) },
                                label = { Text("My name") },
                            )
                            FilterChip(
                                selected = f.identifierKind == IdentifierKind.VPA,
                                onClick = { viewModel.onIdentifierKind(IdentifierKind.VPA) },
                                label = { Text("My UPI ID") },
                            )
                        }
                        OutlinedTextField(
                            value = f.identifierValue, onValueChange = viewModel::onIdentifierValue,
                            label = { Text(if (f.identifierKind == IdentifierKind.VPA) "e.g. name@okhdfcbank" else "e.g. SWAYAM CHAURASIA") },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                        Button(onClick = viewModel::addIdentifier, modifier = Modifier.fillMaxWidth()) { Text("Add") }
                        FeedbackLine(f.identifierFeedback)
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackLine(feedback: Feedback?) {
    feedback ?: return
    Text(
        feedback.text,
        color = if (feedback.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun SectionTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
