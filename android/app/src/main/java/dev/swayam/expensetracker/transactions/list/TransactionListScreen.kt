@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package dev.swayam.expensetracker.transactions.list

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.swayam.expensetracker.core.Money
import dev.swayam.expensetracker.data.db.FailedSummary
import dev.swayam.expensetracker.data.db.ReviewState
import dev.swayam.expensetracker.data.db.TransactionKind
import dev.swayam.expensetracker.data.db.TransactionListRow
import dev.swayam.expensetracker.ui.AppViewModelFactory
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * "Stateful" wrapper: gets the ViewModel and collects its state.
 * collectAsStateWithLifecycle = watch the StateFlow, but only while the screen is
 * visible (it stops when the app goes to the background).
 */
@Composable
fun TransactionListScreen(
    onAddClick: () -> Unit,
    onAccountsClick: () -> Unit,
    viewModel: TransactionListViewModel = viewModel(factory = AppViewModelFactory),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // Runtime permission: the OS shows its own dialog; we get the answer in this callback.
    val context = LocalContext.current
    var smsGranted by remember { mutableStateOf(hasSmsPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        smsGranted = results.values.all { it }
        if (smsGranted) viewModel.onSmsPermissionGranted()
    }

    TransactionListContent(
        state = state,
        smsGranted = smsGranted,
        onAllowSms = { permissionLauncher.launch(SMS_PERMISSIONS) },
        onRetryFailed = viewModel::retryFailed,
        onAddClick = onAddClick,
        onAccountsClick = onAccountsClick,
        onDelete = viewModel::delete,
    )
}

private val SMS_PERMISSIONS = arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)

private fun hasSmsPermission(context: Context) = SMS_PERMISSIONS.all {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

/**
 * "Stateless" content: just draws whatever state it's given. No ViewModel, no database,
 * so it can be previewed in Android Studio and reused easily.
 */
@Composable
fun TransactionListContent(
    state: TransactionListUiState,
    smsGranted: Boolean,
    onAllowSms: () -> Unit,
    onRetryFailed: () -> Unit,
    onAddClick: () -> Unit,
    onAccountsClick: () -> Unit,
    onDelete: (String) -> Unit,
) {
    // UI-only state (which row is open in the detail sheet, which is pending deletion)
    // can live in the composable itself.
    var openRow by remember { mutableStateOf<TransactionListRow?>(null) }
    var pendingDelete by remember { mutableStateOf<TransactionListRow?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Expense Tracker") },
                actions = { TextButton(onClick = onAccountsClick) { Text("Accounts") } },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAddClick) {
                Icon(Icons.Filled.Add, contentDescription = "Add transaction")
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            // Extra bottom space so the + button never covers the last row's amount (ISS-10):
            // a FAB is 56 dp, plus 16 dp margin, plus breathing room.
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { MonthSummaryCard(state.spentThisMonthPaise) }
            if (!smsGranted) item { SmsPermissionCard(onAllowSms) }
            if (state.failed.count > 0) item { NeedsAttentionCard(state.failed, onRetryFailed) }

            if (!state.isLoading && state.sections.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text("No transactions yet. Tap + to add one.")
                    }
                }
            }

            state.sections.forEach { section ->
                item(key = "header-${section.date}") {
                    Text(
                        text = section.date.format(DAY_FORMAT),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                // `key` lets Compose track each row by its id, so inserting a new row
                // doesn't make it redraw every row below.
                items(section.rows, key = { it.id }) { row ->
                    TransactionRow(row, onClick = { openRow = row }, onLongClick = { pendingDelete = row })
                }
            }
        }
    }

    openRow?.let { row ->
        TransactionDetailSheet(
            row = row,
            zone = state.zone,
            onDismiss = { openRow = null },
            onDelete = { openRow = null; pendingDelete = row },
        )
    }

    pendingDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete transaction?") },
            text = { Text("${Money.format(row.amountPaise)} · ${row.categoryName ?: "Uncategorised"}") },
            confirmButton = {
                TextButton(onClick = { onDelete(row.id); pendingDelete = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SmsPermissionCard(onAllow: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Capture bank SMS automatically", style = MaterialTheme.typography.titleSmall)
            Text(
                "Only SMS from HDFC, IDFC FIRST and Union Bank are stored. Everything else is ignored " +
                    "and never saved. Add your accounts first (Accounts, top right).",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onAllow) { Text("Allow SMS access") }
        }
    }
}

@Composable
private fun NeedsAttentionCard(failed: FailedSummary, onRetry: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${failed.count} bank SMS couldn't be processed", style = MaterialTheme.typography.titleSmall)
            failed.latestError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}

@Composable
private fun MonthSummaryCard(spentPaise: Long) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Spent this month", style = MaterialTheme.typography.labelMedium)
            Text(Money.format(spentPaise), style = MaterialTheme.typography.headlineMedium)
        }
    }
}

@Composable
private fun TransactionRow(row: TransactionListRow, onClick: () -> Unit, onLongClick: () -> Unit) {
    Card(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                val title = rowTitle(row)
                Text(title, style = MaterialTheme.typography.bodyLarge)
                // Don't repeat the category if it's already the title.
                val subtitle = listOfNotNull(
                    if (row.kind == TransactionKind.TRANSFER) "Transfer" else row.categoryName?.takeIf { it != title },
                    row.accountName,
                    if (row.reviewState == ReviewState.UNREVIEWED) "new" else null,
                ).joinToString(" · ")
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                text = Money.format(row.amountPaise),
                style = MaterialTheme.typography.titleMedium,
                color = amountColor(row.kind),
            )
        }
    }
}

private fun rowTitle(row: TransactionListRow): String =
    row.merchantName ?: row.note ?: row.counterpartyRaw ?: row.categoryName
        ?: if (row.amountPaise < 0) "Money out" else "Money in"

@Composable
private fun amountColor(kind: TransactionKind) = when (kind) {
    TransactionKind.INCOME -> MaterialTheme.colorScheme.primary
    TransactionKind.TRANSFER -> MaterialTheme.colorScheme.outline // moving money isn't spending
    else -> MaterialTheme.colorScheme.onSurface
}

/**
 * What a tap on a row opens (ISS-06: before, a tap did nothing). Read-only for now: editing
 * and re-categorising arrive with the review phase. Delete lives here too, so it's no longer
 * hidden behind a long-press (which still works).
 */
@Composable
private fun TransactionDetailSheet(
    row: TransactionListRow,
    zone: ZoneId,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
) {
    // skipPartiallyExpanded: open at full height. Half-height cut off the Delete button on
    // SMS rows, which have more lines. verticalScroll covers small screens and large fonts.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(rowTitle(row), style = MaterialTheme.typography.titleLarge)
            Text(
                Money.format(row.amountPaise),
                style = MaterialTheme.typography.headlineMedium,
                color = amountColor(row.kind),
            )
            DetailLine("When", row.occurredAt.atZone(zone).format(DETAIL_TIME_FORMAT))
            DetailLine("Type", kindLabel(row.kind))
            if (row.kind != TransactionKind.TRANSFER) DetailLine("Category", row.categoryName ?: "Uncategorised")
            DetailLine("Account", row.accountName)
            row.counterpartyRaw?.let { DetailLine(if (row.amountPaise < 0) "Paid to" else "From", it) }
            row.note?.takeIf { it != row.merchantName }?.let { DetailLine("Note", it) }
            DetailLine("Status", if (row.reviewState == ReviewState.UNREVIEWED) "New, not reviewed yet" else "Reviewed")
            TextButton(onClick = onDelete) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** A `when` with no else branch: adding a new kind won't compile until it gets a label here. */
private fun kindLabel(kind: TransactionKind) = when (kind) {
    TransactionKind.EXPENSE -> "Expense"
    TransactionKind.INCOME -> "Income"
    TransactionKind.TRANSFER -> "Transfer between my accounts"
    TransactionKind.TRADE -> "Trade"
    TransactionKind.ADJUSTMENT -> "Balance adjustment"
}

private val DETAIL_TIME_FORMAT = DateTimeFormatter.ofPattern("EEE, d MMM yyyy, h:mm a")

private val DAY_FORMAT = DateTimeFormatter.ofPattern("EEE, d MMM yyyy")
