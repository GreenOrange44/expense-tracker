# Learn 02: Bank SMS → transactions

> This covers phase 2: the app reads bank SMS by itself, turns them into transactions, spots transfers between your own accounts, and tells you when it can't. Read it alongside the code in `android/`. As in 01, the goal is to be able to explain **every arrow** in the traces.

Phase 1 had one way in: you typed a transaction. Phase 2 adds a second one that **you don't control**. Messages arrive whenever the bank sends them, in formats the bank chooses. Your app may be closed, the phone may be asleep, and the same message may show up twice. Almost every design choice below comes from that change.

---

## 1. File map

```
android/
├── parser/                                   pure Kotlin: no Android, so tests run in ~1 s on your Mac
│   ├── MessageParser.kt      the contract: canParse(sender, text) / parse(...) → Parsed | Ignored | Failed
│   ├── ParseSupport.kt       shared tools: amount → paise, IST dates, "is this a business sender?",
│   │                         and BankSmsParser, the base class with the privacy filter and the OTP rule
│   ├── HdfcParser.kt         one class per bank. Each knows its formats as regexes
│   ├── IdfcParser.kt
│   ├── UnionBankParser.kt
│   └── src/test/…            19 tests on anonymised copies of your real SMS
│
└── app/src/main/
    ├── AndroidManifest.xml   + RECEIVE_SMS / READ_SMS permissions, + the SmsReceiver registration
    └── java/…/expensetracker/
        ├── AppContainer.kt           now also builds: IngestionPipeline, IngestionScheduler, SetupRepository
        ├── core/Identity.kt          how "is this me?" names are compared (spaces collapsed, upper-case)
        ├── data/db/
        │   ├── Entities.kt           + AccountIdentifierEntity, RawEventEntity, BalanceSnapshotEntity
        │   ├── Daos.kt               + queries for each of those, plus transfer candidates
        │   └── AppDatabase.kt        version 2, AutoMigration(1 → 2)
        ├── ingestion/
        │   ├── SmsReceiver.kt        the OS calls this when an SMS arrives. Saves, schedules, returns
        │   ├── IngestionWorker.kt    WorkManager job: runs the pipeline over everything pending
        │   ├── SmsBackfillWorker.kt  WorkManager job: reads the inbox (365 days the first time, then catch-up)
        │   ├── IngestionScheduler.kt lets ViewModels say "process soon" without holding a Context
        │   └── IngestionPipeline.kt  the heart: capture → parse → find account → dedupe → transfers
        ├── setup/SetupRepository.kt  add accounts and "this is me" identifiers (with validation)
        ├── accounts/                 the Accounts screen + its ViewModel
        └── transactions/list/        + SMS permission card, + "needs attention" card, + transfer styling
```

**Who calls whom:**

```mermaid
flowchart LR
    OS([Android OS]) -->|SMS_RECEIVED broadcast| R[SmsReceiver]
    R -->|capture| P[IngestionPipeline]
    R -->|enqueue| W[IngestionWorker]
    W -->|processPending| P
    P -->|canParse / parse| X[parser module]
    P --> DB[(Room)]
    UI[List screen] -->|permission granted| B[SmsBackfillWorker]
    B -->|query inbox| CP([SMS ContentProvider])
    B -->|capture| P
    A[Accounts screen] -->|requeueFailed / recheckSelfTransfers| P
    DB -->|Flow| UI
```

Notice that **nothing calls the UI**. The pipeline writes to Room; Room's invalidation tracker re-runs the list screen's query; the screen redraws. That's the "single source of truth" from architecture §2.2 doing its job: the receiver, the worker and the screen never talk to each other directly.

---

## 2. Trace A: an HDFC SMS arrives while the app is closed

1. **The modem receives the SMS.** The phone's telephony service (part of the OS, not your app) decodes it and sends a broadcast: an `Intent` with action `SMS_RECEIVED` and the message inside.
2. **The OS checks the manifest.** It finds that `SmsReceiver` is registered for that action. Your app isn't running, so the OS **starts a new process for it**: it forks the Zygote (a pre-warmed process that already has the Android framework loaded), creates `ExpenseTrackerApp`, and calls `onCreate()`, which builds the `AppContainer`. No Activity and no UI are created.
3. **`SmsReceiver.onReceive()` runs on the main thread.** It:
   - joins multipart pieces (a long SMS arrives as several parts) back into one text per sender;
   - calls `goAsync()`, which means "don't consider me finished when `onReceive` returns";
   - launches a coroutine on `appScope` (background threads) and returns immediately.
4. **`pipeline.capture()`** is the privacy filter, then the save:
   - `parsers.none { canParse }`: is the sender a business ID (contains letters)? Does the text contain "HDFC Bank"? Is it **not** an OTP? If any answer is no, it returns `false` and **nothing is written**. Your friend's message ends here.
   - Otherwise it computes `fingerprint = sha256("sms|VM-HDFCBK-S|<text>")` and inserts a `raw_events` row with status `pending`. The insert uses `IGNORE`: if the same fingerprint already exists, it returns `-1` and nothing changes.
5. **If something was stored, `IngestionWorker.enqueue()`.** WorkManager writes that request into **its own SQLite database**. Then `pending.finish()` tells the OS the receiver is done. Elapsed so far: a few milliseconds.
6. **WorkManager runs the worker** (usually within seconds; later if the phone is in Doze). If the process was killed in between, WorkManager starts it again and runs the job. That's why we saved the raw text *before* parsing.
7. **`processPending()`** reads pending events in batches of 50. For each one:
   - picks the parser whose `canParse` is true → `HdfcParser.parse()` → `Parsed(amount = -7000, last4 = "4321", counterparty = "AN TRADING CO", ref = "802421478123", …)`;
   - inside **one database transaction** (`withTransaction`): find the account (HDFC + last4 4321) → check whether a transaction with that ref already exists in that account → if not, insert one (`kind = expense`, `review_state = unreviewed`) → try to link a transfer partner → save a balance snapshot if the SMS had a balance → mark the raw event `parsed` with the new transaction's id.
8. **Room notices the write** to `transactions` and re-runs any active query on it. If the list screen is open, it redraws with the new row tagged "new". If it isn't open, nothing happens until you open it, when the query runs fresh.

**Why the split between receiver and worker?** The receiver has roughly **10 seconds** before Android considers the app stuck. Parsing is fast, but database work, transfer matching and a cold process start add up, and a slow phone in Doze is unpredictable. So the receiver does the one thing that must not be lost (saving the text) and hands everything else to a job that the OS guarantees to run eventually.

---

## 3. Trace B: you tap "Allow SMS access" (backfill)

1. `rememberLauncherForActivityResult(RequestMultiplePermissions())` asks the **OS** to show its dialog. Your app can't draw or change that dialog. That's deliberate: otherwise any app could fake one.
2. You tap Allow. The OS records the grant **per app** and returns the result to the callback. Note that the callback can arrive after a configuration change or even after your process was recreated. The Activity Result API handles that, which is why we use it instead of the old `onRequestPermissionsResult`.
3. Callback → `viewModel.onSmsPermissionGranted()` → `scheduler.backfillInbox()` → enqueues `SmsBackfillWorker` with unique name `sms-backfill` and policy **REPLACE**: if a routine catch-up scan was queued earlier (when there was no permission yet), it is cancelled and this real scan takes its place.
4. The worker checks `READ_SMS` again (it can be revoked at any time in Settings), then queries the SMS **ContentProvider**: `Telephony.Sms.Inbox`, columns `address, body, date`, last 365 days.
5. Each row goes through the **same `capture()`** as the receiver. The privacy filter runs again, so the backfill stores only bank SMS too.
6. Any message the receiver *already* stored is dropped by the fingerprint's unique index. This is why the fingerprint has no timestamp: the receiver and the inbox give the same SMS **different times** ([schema §4.5](../schema.md)).
7. If anything new was stored → enqueue the ingestion worker → Trace A from step 6.

On the emulator, the "Test ping from HDFC Bank" SMS I'd sent *before* granting permission showed up as an `ignored` row afterwards. That's the backfill finding it in the inbox.

---

## 4. Trace C: an SMS for an account you haven't added yet

This is what actually happened in the end-to-end test:

1. SMS "Sent Rs.70.00 From HDFC Bank A/C *4321 …" arrives. Captured, parsed fine.
2. `record()` looks for an HDFC account ending 4321 and finds none. Instead of guessing (creating an account, or attaching it to "some HDFC account"), it marks the raw event **failed** with a message written for *you*: "No HDFC account ending 4321. Add it in Accounts, then retry."
3. `rawEventDao.observeFailed()` is a Flow, so the list screen's red **"needs attention"** card appears by itself.
4. You add the account on the Accounts screen. On success the ViewModel calls `pipeline.requeueFailed()` (all `failed` → `pending`) and `scheduler.processSoon()`.
5. The worker re-runs. This time the account exists → transaction created → card disappears. The screen said "Added HDFC. Re-processing 1 SMS."

**The pattern:** *fail loudly, keep the input, make retry cheap.* Because the raw text was never thrown away, fixing the cause (a missing account, or a parser bug fixed in a future version) is just "set them back to pending". This is the same reason `raw_events` input columns are never updated.

---

## 5. Trace D: a ₹500 transfer from HDFC to IDFC

Two SMS for one movement of money, in either order:

- HDFC: "Sent Rs.500.00 From HDFC Bank A/C *4321 To ASHA PATEL … Ref 059443051234"
- IDFC: "Your A/C XXXXX147788 is credited with INR 500.00 on 10/12/26 20:49 …" (**no reference at all**)

What happened in the test:

1. The HDFC SMS arrived **before** "Asha Patel" was on the "This is me" list. So it was saved as an ordinary ₹500 **expense**.
2. I added "Asha Patel" as *my name*. `addIdentifier` → `pipeline.recheckSelfTransfers()` → found the earlier transaction whose counterparty normalises to `ASHA PATEL` → changed it to `transfer` → tried to pair it (no partner yet).
3. The IDFC credit arrived. `insertNew()` → it isn't "to me" by name (there is no name in it), so it starts as `income` → `linkTransfer()` looks in *other* accounts for **−₹500 within ±30 minutes**. It found the HDFC row, which is **already a transfer**, so the pair is trusted → both rows get `kind = transfer` and the same `transfer_group_id`.
4. "Spent this month" went from ₹1,254.50 to ₹1,417.50 = +₹70 + ₹93. The ₹500 is **not** counted, because moving money between your own accounts isn't spending.

**Why "at least one side is already a transfer"?** Without that rule, *any* −₹500 and +₹500 within half an hour would be glued together: rent paid out and a friend repaying you would turn into a fake transfer, and both would vanish from your reports. A wrong merge hides money; a missed merge only shows a pair you can fix by hand. When unsure, the code chooses the mistake that's **visible**.

**Arrival order:** if IDFC had arrived first, it would have been saved as income, unpaired. Then HDFC arrives, is recognised as "to me" by name, and *its* `linkTransfer` finds the IDFC row. Same end state. This is guarantee 3 of architecture §3.1, and it works because **each new row looks for a partner that's already there**. Neither side waits for the other.

---

## 6. Concepts

### 6.1 BroadcastReceiver and `goAsync()`
- A broadcast is the OS (or an app) shouting "this happened" to everyone registered. A **manifest-registered** receiver can wake your app from nothing. Since Android 8 most implicit broadcasts can no longer do that (it drained batteries), but `SMS_RECEIVED` is on the short exemption list.
- `onReceive` runs on the **main thread**, and the receiver object is considered dead once it returns. Normally the process may be killed right after that. `goAsync()` returns a `PendingResult` that keeps the broadcast "open" until you call `finish()`. It **buys you a background thread, not more time**: the ~10 s budget still applies.
- `android:permission="android.permission.BROADCAST_SMS"` in the manifest means "only a sender holding BROADCAST_SMS may deliver to me". Only the system holds that, so **another app can't send a fake bank SMS** to your exported receiver. Without that line, any app on the phone could inject transactions.

### 6.2 WorkManager
- It's a **persistent job queue**: requests are written to WorkManager's own SQLite database, so they survive process death and reboot. Under the hood it uses `JobScheduler`, which respects Doze and battery saver.
- **Unique work** prevents pile-ups. The policy is a real decision:
  - Ingestion uses **APPEND_OR_REPLACE**: if a run is active, queue exactly one more after it. With KEEP, an SMS arriving mid-run could be stranded: the running worker already fetched its batch, and KEEP would drop the new request.
  - Backfill uses **REPLACE** when permission is granted (it must win over a stale catch-up) and **KEEP** for the routine catch-up on app start (one scan in flight is enough). Same job, same unique name; the policy expresses *who* is asking.
- `CoroutineWorker.doWork()` is a `suspend` function, already running off the main thread. Returning `Result.success()` tells WorkManager it's done. `Result.retry()` would mean "try again later, with backoff".

### 6.3 ContentProvider: the SMS inbox
- Apps can't open each other's files. A **ContentProvider** is how one process exposes data to another through a URI (`content://sms/inbox`) and a SQL-like `query()`. The OS checks the caller's permission (`READ_SMS`) on every query.
- The SMS database belongs to the phone's SMS provider, not to you. You only ever get a **cursor**: a window onto rows streamed across processes. Close it (`use {}`) or you leak that cross-process connection.

### 6.4 Runtime ("dangerous") permissions
- Some permissions are granted at install (INTERNET). SMS permissions are **dangerous**: the manifest only *declares* them, and the user must grant them at runtime through the OS dialog. They can also be **revoked** later in Settings. When that happens, Android **kills your app's process**, so no running code is left holding a permission it no longer has. When you come back, the list screen starts fresh and checks again. A background job could still run later without the permission, which is why the backfill worker checks again before querying.

### 6.5 The trust boundary and the privacy filter
- Everything from outside the app is **untrusted input**: the sender ID, the text, even the timestamp. So:
  1. **Who sent it?** A business sender ID (letters, like `VM-HDFCBK-S`) can only be registered by companies with Indian carriers. A phone number can't contain letters, so a person can't easily forge one.
  2. **Do we need it?** Only messages a bank parser recognises are stored. Everything else is never written, not even as "ignored".
  3. **Is it sensitive and useless?** OTPs are refused at the door (this phase's bug, see §9).
- **Data minimisation** is a design principle, not just politeness. Data you never stored can't leak, can't be subpoenaed, and doesn't need deleting.

### 6.6 Idempotency keys: two layers of "have I seen this?"
| Layer | Key | Catches |
|---|---|---|
| Raw event | `fingerprint` = hash(source, sender, text) | the *same message* delivered twice (receiver + backfill) |
| Transaction | `(account_id, external_ref)` | *different messages* about the same payment (e.g. an SMS and, in phase 4, a notification) |

Each layer answers a different question. Fingerprint alone can't merge an SMS with a notification (different text); ref alone can't stop re-parsing the same SMS when the ref is missing (IDFC plain credits have none).

### 6.7 Database transactions (`withTransaction`)
`record()` does up to five writes: transaction, two transfer updates, snapshot, raw-event status. If the process dies after the second, you'd have a transaction whose raw event still says `pending`, and the next run would create a **duplicate**. `withTransaction` makes the five writes **all-or-nothing**: SQLite writes them to the WAL and commits atomically. Rule of thumb: **if several writes must agree with each other, they belong in one transaction.**

### 6.8 Room auto-migrations and the exported schema
- `exportSchema` writes `app/schemas/…/1.json` and `2.json` at build time: an exact description of each version's tables. `AutoMigration(1 → 2)` diffs the two and generates the `CREATE TABLE` SQL. This worked because we only **added** tables. Renames or column type changes need a hand-written `Migration` or an `@AutoMigration(spec = …)`.
- `MigrationTest` creates a real v1 database with data, runs the migration, and has Room **validate** the result against `2.json`. That's the safety net that tells you, before your phone does, that an upgrade would lose your data. The upgrade was also checked for real: the phase 1 app, with its three transactions, was upgraded in place and kept all three.

### 6.9 Gradle dependency resolution (the bug from §9)
A library you depend on brings its own dependencies (**transitive** dependencies). When two of them want different versions of the same library, Gradle picks one, usually the **highest**. The test APK has an extra rule: it must use the **same versions as the app it tests**, because both run in one process. So the test classpath was forced down to the app's version, which was too old for `room-testing`. A **constraint** (`constraints { implementation(…) }`) raises the floor for the whole graph without adding a direct dependency.

---

## 7. Alternatives and wrong answers

| Instead of… | Someone might… | Why not (here) |
|---|---|---|
| Receiver saves + worker parses | Parse and save everything inside `onReceive` | Works on your fast phone, fails on a slow one or during a cold start in Doze: the receiver is killed mid-write and the SMS is gone |
| Same | Start a foreground Service | Needs a visible notification and a declared type, and since Android 12 you mostly *can't* start one from the background. WorkManager exists exactly for "must run, not urgent" |
| Store raw, then parse | Parse straight to `transactions` | A parser bug would silently corrupt or drop data, with no way to re-run. We'd also lose the "needs attention" list |
| Regex per bank format | Train an ML model / call an LLM | For 3 banks × ~4 formats, regexes are exact, testable, offline and private. An LLM would mean sending your bank SMS to a server. Revisit if you ever support 50 banks |
| Same | One generic "find any amount" regex | It would read "Avl bal INR 13,141.55" as a transaction amount. Each format needs to know which number is which |
| Fail when the account is unknown | Auto-create an account from the SMS | Then a typo in a regex, or a spoofed SMS, creates phantom accounts. Making you add accounts is a cheap human check |
| Pair transfers only when one side is known | Pair any opposite amounts in a time window | Fake transfers hide real income and spending (Trace D) |
| `READ_SMS` | Notification listener only | Coming in phase 4 for PhonePe/Paytm. But notifications can't be backfilled and are often dismissed. SMS is the bank's own record |
| Reading SMS at all | India's **Account Aggregator** framework (RBI-regulated, consent-based bank data APIs) | The "proper" answer for a product: structured data, no parsing. But it needs a licensed partner (FIU registration) and a server. Overkill for a personal app, though a real company would go this way. Also worth knowing: **Google Play restricts SMS permissions** to default SMS apps and a few approved uses. This app is fine sideloaded for yourself; publishing it on Play with `READ_SMS` would likely be rejected |
| UPI IDs typed in the app, stored in Room | Hard-code them in a Kotlin constant / `BuildConfig` | They'd be in git and in every APK you share. Changing them would need a rebuild. Your call, and the right one |
| Same | Store them in the Android Keystore / EncryptedSharedPreferences | The Keystore is for **secrets** (keys, tokens): things that grant access. Your name and UPI ID are personal data that the pipeline must *read and compare* constantly. App-private storage with backups off is the proportionate protection |

---

## 8. Experiments

All of these use the emulator. `adb emu sms send <sender> "<text>"` makes the emulator deliver an SMS exactly as a carrier would.

1. **Process death between receive and parse.** Press Home, send an SMS with `adb emu sms send …`, and immediately run `adb shell am kill dev.swayam.expensetracker`. That kills the process the way Android does when it needs memory. Open the app. Was the transaction still created? Which component made that possible?
   - *Don't* use `am force-stop` for this. Force-stop is "the user stopped this app": Android puts it in a **stopped state** where it receives **no broadcasts** and its scheduled jobs are cancelled, until you open it again. Try it and send an SMS: nothing is captured. That's the OS protecting the user's choice, not a bug in the app.
2. **The spoof test.** Send a perfectly formatted HDFC SMS from a *phone number*: `adb emu sms send 9876543210 "Sent Rs.9999.00 From HDFC Bank A/C *4321 To ME On 10/12/26 Ref 111111111111"`. Nothing should appear. Find the exact line of code that stopped it.
3. **Duplicate delivery.** Send the same bank SMS twice. How many `raw_events` rows? How many transactions? Now change one character in the second copy's text but keep the same Ref. How many rows of each now, and which layer of §6.6 caught it?
4. **Revoke permission.** Settings → Apps → Expense Tracker → Permissions → SMS → Don't allow. Return to the app. What does the list screen show, and why didn't the app crash?
5. **Break a parser on purpose.** In `HdfcParser.kt`, change `Sent` to `Paid` in the regex. Run `./gradlew :parser:test`. Which tests fail, and how quickly? (That's why the parser is a pure-Kotlin module.) Revert it.
6. **Order independence.** Remove "Asha Patel" from "This is me". Send the IDFC credit *first*, then the HDFC "Sent … To ASHA PATEL" SMS. Are they paired? Now add the name back. What changed, and which function did it?
7. **Read the database yourself.** The commands from the test run:
   ```bash
   adb exec-out run-as dev.swayam.expensetracker cat databases/expense-tracker.db > /tmp/et.db
   ```
   Copy the `-wal` file the same way (the newest writes live there until a checkpoint), then:
   ```bash
   sqlite3 /tmp/et.db "SELECT origin, parse_status, parse_error FROM raw_events"
   ```
   Find the ignored rows. Why is each one ignored?

---

## 9. What this phase taught us (2026-12-10)

The honest list. Each one was found by **running the real thing**, not by reading the code.

1. **I stored OTPs.** The OTP check lived in `parse()`, which runs *after* the message is saved. So OTPs were correctly marked "ignored", but their text sat in the database. The fix moved the check into `canParse()`, the filter at the door. **Lesson:** "ignored" and "never stored" are different promises. Decide which one a piece of data deserves *before* you write it.
2. **Duplicate "this is me" entries were possible.** I'd described a unique key `(account_id, kind, value)` in the schema as if it protected us. But SQL treats every `NULL` as different from every other `NULL`, and "me" rows have `account_id = NULL`. So the key protected nothing. The fix is an app-level check using the *same* comparison the pipeline uses (`Identity.normalize`), so "asha  patel" counts as a duplicate of "Asha Patel". **Lesson:** a constraint you didn't test is a hope, not a constraint.
3. **The error message was invisible.** The Accounts screen had one shared message line at the top of a scrolling list. Using the card at the bottom, you'd tap Add and apparently nothing happened. The fix: each card shows its own feedback under its own button. **Lesson:** feedback belongs next to the action that caused it.
4. **Flattened line breaks.** HDFC's "Sent" SMS is multi-line. Some phones and forwarding apps turn line breaks into spaces. The first regex required `\n`, so it was fragile. The fix allows any whitespace, with a test of the flattened version. `HdfcParser.version` went from 1 to 2 so it's recorded which events were parsed by the old rule.
5. **MigrationTest crashed with `AbstractMethodError`.** The cause wasn't in our code: two libraries disagreed on a third library's version (§6.9). An `AbstractMethodError` or `NoSuchMethodError` at runtime almost always means "compiled against version X, running with version Y". `./gradlew :app:dependencies` showed it in one command.
6. **A stale build cache.** After the dependency change, KSP failed with "Number of loaded files in snapshots differs". That's an incremental-build cache bug, not a code problem. `./gradlew :app:clean` fixed it. **Lesson:** when a build error mentions caches or snapshots rather than your code, clean before debugging.
7. **My own test script had a bug.** One of my test SMS said "credited … on . Your new balance": the `date` command I used to insert the time failed silently. The app did the right thing: it couldn't parse that text, so it marked it **failed** and showed it in "needs attention". That row is still on the emulator, and it's correct to stay there. **Lesson:** when a test fails, check the test before blaming the code.
8. **SMS were missed while the app was force-stopped (found, then fixed).** Verified on the emulator: after `am force-stop`, a bank SMS was never captured, while after a normal `am kill` it was (the OS started the app just for it). The backfill would have found it in the inbox, but it only ran once, when permission was first granted. This matters more than it sounds: some Android phone brands sold in India force-stop apps when you swipe them away from recents.
   - **The fix:** `ExpenseTrackerApp.onCreate()` now asks for a **catch-up scan** on every process start. Opening a force-stopped app starts its process, so the catch-up always runs at the moment it's needed.
   - **The window** is `SmsBackfillWorker.scanFrom()`: from **1 day before the newest SMS already stored**, or 365 days if there's none. A fixed "last 7 days" would silently lose a two-week gap; resuming from what we have covers any gap and needs no extra bookkeeping. The 1-day overlap absorbs the difference between the carrier's clock and the phone's.
   - **Why it's safe to run so often:** capture is idempotent (fingerprint), so re-reading a day of SMS stores nothing new. That property, designed in for receiver-vs-backfill, made this fix a few lines long.
   - **Two triggers, two policies** on the same unique work name: permission granted → `REPLACE` (a catch-up queued before the grant would find no permission and must not block the real scan); app start → `KEEP` (one scan in flight is enough).
   - Verified: three SMS sent while the app was stopped all appeared after opening it, and one the receiver had already caught was not duplicated.

---

## 10. Self-check

Answer without looking, then check against the traces.

1. The app is closed and an SMS arrives. List every component that runs, in order, until the row appears in the list the next time you open the app.
2. Why does `SmsReceiver` not parse the message itself? What exactly would go wrong if it did, and on which kind of phone?
3. What stops another app on the phone from sending your receiver a fake "HDFC debited ₹1" broadcast? What stops a person from sending you a fake HDFC SMS?
4. The same SMS reaches the app twice: once via the receiver, once via backfill. Walk through why only one transaction exists. Why would including the timestamp in the fingerprint break this?
5. An SMS for an account you haven't added arrives. What does the user see, and what happens, step by step, when they add the account?
6. Why must `record()` run inside `withTransaction`? Describe a crash that would cause a duplicate without it.
7. Why does transfer pairing without a shared reference require one side to already be a transfer? Give a real-life example of the wrong pairing it prevents.
8. Your name and UPI ID: why not hard-code them, and why not put them in the Keystore?
9. `APPEND_OR_REPLACE` vs `KEEP`: describe the exact timing where KEEP would lose an SMS for the ingestion worker.
10. A unique key includes a nullable column. What does it actually guarantee for rows where that column is NULL?
11. Why does the catch-up scan start from "newest stored SMS minus a day" rather than "the last 7 days"? Why is it triggered in `Application.onCreate` and not in `MainActivity`?
