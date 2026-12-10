# Expense Tracker — Architecture

> Status: v0.1 (2026-12-10). This doc describes *how* the system meets [product.md](product.md). Section references like D2 point to decisions in that doc; references like A3 point to decisions in §9 below.

## 1. The big picture

There are three systems, each with one clear job:

```mermaid
flowchart LR
    subgraph Phone["Android phone"]
        SMS[(SMS inbox)]
        NOTIF[PhonePe / Paytm<br/>notifications]
        APP[Expense Tracker app<br/>+ Room database]
        SMS --> APP
        NOTIF --> APP
    end

    subgraph Supabase["Supabase (my project)"]
        PG[(Postgres)]
        FN[Edge Function<br/>dhan-postback]
        CRON[Scheduled job<br/>dhan-reconcile]
    end

    DHAN[Dhan API]

    APP <-->|sync over HTTPS| PG
    DHAN -->|webhook on order update| FN
    FN --> PG
    CRON -->|fetch trade book nightly| DHAN
    CRON --> PG
```

| System | Job | Why there |
|---|---|---|
| **Android app** | Capture SMS and notifications, parse them, show the UI | SMS and notifications only exist on the phone |
| **Supabase** | Backup, receiving Dhan events | Dhan needs a public URL to call, and a phone can't provide one |
| **Dhan** | Source of truth for trades | We only read from it |

**Rule of thumb:** put each piece of code next to the data it needs. Phone data is processed on the phone; Dhan data is processed on the server.

## 2. Inside the Android app

### 2.1 Layers

```
┌──────────────────────────────────────────────────────────────┐
│ UI layer (Jetpack Compose screens)                           │
│   draws the current state, sends user actions to ViewModels  │
├──────────────────────────────────────────────────────────────┤
│ ViewModels                                                   │
│   hold screen state, outlive screen rotation                 │
├──────────────────────────────────────────────────────────────┤
│ Domain: ingestion pipeline, categorizer, balance calculator  │
│   the actual rules of the app (plain Kotlin, no Android)     │
├──────────────────────────────────────────────────────────────┤
│ Data: repositories → Room (local DB), Supabase client        │
├──────────────────────────────────────────────────────────────┤
│ Android entry points: SmsReceiver, NotificationListener,     │
│   Workers, MainActivity                                      │
└──────────────────────────────────────────────────────────────┘
```

**Dependencies only point downward.** The UI knows about ViewModels, ViewModels know about the domain, and the domain knows nothing about the UI. That's what lets you test the parser without launching an app, and replace a screen without touching the business logic.

### 2.2 Single source of truth: Room

The UI **only ever reads from Room** (the local database). It never shows data straight from the network or straight from an SMS.

```
SMS arrives ──► pipeline ──► writes to Room ──► Room emits a Flow ──► screen redraws
Sync pulls  ──────────────► writes to Room ──┘
User edits  ──────────────► writes to Room ──┘
```

A `Flow` is a stream of values over time. Room re-runs your query and emits the new result whenever a table it depends on changes. So every way data can change goes through one path, and no screen can show stale data or disagree with another screen.

### 2.3 How the OS runs your app

This is the part most tutorials skip. Your app isn't one program running all the time. **Android starts your process when it needs one of your components, and kills it whenever it wants memory.** Each component below is an entry point the OS can use to start you:

| Component | What starts it | What it does here | Time limit / lifecycle |
|---|---|---|---|
| `Application` | Always first, whenever the OS creates your process for any reason | Builds the dependency container (§2.5) | Runs once per process start |
| `MainActivity` | You tap the app icon | Hosts all the Compose screens | Destroyed on rotation unless state lives in a ViewModel; killed in the background |
| `SmsReceiver` (a `BroadcastReceiver`) | The OS broadcasts `SMS_RECEIVED` when a text message arrives | Saves the raw SMS, then schedules processing | **About 10 seconds**, then the OS may kill it. Never do slow work here. |
| `TxnNotificationListener` (a `NotificationListenerService`) | The OS *binds* it (keeps a connection to it) once you grant notification access in Settings | Receives every posted notification; keeps only those from PhonePe and Paytm | Long-lived, but OEM battery savers (Xiaomi, Oppo, Vivo…) may kill it |
| Workers (`WorkManager`) | Scheduled by us; the OS runs them when their conditions are met (network available, etc.) | Parsing, SMS backfill, sync, re-parse | Survive reboots; delayed by battery-saving modes but **guaranteed to run eventually** |

**Example of why this matters:** an SMS arrives while the app is closed. The OS creates your process (`Application.onCreate` runs) with no UI at all, calls `SmsReceiver.onReceive`, and might kill the process seconds later. So the receiver does only the fastest safe thing: **write the raw SMS to Room and enqueue a worker.** All the real processing happens in the worker, which WorkManager guarantees will run.

> **Doze** is Android's deep-sleep mode when the phone is idle. It postpones network access and background jobs. Broadcasts like `SMS_RECEIVED` still get through, and WorkManager runs your work in a maintenance window or when the phone wakes up. Expect delays of seconds to minutes, never lost data.

### 2.4 Code layout (Gradle modules)

```
android/
├── app/        Android app: UI, ViewModels, receivers, workers, Room, sync
└── parser/     pure Kotlin/JVM module: SMS and notification parsers
```

There's only one extra module, and it's there for a specific reason (A2): **parsers are pure functions** (text in, structured result out) and they're the part most likely to have bugs. As a pure JVM module:
- its tests run in milliseconds on your laptop, with no emulator;
- the build *refuses* to compile if a parser accidentally imports something Android-specific. That rule is enforced by the build, not just by convention.

We'll split out more modules only when there's a concrete reason (YAGNI).

Inside `app/`, code is organized **by feature first** (`ingestion/`, `transactions/`, `review/`, `networth/`, `sync/`), not by type (`viewmodels/`, `screens/`). Everything that changes together lives together.

### 2.5 Dependency injection: manual, one file (A3)

Rather than a framework like Hilt, there's a single `AppContainer` class that builds every object (database, repositories, pipeline, Supabase client), created once in `Application`. That one file is a readable map of how the whole app is wired together. Hilt generates the same thing with annotations, and once you've seen it done by hand you'll understand exactly what Hilt automates. We'll switch if the file gets painful to maintain.

## 3. The ingestion pipeline

This is the heart of the app. Every source feeds the same pipeline:

```mermaid
flowchart LR
    S1[SmsSource] --> R
    S2[NotificationSource] --> R
    S4[Dhan, via sync] --> R
    S3[Manual entry<br/>no raw event, schema S6] --> T
    R[(raw_events<br/>saved FIRST,<br/>never changed)] --> P[Parse]
    P -->|fail| U[parse_status = failed<br/>shown in 'Unparsed' list]
    P --> N[Normalize<br/>paise, UTC, account]
    N --> D[Dedupe and merge]
    D --> L[Link transfers<br/>D5]
    L --> C[Categorize<br/>rules]
    C --> T[(transactions)]
```

### 3.1 Properties the pipeline guarantees

1. **Save the raw event first.** If parsing crashes, the input is still there. Re-parsing after a parser fix = re-run the pipeline over `raw_events`.
2. **Safe to run twice (idempotent).** Processing the same raw event twice gives the same result. This matters because workers can be retried, and backfill re-reads SMS the receiver already captured.
3. **Arrival order doesn't matter.** SMS before notification and notification before SMS must give the same final transaction.

### 3.2 The hard part: matching an SMS to a notification

For one PhonePe payment we may receive:
- **Bank SMS:** amount, account, UPI reference, balance. The merchant name is often a cryptic UPI ID.
- **PhonePe notification:** amount and a readable merchant name. Usually no account and no reference.

**Matching rule:** same amount + same direction (money in or out) + within ±5 minutes, matched one-to-one with the closest in time. When they match, the two are **merged into one transaction**: account and reference come from the SMS, the merchant name from the notification.

**Ambiguity:** two ₹20 payments within 5 minutes can't be told apart reliably. In that case we keep both, mark them `possible_duplicate`, and let the weekly review settle it. **When the code can't be sure, it should ask you rather than guess silently.**

**Notification only (HDFC payments under ₹100, D2):** the transaction is created from the notification alone. The account comes from a per-app setting ("PhonePe pays from HDFC"). If an SMS turns up later, it merges in as usual.

### 3.3 Duplicate keys

| Case | Key |
|---|---|
| Same SMS seen twice (receiver + backfill) | `raw_events.fingerprint` = hash(source + sender + body), unique. No time in it: receiver and backfill timestamp the same SMS differently ([schema §4.5](schema.md)) |
| Same bank transaction | `(account_id, external_ref)`, unique (D5) |
| Same Dhan trade | `trades.broker_trade_id`, unique. Not the order ID: one order can be filled in several trades ([schema §4.9](schema.md)) |

## 4. Data and sync

### 4.1 Who writes what

The simplest way to avoid sync conflicts is to **make sure two writers never write the same row.**

| Data | Written by | Synced |
|---|---|---|
| raw events, transactions from SMS/notifications/manual entry, categories, rules, review state | Phone | Phone → Supabase |
| Dhan raw events, trades, holdings, Dhan transactions | Edge Functions | Supabase → Phone |

The one overlap is me re-categorizing a Dhan transaction on the phone. It's handled by "last edit wins", using `updated_at`. That's acceptable for a single-user app.

### 4.2 Sync mechanics

- **IDs are UUIDs generated on the device,** not auto-increment numbers. The phone can create rows offline and they'll never clash with the server's.
- Every synced table has `updated_at` and `deleted_at`. **Never hard-delete synced rows** (a soft delete just sets `deleted_at`). A row that's simply gone can't tell the other side it was deleted.
- **Push (outbox pattern):** rows changed locally are flagged `dirty`. `SyncWorker` upserts them to Supabase, then clears the flag.
- **Pull:** fetch server-written rows where `updated_at > last_pull_cursor`, upsert them into Room, then move the cursor forward.
- **When:** periodically (every 6 h, when on a network) and right after the app opens. Freshness within minutes is enough.

### 4.3 Supabase setup

- **Auth:** one user (me), with email and password. Every table has a `user_id`, and **row-level security (RLS)** policies `user_id = auth.uid()`, so the database itself enforces that each user only sees their own rows. It's a single-user app, but RLS is still the real protection: the anon key ships inside the APK and anyone could extract it.
- **Never put the `service_role` key in the app.** It bypasses RLS. Only Edge Functions use it.
- **Migrations** are SQL files in `supabase/migrations/`, kept in git. Never change the schema by hand in the dashboard.

## 5. Dhan integration

```mermaid
sequenceDiagram
    participant D as Dhan
    participant F as dhan-postback (Edge Fn)
    participant DB as Postgres
    participant App as Phone
    D->>F: POST order update (hint)
    F->>D: GET order/trade details (verify)
    F->>DB: insert raw_event + trade + transaction (idempotent)
    Note over DB: nightly: dhan-reconcile fetches trade book,<br/>fills anything the webhook missed
    App->>DB: next sync pulls new rows
```

Two habits here:
- **Treat a webhook as a hint, not as the truth.** Anyone who discovers the URL could post fake data to it. So when a webhook arrives, the function **re-fetches the order from Dhan's API** with our token and stores that. The webhook URL also includes a secret path segment. (Check Dhan's current docs: if they sign their webhooks, verify the signature too.)
- **Webhooks get lost.** Servers go down and retries run out. A nightly **reconciliation** job compares Dhan's trade book with ours and fills any gaps. The webhook makes things fast; the nightly job makes them correct.

**Token:** Dhan access tokens expire. The token lives in Edge Function secrets, never on the phone. When it expires, the function records a `dhan_token_expired` status, the app shows a banner, and I paste a new token into the Supabase secrets. Automating token renewal can wait.

**Money to and from Dhan:** a bank debit whose counterparty matches Dhan's known UPI IDs or names is categorized as a `transfer` to the Dhan account, not an expense.

## 6. What can go wrong

Designing for failure is most of what makes a design senior. Each failure has a planned response:

| Failure | Effect | Response |
|---|---|---|
| Process killed mid-processing | Work lost | Raw event already saved; WorkManager retries the worker |
| Phone off when an SMS is sent | SMS delivered later | Nothing extra needed; it's processed on arrival |
| App force-stopped (by the user, or by phones that force-stop on swipe-away) | Android delivers **no** SMS broadcasts until the app is opened again, so the receiver misses them | Every process start runs a catch-up inbox scan from 1 day before the newest stored SMS; duplicates are dropped by fingerprint. Verified on the emulator |
| OEM battery saver kills the notification listener | Missed notifications | First-run setup asks me to exclude the app from battery optimization; an in-app health check shows "listener last active: …" |
| Bank changes its SMS format | Parse failures | They land in the "Unparsed" list; fix the parser, then re-parse |
| SMS and notification for the same payment | Possible double count | Matching and merging (§3.2) |
| Missed Dhan webhook | Missing trade | Nightly reconciliation |
| Offline | No sync | Room keeps working; sync catches up later |
| Computed balance ≠ "Avl bal" in SMS | A transaction was missed | Shown as an unexplained gap (D4) |

## 7. Security and privacy

- **On the phone:** the database lives in the app's private storage, which Android encrypts on modern phones. Disable Android's automatic cloud backup for the database (`android:allowBackup="false"`) so financial data doesn't end up in a backup you don't control. Adding an encrypted database library (SQLCipher) is optional later.
- **Permissions requested:** `RECEIVE_SMS`, `READ_SMS` (backfill), notification access (granted manually in Settings), `INTERNET`. Nothing else.
- **SMS filter at the door:** an SMS is stored only if (1) the sender ID contains letters (banks use IDs like `VM-HDFCBK`; a phone number can't, so a friend or scammer can't forge one from a normal phone), (2) a bank parser recognises it, and (3) it isn't an OTP. Everything else, including every personal message, is dropped before it touches the database.
- **Notification filter:** the listener discards every notification that isn't from an allowed app package (PhonePe, Paytm) **before** storing anything. WhatsApp messages never touch the database.
- **Never log raw SMS text** to Logcat. Other tools on the device can read logs.

## 8. Tech stack

| Concern | Choice | Why |
|---|---|---|
| Language | Kotlin (compiled by AGP 9's built-in Kotlin support) | The standard language for Android |
| UI | Jetpack Compose + Material 3 | Modern declarative UI: you describe what the screen shows for a given state, and Compose redraws when the state changes |
| Navigation | Navigation Compose | The official library |
| Local DB | Room | SQLite with compile-time-checked queries and Flow support |
| Async | Coroutines + Flow | The standard way to do async work in Kotlin |
| Background work | WorkManager | The only background work API that reliably survives Doze and reboots |
| DI | Manual `AppContainer` | A3 |
| Backend client | supabase-kt | Community Kotlin client for Supabase |
| Server code | Supabase Edge Functions (TypeScript/Deno) | Lives right next to the database |
| Scheduling (server) | `pg_cron` | Built into Supabase |
| Charts | Vico | A chart library made for Compose |
| Tests | JUnit for parsers (with your real masked SMS), Room in-memory tests for dedupe | Most tests go where the bugs will be |

## 9. Architecture decisions

### A1. Local-first, with Room as the single source of truth
**Why:** data is captured on the phone, the app has to work offline, and the UI stays simple (one data path). **Cost:** we have to build sync ourselves (§4).

### A2. Parsers in a separate pure-Kotlin module
**Why:** fast tests, and the build enforces the no-Android rule. **Cost:** one more `build.gradle.kts` file.

### A3. Manual dependency injection
**Why:** for learning, the whole object graph is visible in one file. **Cost:** some boilerplate. Revisit if `AppContainer` grows past roughly 150 lines.

### A4. Dhan handled entirely on the server
**Why:** it needs a public URL for webhooks, the token stays off the phone, and the nightly reconciliation runs even when the phone is off. **Cost:** a second language (TypeScript) and a deployment step.

### A5. Webhook as a hint, plus nightly reconciliation
**Why:** webhooks are neither authenticated nor reliable enough to trust on their own. **Cost:** one extra API call per event, plus a scheduled job.

## 10. Repository layout

```
Expense-Tracker/
├── docs/          product.md, architecture.md, schema.md
├── android/       Gradle project (app/, parser/)
└── supabase/      migrations/ (SQL), functions/ (Edge Functions)
```

## 11. Build order (follows the product phases)

1. `android/` skeleton: Compose, Room, `AppContainer`, manual entry and the transactions list.
2. `parser/` module, test-first, using your sample SMS → `SmsReceiver` + `IngestionWorker` + backfill.
3. Notification listener + matching and merging (§3.2) + the review screen.
4. Supabase project, migrations, RLS, `SyncWorker`.
5. Dhan Edge Functions + reconciliation.
6. Net worth, reports, charts.
