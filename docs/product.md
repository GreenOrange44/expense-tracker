# Expense Tracker — Product Definition

> Status: v0.2 (2026-12-10): open questions settled, see §9. How the system is built is described in [architecture.md](architecture.md). This is a living document. When a decision changes, update it here and note why.

## 1. Problem

My money moves through several apps (PhonePe, Paytm, cash, Dhan). No single place shows where it went or what I'm worth in total. Logging it by hand doesn't last; I stop after a week.

## 2. User

Just me, on my own Android phone. The app is sideloaded, not published on the Play Store. There's no multi-user support, sharing or households.

## 3. The two questions the app must answer

Every feature has to help answer one of these. If it doesn't, it waits.

1. **Where did my money go?** Spending by category and merchant, per month, and how that compares with previous months.
2. **What am I worth in total?** One number across bank, cash and Dhan, plus how it changes over time.

## 4. Principles

- **Capture without effort, correct later.** Detected payments are saved immediately with a guessed category. I review them in batches; I'm never asked to confirm each one.
- **Never double-count.** One real-world payment = exactly one transaction, however many sources (SMS, notification) report it.
- **Never lose the original.** Every raw input (SMS text, notification, webhook body) is stored as it arrived, so a parser bug can be fixed and the history re-parsed.
- **Moving money isn't spending.** Bank → Dhan, bank → cash withdrawal, and transfers between my own accounts are *transfers*. They never show up as expenses.
- **Correct to the paisa.** Amounts are integer paise, never floats. All times are stored in UTC and shown in IST.
- **Private by default.** Financial data lives only on my phone and in my own Supabase project. No third-party analytics.

## 5. Scope

### In for v1

| Area | What it means |
|---|---|
| Bank accounts (UPI) | HDFC, IDFC FIRST and Union Bank (see D2). Auto-capture debits and credits from bank SMS. Payments via PhonePe, Paytm and GPay all show up here, because they all debit the bank. |
| Cash | Manual entry in under 10 seconds (amount, category, optional note). An occasional "my cash is actually ₹X" adjustment fixes drift. |
| Dhan | Fund transfers to and from Dhan are recognised as transfers. Executed buys and sells update holdings. |
| Review | An "Unreviewed" list. Fixing a category can create a rule ("Swiggy → Food") that applies to future payments. |
| Reports | Monthly spending by category and by merchant, and comparison with the previous month. |
| Net worth | Sum of all account balances, with Dhan holdings valued at cost (D1), plus a history line over time. |
| Backfill | On first install, import existing bank SMS from the inbox so there's history from day one. After that, every time the app starts it re-checks the inbox since the last SMS it has, so nothing is lost while the app wasn't running. |

### Out for now (non-goals)

These are deliberately excluded. Saying no to them keeps v1 small enough to finish.

- Budgets and alerts
- Credit cards
- Trading profit/loss analytics, intraday prices and charts
- Multi-user, sharing and splitting expenses
- iOS, the web app and the Play Store
- Bill reminders, investment advice

## 6. Key user flows

1. **I pay a shop via PhonePe.** Within a few seconds a transaction appears with the amount, the merchant and a guessed category. I do nothing.
2. **Sunday review.** I open "Unreviewed" (about 20 items), fix two categories and mark everything reviewed. It takes under 5 minutes.
3. **I pay cash for chai.** I open the app, enter ₹20 under Food, and save. It takes under 10 seconds.
4. **I move ₹10,000 to Dhan and buy shares.** The bank balance goes down and the Dhan balance and holdings go up. Monthly spending is unchanged and net worth roughly unchanged.
5. **Month end.** One screen tells me where the money went and how it compares with last month.

## 7. How we'll know it works (success criteria)

- At least 90% of my bank UPI transactions are captured with no manual entry.
- No duplicates across a month of real use.
- The weekly review takes under 5 minutes.
- The app's bank balance matches the real bank balance (checked against the "Avl bal" figure in bank SMS).

## 8. Shared vocabulary

Use these words the same way in the code, the database and these docs. Mismatched names are where confusion and bugs start.

| Term | Meaning |
|---|---|
| **Account** | A place money lives: bank account, cash, Dhan. |
| **Raw event** | Unprocessed input from a source (an SMS, a notification, a Dhan webhook). It's never modified. |
| **Source** | Something that produces raw events (SMS, notifications, Dhan, manual entry). |
| **Transaction** | A parsed, deduplicated movement of money into or out of one account. |
| **Kind** | `expense`, `income`, `transfer` or `trade`. Only `expense` counts toward "where did my money go". |
| **Holding** | Quantity of a stock held at Dhan, with its average cost. |
| **Rule** | A "merchant matches X → category Y" mapping learned from my corrections. |
| **Reviewed** | I've looked at the transaction and agree with it. |

## 9. Decisions

Each decision records what we chose, why, and what it costs us. Revisit a decision when its reason stops being true.

### D1. Dhan holdings are valued at cost (2026-12-10)
- **Choice:** Holding value = quantity × average buy price. No market prices in v1.
- **Why:** It keeps "no price fluctuations" true. We need no price data source and no scheduled job.
- **Cost:** Net worth ignores market gains and losses. It shows what I put in, not what it's worth today.
- **Later:** Add a nightly closing price. The `holdings` data won't change; we'd only add a `prices` table.

### D2. Banks: HDFC, IDFC FIRST, Union Bank of India (2026-12-10)
- **Choice:** Build SMS parsers for these three first. Each bank gets its own parser, behind a shared interface.
- **Why:** These are the accounts my UPI payments come from.
- **Watch out:** HDFC no longer sends SMS for small UPI debits (under ₹100). Those payments will be missing until the notification source (phase 3) is built. For HDFC, the notification source is essential, not optional.
- **Next step:** Collect 15–20 real SMS per bank (debit, credit, UPI, ATM, card), with the personal details masked. They become the parser's test cases.

### D3. Categories: flat list of 10 (2026-12-10)
- **Choice:** Food & Dining, Groceries, Transport, Shopping, Bills & Utilities, Rent & Housing, Health, Entertainment, Travel, Other.
- **Why:** A short list makes the weekly review quick. It's flat because subcategories double the decisions per transaction.
- **Later:** Adding a nullable `parent_id` to categories is a small, safe database change (migration) when needed. We don't need it now.

### D4. Opening balances: enter today's, compute backward (2026-12-10)
- **Choice:** At setup I enter today's balance per account. Past balances are computed as `balance(t) = balance(today) − sum of transactions after t`, using imported SMS history.
- **Cross-check:** Most bank SMS include "Avl bal". Wherever the computed balance differs from it, a transaction was missed (for example HDFC's missing small-payment SMS). The app records the difference as a visible *unexplained gap* rather than hiding it.
- **Cash** history starts on install day; there's nothing to import. **Dhan** starting holdings and funds come from Dhan's API on first connect.

### D5. Self-transfers are detected by shared reference and my own identifiers (2026-12-10)
- **Choice:** A transaction is a `transfer` if (a) its counterparty matches one of my own identifiers (UPI IDs/VPAs, last 4 digits of account numbers, set up per account), or (b) a debit in one of my accounts and a credit in another share the same UPI reference number. Matched pairs are linked together.
- **Database consequence:** The same UPI reference can legitimately appear twice: once as the debit from HDFC, once as the credit into IDFC. So the duplicate check is on **(account, UPI reference)**, not on the UPI reference alone. If it were on the reference alone, the second half of every self-transfer would be silently thrown away as a "duplicate".
- **Setup:** On the in-app Accounts screen, add each bank account (bank + last 4 digits) and, under "This is me", my name as banks print it plus my own UPI IDs. Stored only on the phone.
- **Revised after reading real SMS (2026-12-10):** HDFC's "Sent" messages name the payee ("To SWAYAM CHAURASIA"), not their UPI ID, and some IDFC messages carry no reference at all. So "my identifiers" includes my **name**, and a debit/credit pair with no shared reference is matched by **opposite amount within ±30 minutes**, but only when one side is already known to be a transfer (so two unrelated ₹500 payments aren't glued together).
