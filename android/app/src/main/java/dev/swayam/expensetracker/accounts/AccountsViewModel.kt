package dev.swayam.expensetracker.accounts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.swayam.expensetracker.data.db.IdentifierKind
import dev.swayam.expensetracker.data.db.IdentifierRow
import dev.swayam.expensetracker.ingestion.IngestionPipeline
import dev.swayam.expensetracker.ingestion.IngestionScheduler
import dev.swayam.expensetracker.setup.AccountSummary
import dev.swayam.expensetracker.setup.SetupRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The banks we have parsers for: institution id → label. */
val SUPPORTED_BANKS = listOf("hdfc" to "HDFC", "idfc" to "IDFC FIRST", "union" to "Union Bank")

data class AccountsForm(
    val bank: String = "hdfc",
    val accountName: String = "",
    val last4: String = "",
    val identifierKind: IdentifierKind = IdentifierKind.HOLDER_NAME,
    val identifierValue: String = "",
    // One feedback line per card, shown next to the button that caused it. (A single shared
    // line at the top of the list was off-screen while you used the bottom card.)
    val accountFeedback: Feedback? = null,
    val identifierFeedback: Feedback? = null,
)

data class Feedback(val text: String, val isError: Boolean)

data class AccountsUiState(
    val accounts: List<AccountSummary> = emptyList(),
    val selfIdentifiers: List<IdentifierRow> = emptyList(),
    val form: AccountsForm = AccountsForm(),
)

class AccountsViewModel(
    private val setup: SetupRepository,
    private val pipeline: IngestionPipeline,
    private val scheduler: IngestionScheduler,
) : ViewModel() {

    private val form = MutableStateFlow(AccountsForm())

    val uiState: StateFlow<AccountsUiState> =
        combine(setup.observeAccountSummaries(), setup.observeSelfIdentifiers(), form) { accounts, ids, f ->
            AccountsUiState(accounts, ids, f)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AccountsUiState())

    // Editing a card clears that card's old feedback.
    fun onBank(bank: String) = form.update { it.copy(bank = bank, accountFeedback = null) }
    fun onAccountName(v: String) = form.update { it.copy(accountName = v, accountFeedback = null) }
    fun onLast4(v: String) = form.update { it.copy(last4 = v.filter(Char::isDigit).take(4), accountFeedback = null) }
    fun onIdentifierKind(k: IdentifierKind) = form.update { it.copy(identifierKind = k, identifierFeedback = null) }
    fun onIdentifierValue(v: String) = form.update { it.copy(identifierValue = v, identifierFeedback = null) }

    fun addAccount() {
        val f = form.value
        val name = f.accountName.ifBlank { SUPPORTED_BANKS.first { it.first == f.bank }.second }
        viewModelScope.launch {
            setup.addBankAccount(name, f.bank, f.last4)
                .onSuccess {
                    // SMS that failed with "no account ending 5352" can now succeed: re-parse them.
                    val requeued = pipeline.requeueFailed()
                    scheduler.processSoon()
                    form.update {
                        it.copy(accountName = "", last4 = "", accountFeedback = Feedback(
                            "Added $name." + if (requeued > 0) " Re-processing $requeued SMS." else "", isError = false))
                    }
                }
                .onFailure { e -> form.update { it.copy(accountFeedback = Feedback(e.message ?: "Couldn't add", true)) } }
        }
    }

    fun addIdentifier() {
        val f = form.value
        viewModelScope.launch {
            setup.addSelfIdentifier(f.identifierKind, f.identifierValue)
                .onSuccess {
                    // Earlier "payments" to this name were really transfers to myself.
                    val fixed = pipeline.recheckSelfTransfers()
                    form.update {
                        it.copy(identifierValue = "", identifierFeedback = Feedback(
                            if (fixed > 0) "Marked $fixed earlier payment(s) as transfers." else "Saved.", isError = false))
                    }
                }
                .onFailure { e -> form.update { it.copy(identifierFeedback = Feedback(e.message ?: "Couldn't add", true)) } }
        }
    }

    fun removeIdentifier(id: String) = viewModelScope.launch { setup.removeIdentifier(id) }
}
