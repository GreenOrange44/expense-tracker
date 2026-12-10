package dev.swayam.expensetracker.transactions.add

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.swayam.expensetracker.core.Money
import dev.swayam.expensetracker.data.db.TransactionKind
import dev.swayam.expensetracker.setup.Choice
import dev.swayam.expensetracker.setup.SetupRepository
import dev.swayam.expensetracker.transactions.ManualEntry
import dev.swayam.expensetracker.transactions.TransactionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the user has typed or picked so far. */
data class AddForm(
    val amountText: String = "",
    val kind: TransactionKind = TransactionKind.EXPENSE,
    val accountId: String? = null,   // null = default to the first account
    val categoryId: String? = null,
    val note: String = "",
    val amountError: String? = null,
    val isSaving: Boolean = false,
    val saved: Boolean = false,
)

data class AddTransactionUiState(
    val form: AddForm = AddForm(),
    val accounts: List<Choice> = emptyList(),
    val categories: List<Choice> = emptyList(),
) {
    val selectedAccountId: String? get() = form.accountId ?: accounts.firstOrNull()?.id
}

class AddTransactionViewModel(
    private val transactions: TransactionRepository,
    setup: SetupRepository,
) : ViewModel() {

    // The form is the only state this ViewModel owns. Accounts and categories come from the DB.
    private val form = MutableStateFlow(AddForm())

    val uiState: StateFlow<AddTransactionUiState> =
        combine(form, setup.observeAccounts(), setup.observeCategories()) { f, accounts, categories ->
            AddTransactionUiState(f, accounts, categories)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AddTransactionUiState())

    // Each user action is one small function that produces a new form state.
    // The screen never changes state directly: it calls these.
    fun onAmountChange(text: String) = form.update { it.copy(amountText = text, amountError = null) }
    fun onKindChange(kind: TransactionKind) = form.update { it.copy(kind = kind) }
    fun onAccountChange(id: String) = form.update { it.copy(accountId = id) }
    fun onCategoryChange(id: String) =
        form.update { it.copy(categoryId = if (it.categoryId == id) null else id) } // tap again to unselect
    fun onNoteChange(text: String) = form.update { it.copy(note = text) }

    fun save() {
        // Read the form itself, not uiState. uiState is a copy built by combine() + stateIn(),
        // and it updates a moment AFTER `form` does. The old guard read that copy, so a second
        // tap a few milliseconds later still saw isSaving = false and saved again (test run ISS-01).
        // Clicks arrive on the main thread one at a time, so this check-then-set can't interleave.
        val f = form.value
        // `saved` counts too: the screen stays tappable while its exit animation plays
        // (~0.5 s), and a tap during that animation must not save a second copy.
        if (f.isSaving || f.saved) return

        val paise = Money.parseToPaise(f.amountText)
        if (paise == null) {
            form.update { it.copy(amountError = "Enter an amount like 120 or 120.50 (max ₹100 crore)") }
            return
        }
        val accountId = f.accountId ?: uiState.value.accounts.firstOrNull()?.id ?: return

        form.update { it.copy(isSaving = true) }
        viewModelScope.launch {
            try {
                transactions.addManual(
                    ManualEntry(
                        amountPaise = paise,
                        kind = f.kind,
                        accountId = accountId,
                        categoryId = f.categoryId,
                        note = f.note,
                    )
                )
                // isSaving stays true: we're leaving the screen, so Save stays disabled.
                form.update { it.copy(saved = true) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Without this, a failed insert would leave Save disabled forever (plan U9).
                form.update { it.copy(isSaving = false, amountError = "Couldn't save. Try again.") }
            }
        }
    }
}
