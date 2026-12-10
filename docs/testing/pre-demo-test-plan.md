# Pre-demo test plan: Expense Tracker (Android)

> Status: v1 (2026-12-10). Written against the code at the end of phase 2 (SMS ingestion). This is the plan; [test-run-prompt.md](test-run-prompt.md) is the prompt that has Claude Code carry it out on the emulator.

## 0. Read this first

**What gets tested.** The Android app in `android/`. There's no website: [product.md §5](../product.md) lists the web app as a non-goal. So the tester isn't Claude in Chrome. It's Claude Code driving the Android emulator through `adb`: taps, screenshots, the UI tree, fake SMS, and reading the app's database directly.

**Why not Chrome?** A browser can only drive web pages. This app is native: Jetpack Compose draws pixels inside an Android window, so there's no DOM to read and no URL to load. The emulator has its own equivalents of browser tools:

| What Chrome tools do | What the emulator equivalent is |
|---|---|
| `read_page` (accessibility tree) | `adb shell uiautomator dump` → XML of every on-screen element, with bounds and text |
| `computer` click/type | `adb shell input tap x y`, `input text`, `input keyevent` |
| Screenshot | `adb exec-out screencap -p > shot.png` |
| Console / network logs | `adb logcat` |
| DevTools Performance panel | `adb shell dumpsys gfxinfo <pkg>` (frame times, janky frames), `am start -W` (launch time) |
| Inspect localStorage / DB | Pull the Room database with `run-as` and query it with `sqlite3` |
| (nothing) | `adb emu sms send <sender> "<text>"`: the emulator delivers an SMS exactly like a carrier would |

**The privacy rule.** Never test or demo on your personal phone, and never let a test read `sms-sample.txt` (real bank SMS, git-ignored for that reason). All test data in this plan is made up, and it follows the anonymised formats in the parser tests.

---

## 1. What the app is for

One sentence: **a private, on-phone ledger that captures bank SMS automatically, so you can answer "where did my money go?" and "what am I worth?" without typing everything in.**

The principles that matter most for testing (each one turns into a class of test):

| Principle ([product.md §4](../product.md)) | What a bug would look like |
|---|---|
| Capture without effort | An SMS arrives and nothing appears; or it appears only after opening the app twice |
| Never double-count | One payment shows twice (receiver + backfill, or the same SMS re-sent) |
| Never lose the original | A parse failure drops the SMS instead of showing it in "needs attention" |
| Moving money isn't spending | A transfer to yourself inflates "Spent this month" |
| Correct to the paisa | ₹1,250.50 shows as ₹1,250.00 or ₹1,25,050; month totals off by a boundary payment |
| Private by default | A personal SMS, an OTP or a spoofed "bank" SMS from a phone number gets stored |

## 2. What's built today vs. what the product promises

Be clear about this before any client meeting. Demo what exists; describe the rest as the roadmap.

| v1 scope ([product.md §5](../product.md)) | Status | What the demo can show |
|---|---|---|
| Bank SMS capture (HDFC, IDFC FIRST, Union) | **Built** | Live SMS → transaction in seconds; backfill on permission grant; catch-up after force-stop |
| Cash manual entry | **Built**, partly | Amount, expense/income, account, category, note. No date picker, no "my cash is actually ₹X" adjustment |
| Self-transfer detection | **Built** | "This is me" name/UPI ID → payments become transfers, pairs get linked |
| Parse-failure visibility | **Built** | "N bank SMS couldn't be processed" card with Retry |
| Delete | **Built** | Long-press → confirm → soft delete |
| Review ("Unreviewed" list, fix category, rules) | Not built | Rows show a "new" tag, but there's no review screen and **no way to edit a category** |
| Notification capture (PhonePe/Paytm) | Not built | HDFC UPI payments under ₹100 are invisible (bank sends no SMS) |
| Reports (by category/merchant, month vs month) | Not built | Only a single "Spent this month" number |
| Net worth, balances, opening balances | Not built | Balances from SMS are stored (`balance_snapshots`) but shown nowhere |
| Dhan | Not built | — |
| Sync / backup (Supabase) | Not built | **All data lives only on the phone, and backup is disabled** |

## 3. Risk register: what's likely to break

These come from reading the code. Each one is a hypothesis; the test run confirms or rules it out. Paths are relative to `android/app/src/main/java/dev/swayam/expensetracker/`.

### 3.1 Data correctness

| # | Risk | Why I suspect it | How to test | Demo severity |
|---|---|---|---|---|
| R1 | **"Spent this month" doesn't roll over at midnight on the 1st** if the app stays alive | [TransactionRepository.kt:41](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/TransactionRepository.kt#L41) computes the month once, when the Flow is created. The ViewModel for the start screen lives as long as the process | J6: keep the app alive across a month boundary | Medium (only if the demo is near the 1st) |
| R2 | **Deleting one half of a transfer leaves the other half as "Transfer"** | `delete()` soft-deletes one row ([TransactionRepository.kt:77](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/TransactionRepository.kt#L77)); schema S2 says both legs go together | G4 | Medium |
| R3 | **Removing a "This is me" identifier doesn't undo the transfers it created** | `removeIdentifier` only soft-deletes the identifier ([SetupRepository.kt:91](../../android/app/src/main/java/dev/swayam/expensetracker/setup/SetupRepository.kt#L91)) | D9 | Low–medium |
| R4 | **Two accounts with the same bank + last 4 digits can be created**; SMS then go to whichever the DB returns first | `addBankAccount` checks only the name; the identifier unique key includes `account_id` | D5 | Medium |
| R5 | **Account names are unique case-sensitively**: "HDFC" and "hdfc" are both allowed | SQLite's default `BINARY` collation on the unique index ([Entities.kt:20](../../android/app/src/main/java/dev/swayam/expensetracker/data/db/Entities.kt#L20)) | D4 | Low |
| R6 | **"120,50" is saved as ₹12,050**, and "1e3" as ₹1,000 | [Money.kt:21](../../android/app/src/main/java/dev/swayam/expensetracker/core/Money.kt#L21) strips every comma, and `BigDecimal` accepts exponents | C3 | **High** (silent 100× error) |
| R7 | **Only the newest 500 transactions are listed**; a 365-day backfill of a heavy UPI user goes past that and older history silently disappears | `observeRecent(limit = 500)` ([TransactionRepository.kt:37](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/TransactionRepository.kt#L37)), no paging | K4 | Medium |
| R8 | **Receiver and inbox may report the sender differently** (e.g. `VM-HDFCBK` vs `VMHDFCBK`), giving different fingerprints. Formats with a ref still dedupe by ref; **formats without one (IDFC plain debit/credit, HDFC salary deposit) would double-count** | The fingerprint includes `origin` | F3 | **High** if it happens |
| R9 | **Two balance snapshots at the same instant: the second is dropped silently** | Unique `(account_id, as_of, source)` + `IGNORE` ([Entities.kt:151](../../android/app/src/main/java/dev/swayam/expensetracker/data/db/Entities.kt#L151)); date-only SMS on another day all get 12:00 ([ParseSupport.kt:53](../../android/parser/src/main/kotlin/dev/swayam/expensetracker/parser/ParseSupport.kt#L53)) | E10 (DB check) | Low today (snapshots aren't shown yet), high once net worth exists |
| R10 | **Refunds larger than spending show a negative "Spent this month"** | By design (schema S3), but the UI doesn't explain it | I7 | Low |

### 3.2 UX and flow

| # | Risk | Why | How to test | Severity |
|---|---|---|---|---|
| U1 | **Tapping a transaction does nothing** (ripple, no action) | `onClick = {}` ([TransactionListScreen.kt:217](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/list/TransactionListScreen.kt#L217)) | B5 | **High** in a demo: the first thing a client does is tap a row |
| U2 | No way to edit a transaction or change its category | Not built yet | B5 | High (it's the "correct later" half of the core principle) |
| U3 | Delete is long-press only: undiscoverable, no undo | — | B6 | Medium |
| U4 | **If SMS permission is denied twice ("don't ask again"), the "Allow SMS access" button silently does nothing** | No rationale or Settings fallback ([TransactionListScreen.kt:82](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/list/TransactionListScreen.kt#L82)) | J8 | Medium |
| U5 | The default account on the Add screen is the **alphabetically first** account, not Cash | [AddTransactionViewModel.kt:36](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/add/AddTransactionViewModel.kt#L36) + `ORDER BY name`. "Axis" or "Bank of …" would come before "Cash" | C9 | Medium (wrong account on the 10-second cash flow) |
| U6 | Cash entries can't be backdated (no date/time field) | — | C10 | Medium |
| U7 | UPI-ID counterparties show raw (`9800012345@ptyes`) as the title; Union debits show "Money out" | Titles come from `merchant_name ?: note ?: counterparty_raw …` | E-suite screenshots | Medium (looks unfinished) |
| U8 | Long titles (salary SMS, 300-character notes) wrap without limit | No `maxLines`/ellipsis in `TransactionRow` | M6 | Low–medium |
| U9 | If a save throws, the Save button stays disabled forever | `isSaving = true` without try/finally ([AddTransactionViewModel.kt:72](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/add/AddTransactionViewModel.kt#L72)) | Hard to trigger; note only | Low |
| U10 | The Add form is lost on process death (state isn't in `SavedStateHandle`) | Rotation survives (ViewModel), process death doesn't | J3 | Low |
| U11 | On the Accounts screen the keyboard may cover the "This is me" input at the bottom | No `imePadding()` with edge-to-edge on | M8 | Medium |
| U12 | "Remove" on an identifier has no confirmation | — | D9 | Low |
| U13 | First frame shows "Spent this month ₹0.00" before data loads | Initial state is `spentThisMonthPaise = 0` | K1 (video/screens at launch) | Low, but noticeable |

### 3.3 Performance

| # | Risk | Why | How to test |
|---|---|---|---|
| P1 | **Jank during backfill**: every insert invalidates the list query; each emission regroups up to 500 rows on the main thread | `combine { … groupBy … }` runs in `viewModelScope` (Main) ([TransactionListViewModel.kt:56](../../android/app/src/main/java/dev/swayam/expensetracker/transactions/list/TransactionListViewModel.kt#L56)) | K3: scroll during a 1,500-SMS backfill |
| P2 | `Money.format` builds a `NumberFormat` per row per recomposition | Comment in Money.kt | K2 |
| P3 | **Debug builds of Compose are much slower than release.** Release has no signing config, so perf numbers will come from debug and look worse than reality | build.gradle.kts | Decision for you; see §7 |

### 3.4 Platform and lifecycle

| # | Risk | How to test |
|---|---|---|
| L1 | SMS arriving while the app is force-stopped (some phone brands do this when you swipe the app away) | J4 (fixed in phase 2; regression test) |
| L2 | Process killed between capture and parse | J5 |
| L3 | Reboot with pending work | J7 |
| L4 | Dynamic colour (Android 12+): the colours come from the wallpaper, so the client's phone may look different from yours, and income/transfer colours may lose contrast | M2 |

## 4. Product shortcomings (an expert product view)

Things a sharp client will notice or ask about, roughly in order of how much they'd hurt.

1. **No backup, and backup is deliberately off.** `allowBackup="false"` plus no sync yet = a lost or reset phone loses everything. For a finance app that's the biggest trust gap. Phase 4 (Supabase) fixes it; until then an encrypted export would.
2. **No app lock.** Anyone holding the unlocked phone sees every transaction. Finance apps are expected to have a biometric or PIN lock, plus "hide amounts" for showing the app in public.
3. **The "correct later" half of the core loop is missing.** Without review, edit and rules, auto-captured transactions can't be fixed, so the data degrades over time.
4. **Answer to question 1 is a single number.** "Where did my money go?" needs the by-category / by-merchant breakdown and the month-vs-month comparison.
5. **Question 2 (net worth) has no screen.** The data is half there (`balance_snapshots`), but not shown.
6. **Coverage holes:** HDFC payments under ₹100 (no SMS), credit cards (non-goal), wallets, cash.
7. **Merchant names are raw UPI IDs.** A merchant-cleanup layer (VPA → readable name, learned from corrections) makes the list readable.
8. **SMS parsing is fragile by nature.** Banks change formats without notice. The "needs attention" card handles it well; a parser-health stat ("97% of bank SMS parsed this month") would make it visible.
9. **If the client sees this as a product, not a personal tool:**
   - **Google Play restricts `READ_SMS`/`RECEIVE_SMS`** to apps that are the default SMS handler or qualify for a narrow exception. A Play Store version would need a different capture strategy. Several Indian finance apps went through exactly this.
   - **The Account Aggregator framework** (RBI-regulated, consent-based bank data sharing) is the sanctioned way to get bank transactions at scale; SMS parsing doesn't scale beyond a handful of banks.
   - **India's DPDP Act** applies once you hold other people's financial data: consent, purpose limits, deletion rights.
   - Multi-user, auth and sharing are non-goals today ([product.md §5](../product.md)); each is a real project.

## 5. Future features

Ranked by how much they help the two core questions, then by effort. ★ = small and high value.

**Finish v1 (already in scope)**
1. ★ Transaction detail + edit (category, note, kind, date): fixes U1/U2.
2. Review screen: "Unreviewed" list, bulk "mark reviewed", category rules from corrections.
3. Monthly report: by category, by merchant, vs last month.
4. Net worth: balances, opening balances, history line, the "unexplained gap" from D4.
5. Notification listener (PhonePe/Paytm) + SMS/notification merging.
6. Supabase sync and backup.

**Next (v1.5)**
7. ★ Undo for delete (snackbar), plus delete from the detail screen.
8. ★ Date/time on manual entry; remember the last used account and category.
9. ★ App lock (biometric) and "hide amounts".
10. Search and filters (by merchant, category, account, amount range, date).
11. Merchant name cleanup and merchant icons.
12. CSV/PDF export (also a stopgap backup).
13. Quick cash entry: home-screen widget or Quick Settings tile (makes the 10-second flow 3 seconds).
14. Recurring payment detection: subscriptions, rent, EMIs, "Spotify went up ₹10".
15. Parser health screen: parsed/ignored/failed counts, re-parse button, list of failed SMS with their text.

**Later (currently non-goals; the client may ask)**
16. Budgets and alerts. 17. Credit cards (statement + SMS). 18. Splitting with friends. 19. Market-value holdings (D1's "later"). 20. Account Aggregator integration. 21. Multi-device / web dashboard. 22. Insights ("you spent 30% more on food this month").

## 6. Test plan

### 6.1 Environment

| Item | Value |
|---|---|
| Emulator | `Pixel_8_API_37` (Play Store image, so **no `adb root`**). Tests that need root (changing the clock without the Settings UI) either drive the Settings app through the UI or use a Google APIs AVD (non-Play image) |
| adb | `~/Library/Android/sdk/platform-tools/adb` |
| Package | `dev.swayam.expensetracker`, debug build (needed for `run-as` DB access) |
| DB | `databases/expense-tracker.db` (+ `-wal`, `-shm`). Pull all three into one folder; `sqlite3` applies the WAL when it opens the file |
| Evidence | `docs/testing/runs/<YYYY-MM-DD>/`: screenshots, UI dumps, gfxinfo output, DB copies, the report |
| Time zone | Device in `Asia/Kolkata` unless a test says otherwise |

Pulling the database:

```bash
mkdir -p db && for f in expense-tracker.db expense-tracker.db-wal expense-tracker.db-shm; do adb exec-out run-as dev.swayam.expensetracker cat databases/$f > db/$f; done
sqlite3 db/expense-tracker.db "select kind, amount_paise, merchant_name from transactions where deleted_at is null"
```

### 6.2 Canonical test dataset

Fixed inputs with known answers, so every number on screen can be checked against an expected value, not just "looks plausible". Account digits match the parser tests' anonymised fixtures.

**Accounts to add:** HDFC `4321`, IDFC FIRST `7788`, Union Bank `0042`. **"This is me":** name `Demo  User` (two spaces and mixed case, on purpose, to test normalisation).

**SMS** (replace `{dd/MM/yy}` etc. with today's date in IST; `{HH:mm}` = now):

| Id | Sender | Body | Expected |
|---|---|---|---|
| M1 | `VM-HDFCBK` | `Sent Rs.2400.00 From HDFC Bank A/C *4321 To RAMA STORES On {dd/MM/yy} Ref 900000000001 Not You? Call 18002586161` | Expense −₹2,400.00, title "RAMA STORES", HDFC |
| M2 | `VM-HDFCBK` | `Sent Rs.1250.50 From HDFC Bank A/C *4321 To SWIGGY LIMITED On {dd/MM/yy} Ref 900000000002` | Expense −₹1,250.50 |
| M3 | `VM-HDFCBK` | `Sent Rs.5000.00 From HDFC Bank A/C *4321 To DEMO USER On {dd/MM/yy} Ref 900000000003` | Expense until "Demo User" is added; **Transfer** after |
| M4 | `VM-IDFCFB` | `Your A/C XXXXX147788 is credited with INR 5,000.00 on {dd/MM/yy} {HH:mm}. Your new balance is INR 15,000.00. Team IDFC FIRST Bank` | Income, then **Transfer** linked to M3 (same `transfer_group_id`) |
| M5 | `VM-HDFCBK` | `Credit Alert! Rs.750.00 credited to HDFC Bank A/c XX4321 on {dd-MM-yy} from VPA friend@okaxis (UPI 900000000005)` | Income +₹750.00, title `friend@okaxis` (U7) |
| M6 | `VM-HDFCBK` | `Update! INR 45,273.00 deposited in HDFC Bank A/c XX4321 on {dd-MMM-yy uppercase} for ACME SOFTWARE PRIVATE LIMITED-SALARY FOR DEC2026-2153438593.Avl bal INR 52,937.72. Cheque deposits in A/C are subject to clearing` | Income +₹45,273.00; snapshot ₹52,937.72 |
| M7 | `VM-IDFCFB` | `Your A/c XX7788 debited by Rs. 100.00 on {dd/MM/yy}; XYZ CAFE credited. RRN 900000000007. Available balance Rs. 14,900.00. Team IDFC FIRST Bank` | Expense −₹100.00; snapshot ₹14,900.00 |
| M8 | `VM-UNIONB` | `A/c *0042 Debited for Rs:716.00 on {dd-MM-yyyy} {HH:mm:ss} by Mob Bk ref no 900000000008 Avl Bal Rs:2867.23.If not you, Call 1800222243 -Union Bank of India` | Expense −₹716.00, title "Money out" (U7) |
| M9 | `VM-UNIONB` | `Dear Customer,UPI AutoPay for Spotify In debit of Rs.59.00 is scheduled on {dd/MM/yyyy}. Please ensure sufficient balance in your account-Union Bank of India` | **Ignored**, no transaction |
| M10 | `VM-HDFCBK` | `Low Balance Alert! Rs.40.72 +GST charged for low balance in your HDFC Bank A/c X4321. Balance as of DEC-26 Rs.4321.35` | **Ignored** |
| M11 | `VM-HDFCBK` | `123456 is your OTP for login to HDFC Bank NetBanking. Do not share.` | **Not stored at all** (no `raw_events` row) |
| M12 | `9876543210` | M1's format, `Rs.9999.00`, `Ref 900000000012` | **Not stored** (spoof from a phone number) |
| M13 | `VM-HDFCBK` | `Rs 999 debited from HDFC Bank card 1234 at SOMESHOP` | **Failed**: shows in "couldn't be processed" |
| M14 | `VM-HDFCBK` | M2's body, byte for byte | Dropped (same fingerprint), no new row |
| M15 | `VM-HDFCBK` | M2's body with the spaces changed (e.g. a double space before `Ref`) | New raw event, **same** transaction as M2 (dedupe by account + ref) |
| M16 | `VM-HDFCBK` | M1's format, account `*9999`, `Ref 900000000016` | **Failed**: "No HDFC account ending 9999…" |

**Manual entries:** C1 Cash, expense ₹20, Food & Dining, note "chai". C2 Cash, expense ₹99.99, Transport. C3 Cash, income ₹500.

**Expected results after everything (with "Demo User" added):**

| Check | Expected |
|---|---|
| Spent this month | **₹4,586.49** (2,400 + 1,250.50 + 100 + 716 + 20 + 99.99). Before "Demo User" is added: **₹9,586.49** |
| Visible transactions | 11 (M1–M8, C1–C3) |
| Transfers | M3 and M4, grey amounts, subtitle "Transfer", same non-null `transfer_group_id` |
| "Needs attention" card | 2 SMS (M13, M16) |
| `raw_events` | parsed: M1–M8, M15; ignored: M9, M10; failed: M13, M16; **no rows** for M11, M12, M14 |
| `balance_snapshots` | 4 rows: IDFC 15,000.00 and 14,900.00, HDFC 52,937.72, Union 2,867.23 |
| New rows tagged "new" | All SMS ones; none of the manual ones |
| Number format | Indian grouping: ₹45,273.00, ₹52,937.72; a manual ₹123456.78 shows as ₹1,23,456.78 |

**Order for the canonical run** (the expected numbers assume exactly this): fresh install → add the three accounts → C1–C3 → grant SMS permission → M1–M16 → check **₹9,586.49** → add "Demo  User" (feedback: "Marked 1 earlier payment(s) as transfers.") → check **₹4,586.49** and the rest of the table.

### 6.3 Test suites

**Isolation.** Suites B, C, D, G, I, J and L change data in ways that would break the §6.2 numbers (extra accounts, deletes, new transfers). Run the canonical dataset and suites E, F and H first, save a DB copy, then run the rest. Uninstall and reinstall between suites wherever a suite needs a clean slate, and use fresh refs (`9100000000xx`, `9200000000xx`, …) and amounts in later suites so they never collide with §6.2.

Each case: **steps → expected → evidence**. "Evidence" means a screenshot or UI dump, plus a DB query wherever the claim is about data.

#### A. Pre-flight gate (stop if any fail)
- A1 `./gradlew :parser:test :app:testDebugUnitTest`: all green.
- A2 `./gradlew :app:connectedDebugAndroidTest` (MigrationTest) on the emulator: green.
- A3 `./gradlew :app:assembleDebug`, then uninstall and install fresh. Cold launch shows: "Spent this month ₹0.00", the SMS permission card, "No transactions yet. Tap + to add one."
- A4 The DB has exactly 10 categories in product D3 order and one "Cash" account.
- A5 `adb logcat` during launch: no exceptions or StrictMode violations from the package.

#### B. Demo rehearsal (the golden path, timed)
- B1 Fresh install → Accounts → add HDFC 4321 → Back. Under 30 s, no errors.
- B2 Allow SMS → send M1 → the row appears **within 5 s** (time it) with the correct amount, title and account.
- B3 Add C1 (cash chai ₹20) in **under 10 s** from the list screen (product flow 3). Count the taps.
- B4 Add "Demo User" → send M3 → shows as Transfer and "Spent this month" doesn't change.
- B5 Tap a row: what happens? (U1/U2: expect nothing. Record it as a demo blocker.)
- B6 Long-press → Delete dialog shows the amount and category → Delete → the total updates immediately.
- B7 Kill the app, reopen: everything is still there, same totals.

#### C. Manual entry and input validation
- C1 Valid amounts: `120`, `120.5`, `120.50`, `1,200.50`, `0.01`, `99999999.99` → each saves the exact paise (check the DB).
- C2 Invalid amounts show "Enter an amount like 120 or 120.50" and don't save: empty, `0`, `0.00`, `-5`, `abc`, `1.234`, `.`, `₹100`, spaces only.
- C3 **Ambiguous inputs (R6):** `120,50` (European decimal), `1,2,3`, `1e3`, `+5`, `0005`. Record what's saved. Expected (by intent): `120,50` rejected or saved as ₹120.50, never ₹12,050; `1e3` rejected.
- C4 Huge amount: `92233720368547758.07` (Long overflow) → rejected, no crash.
- C5 Double-tap / rapid 10× tap on Save → exactly **one** row.
- C6 Income vs expense: same amount, opposite signs; income doesn't change "Spent this month".
- C7 Category: select, tap again to unselect, save → category null, shows as no category.
- C8 Note: empty, whitespace only (saved as null), 500 characters, emoji, Hindi text (`चाय`), RTL text → saved exactly; the row renders sanely (U8).
- C9 **Default account (U5):** add a bank account named "Axis" → open Add → which account is preselected? Expect Cash for cash entry; record actual.
- C10 Backdating: confirm there's no date field (U6). Record as a gap.
- C11 Cancel and system Back discard the form; reopening Add shows an empty form.
- C12 Keyboard: the amount field opens the decimal keyboard; nothing important hidden behind the keyboard.

#### D. Accounts and "This is me"
- D1 Add an account with an empty name → defaults to the bank label ("HDFC").
- D2 Last 4: letters are filtered out, max 4 digits; `123` → "Enter exactly 4 digits".
- D3 Duplicate name ("HDFC" twice) → "An account called "HDFC" already exists".
- D4 **Case (R5):** "HDFC" then "hdfc" → both allowed? Record.
- D5 **Same bank + same last 4, different name (R4)** → allowed? If yes, send an SMS for that account and record which account gets it.
- D6 Name "Cash" for a bank account → clashes with the seeded Cash account → friendly error.
- D7 UPI ID validation: `abc` rejected, `a@b` accepted, `a@@b` rejected, spaces rejected.
- D8 "Demo  User" then "DEMO USER" → "Already added" (normalisation).
- D9 **Remove "Demo User" (R3)** → do M3/M4 stay transfers? Does "Spent this month" change? Expected by intent: they revert, or the app says why not. Record actual.
- D10 Adding an account re-queues failed SMS: send M16 first (fails), then add HDFC 9999 → feedback "Re-processing 1 SMS" and the transaction appears.
- D11 The Bank chips row at 200% font size doesn't clip (see M3).

#### E. SMS ingestion: parsing and privacy
- E1–E16 Send M1–M16 one at a time, in order. After each one, check the screen **and** the DB against the expected column in §6.2.
- E17 Multiline version of M1 (real newlines, if `adb emu sms send` passes them) and a flattened one → both parse.
- E18 Long SMS (over 160 characters, so it arrives in several parts): M6 → joined correctly.
- E19 Same bank, different sender prefixes (`AD-HDFCBK`, `JD-HDFCBK-S`, `VM-HDFCBK-T`) → all accepted.
- E20 A personal SMS from a phone number containing "HDFC Bank" and "debited" → not stored.
- E21 Logcat during all of E: **no SMS body text appears** (architecture §7).
- E22 Retry on the failed card with nothing fixed → same count, no duplicates, no crash.

#### F. Dedup and idempotency (the "never double-count" promise)
- F1 M14 (identical) → no new raw event, no new transaction.
- F2 M15 (same ref, different text) → one transaction; two raw events point to it.
- F3 **Receiver vs backfill (R8):** with permission granted, send an IDFC plain credit (no ref) → wait for it to appear → force a backfill (`am force-stop`, then open the app) → count raw events and transactions. Compare the `origin` the receiver stored with the inbox's `address` (`adb shell content query --uri content://sms/inbox --projection address`). Expected: one transaction.
- F4 Delete M1, then re-send M1's exact body and a whitespace variant → M1 does **not** come back (schema S4).
- F5 Run the catch-up 3 times in a row (kill/reopen) → counts unchanged.
- F6 SMS flood: 100 SMS in under 30 s (mixed banks, unique refs) → exactly 100 raw events and 100 transactions; none stuck in `pending`.

#### G. Transfers
- G1 Name first, then M3, then M4 → linked.
- G2 Reverse order: M4 first, then add the name, then M3 → linked (order independence, architecture §3.1).
- G3 Same amount, 45 minutes apart → **not** linked (outside ±30 min).
- G4 **Delete M3 only (R2)** → what does M4 show? Expected by intent: both deleted or M4 reverts. Record actual.
- G5 Two unrelated ₹500 payments, neither to "me" → not linked.

#### H. Data-consistency oracle (run after D, E, F, G and after every stress run)
For each of these, compute the value from the DB with SQL, compare it with what's on screen, and compare both with the expected value from §6.2:
- H1 "Spent this month" = `-SUM(amount_paise)` for expense, not deleted, in the IST month.
- H2 Row count on screen (scroll to the end, counting by UI dump) = non-deleted transactions (up to 500).
- H3 Every on-screen amount = its DB `amount_paise`, formatted.
- H4 Day headers group by **IST** date (a transaction at 00:30 IST is under that day, not the day before).
- H5 Invariants that must hold at all times:
  - no transaction with `amount_paise = 0`;
  - every `transfer_group_id` has exactly 2 non-deleted rows that sum to 0;
  - no `raw_events` row stuck in `pending` once processing is done;
  - every `parsed` raw event has a `transaction_id`;
  - no two non-deleted transactions with the same `(account_id, external_ref)`.

#### I. Time and money edge cases
- I1 Union SMS at `01-{MM}-{yyyy} 00:30:00` (first day of this month, 00:30 IST = previous day in UTC) → counted in **this** month.
- I2 Union SMS at the last day of the previous month, 23:30:00 → **not** counted this month; listed under that date.
- I3 HDFC "Sent" dated yesterday, arriving today → placed at 12:00 yesterday.
- I4 Future-dated SMS (next month) → where does it appear? Is it counted? Record.
- I5 Device time zone set to `America/New_York` → headers and the month total still follow IST (product rule). Reset afterwards.
- I6 Format: ₹0.01, ₹1,00,000.00, ₹1,23,45,678.90 (Indian grouping), negative values show the minus sign consistently.
- I7 Refund larger than the month's spending (R10) → negative total. Record how it looks.

#### J. Lifecycle, OS and permissions
- J1 Rotate on every screen with a half-filled form → state kept.
- J2 Home → reopen → same scroll position and data.
- J3 Process death in the background (`am kill` while on the Add screen with data typed in) → record what's restored (U10).
- J4 `am force-stop` → send M-type SMS → open the app → the transaction appears (catch-up).
- J5 Send an SMS, then kill the process within 1 s → open the app → the transaction exists.
- J6 **Month rollover (R1):** set the clock to the last day of the month 23:58 IST (Settings UI, automatic time off), open the app, add an expense, wait until after midnight with the app in the foreground, add another expense. Is "Spent this month" for the new month? Reset the clock afterwards.
- J7 Reboot the emulator with SMS pending → processed after boot.
- J8 Deny SMS permission twice → tap "Allow SMS access" again → what happens? (U4.)
- J9 Revoke SMS permission in Settings while the app is open → return → the card reappears; no crash.
- J10 Doze: `adb shell dumpsys deviceidle force-idle`, send an SMS, `unforce` → processed eventually.
- J11 Low storage / airplane mode: app works (no network is needed today).

#### K. Performance ("snappy, not laggy")
Measure on the debug build, and on a release build too if you allow it (§7). Repeat each 3 times; report the median.
- K1 Cold start: `adb shell am start -W -n dev.swayam.expensetracker/.MainActivity` → `TotalTime`. Target under 1,000 ms (debug: report it, don't fail).
- K2 Scroll the list with 500 transactions: `dumpsys gfxinfo dev.swayam.expensetracker reset`, then fling 10 times, then read gfxinfo. Target: janky frames under 5%, 90th percentile under 16 ms.
- K3 **Scroll during backfill (P1):** inbox holds 1,500 bank SMS; grant permission; scroll while it processes. Record jank % and how long the backfill takes.
- K4 With 1,500 transactions: the list shows exactly 500 (R7); the oldest visible date. Spent-this-month still correct.
- K5 Screen transitions (list → Add → list, list → Accounts) feel instant: no blank frames in screenshots taken right after the tap.
- K6 Time from Save to the row appearing in the list: under 300 ms.
- K7 Memory: `dumpsys meminfo` before and after the stress runs; no steady growth.

#### L. Stress
- L1 Monkey: `adb shell monkey -p dev.swayam.expensetracker --throttle 100 --pct-syskeys 0 -v 5000` (3 seeds) → no crash, no ANR. Afterwards, run H5.
- L2 SMS flood (F6) while monkey runs.
- L3 Rapid navigation: Add → Back 50 times fast → no crash, no duplicate screens on the back stack.
- L4 1,000 manual entries via a scripted loop (UI-driven or `input` events) → totals still correct (H1).

#### M. UI consistency and accessibility
- M1 Light and dark mode (`adb shell cmd uimode night yes/no`): every screen readable; income/transfer/expense colours distinguishable.
- M2 Two different wallpapers (dynamic colour): contrast still OK (L4).
- M3 Font scale 1.3 and 2.0 (`settings put system font_scale 2.0`): nothing clipped (Accounts bank chips, the amount column, the dialog).
- M4 Display size: smallest and largest (`wm density`), and a small phone (`wm size 720x1280`).
- M5 Landscape on every screen.
- M6 Long text: 300-character note, salary SMS title → readable, amount never squeezed off-screen (U8).
- M7 Accessibility: every tappable element in `uiautomator dump` has text or a content description (the FAB has "Add transaction"). Touch targets ≥ 48 dp. TalkBack walk-through of the golden path, if possible.
- M8 Keyboard on the Accounts screen: focus the last field → is it visible above the keyboard? (U11.)
- M9 Consistency: the same amount looks identical everywhere (row, dialog, total); wording is consistent ("Uncategorised" vs blank, "Back" vs "Cancel").

#### N. Security and privacy
- N1 `adb backup` / `allowBackup=false`: confirm with `dumpsys package` (flags).
- N2 Exported components: only `MainActivity` and `SmsReceiver` (protected by `BROADCAST_SMS`). Try `adb shell am broadcast -a android.provider.Telephony.SMS_RECEIVED` → rejected or ignored.
- N3 No SMS text, amounts or names in logcat (E21).
- N4 DB only in app-private storage; nothing in shared storage.
- N5 OTP and spoof tests (M11, M12) pass.

### 6.4 Exit criteria for the demo

- Pre-flight (A) all green.
- B (golden path) passes 3 times in a row on a fresh install.
- No **High** severity issue open, unless it's in the "don't demo that" list.
- H (data oracle) has zero mismatches.
- No crash or ANR in L.

### 6.5 Report format

`docs/testing/runs/<date>/report.md`:
1. Summary: pass/fail counts per suite, go/no-go for the demo.
2. Issues table: id, severity (Blocker / High / Medium / Low), suite case, steps to reproduce, expected, actual, evidence path, suspected code location.
3. Risk register results: each R/U/P/L item marked **Confirmed**, **Not reproduced** or **Not tested (why)**.
4. Performance table: metric, median, target, pass/fail, build type.
5. Demo guidance: what to show, what to avoid, what to say about gaps.

## 7. Decisions for you before the run

1. **Release build for perf numbers?** Debug Compose is a lot slower than release. To measure real snappiness, the release build type needs a signing config (the debug key is fine for a local test). This changes `app/build.gradle.kts`, so it's your call. Without it, perf numbers are debug-only and pessimistic.
2. **Fix-as-you-go or report only?** The prompt is written as report-only, so the run gives a clean picture and you decide which fixes go in before the meeting.
3. **Demo device.** Emulator on your screen, or a spare phone with a test SIM? Never your personal phone (privacy).

## 8. Demo-day checklist

- [ ] Fresh install on the demo device, seeded with the §6.2 dataset (not real data).
- [ ] Wallpaper and dark mode chosen and checked (dynamic colour).
- [ ] Notifications muted; battery saver off; screen timeout long.
- [ ] Rehearse B1–B7 twice, timed.
- [ ] Don't tap rows (U1) unless edit is built by then; avoid deleting a transfer leg (R2).
- [ ] Have a one-line answer ready for: backup, app lock, reports, net worth, Play Store, other banks.
- [ ] Know the roadmap (§5) and which items are non-goals and why.
