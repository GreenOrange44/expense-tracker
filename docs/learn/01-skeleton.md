# Learn 01 — The app skeleton

> This covers phase 1: manual entry and the transaction list. Read it alongside the code in `android/`. You don't need to understand every line, but you should be able to explain **every arrow** in the two traces below.

## How to use these learn docs

Each phase gets one doc like this, with the same structure:

1. **File map:** what each file does, who calls it, and what it calls.
2. **Traces:** follow one real event through every file, step by step.
3. **Concepts:** the Android and Kotlin mechanics behind the traces.
4. **Alternatives and wrong answers:** the other ways to do it, and why we didn't.
5. **Experiments:** break things on purpose and watch what happens.
6. **Self-check:** questions to answer without looking.

---

## 1. File map

```
android/
├── settings.gradle.kts          which modules exist; where to download libraries from
├── gradle/libs.versions.toml    every library version, in one place
├── parser/                      pure Kotlin. Only the MessageParser contract for now (phase 2 fills it)
└── app/
    ├── build.gradle.kts         plugins + dependencies for the APK
    ├── schemas/                 (created on first build) Room schema JSON per version: commit it!
    └── src/main/
        ├── AndroidManifest.xml  tells the OS: our Application class, our launcher Activity
        └── java/dev/swayam/expensetracker/
            ├── ExpenseTrackerApp.kt   OS calls this first → creates AppContainer
            ├── AppContainer.kt        builds and holds every long-lived object (manual DI)
            ├── MainActivity.kt        the window; hands it to Compose
            ├── core/Ids.kt            UUIDv7 + deterministic IDs for seed data
            ├── core/Money.kt          paise ↔ "₹1,234.50"
            ├── data/db/               Room: Entities (tables), Daos (SQL), Converters, AppDatabase (+ seeding)
            ├── setup/SetupRepository  accounts + categories, as simple Choice(id, label)
            ├── transactions/
            │   ├── TransactionRepository   the only door to transactions; applies the sign rule
            │   ├── list/                   list screen + its ViewModel
            │   └── add/                    add screen + its ViewModel
            └── ui/                    theme, navigation, ViewModel factory
```

**Who depends on whom** (arrows point to what's being used):

```
Screen ──► ViewModel ──► Repository ──► DAO ──► Room/SQLite
  ▲            │
  └── state ───┘          AppContainer creates Repositories; the ViewModelFactory hands them to ViewModels
```

Nothing points back up. The database doesn't know screens exist.

---

## 2. Trace A: you tap the app icon (a "cold start")

| # | What happens | Where |
|---|---|---|
| 1 | The launcher asks the OS to start the Activity tagged `MAIN`/`LAUNCHER`. | `AndroidManifest.xml` intent-filter |
| 2 | There's no process for our app yet, so the OS **forks a new process** from Zygote (a pre-warmed process that already has the Android framework loaded) and loads our APK. | OS |
| 3 | The OS creates our `Application` subclass and calls `onCreate()`. | `ExpenseTrackerApp.onCreate` |
| 4 | `AppContainer` is constructed. **The database is NOT opened yet:** every field is `by lazy`. | `AppContainer` |
| 5 | The OS creates `MainActivity` and calls `onCreate()` → `setContent { … }`. | `MainActivity` |
| 6 | Compose runs `ExpenseTrackerTheme` → `AppNavHost` → the start destination `"transactions"` → `TransactionListScreen()`. | `ui/AppNavHost.kt` |
| 7 | `viewModel(factory = AppViewModelFactory)` asks: "is there already a `TransactionListViewModel` for this screen?" No → the factory's `initializer` builds one, asking the container for `transactionRepository`. **Now** the lazy chain fires: repository → `database` → `AppDatabase.build()`. | `ui/ViewModelFactory.kt` |
| 8 | The ViewModel's `uiState` is set up: `combine(observeRecent(), observeSpentThisMonth())…stateIn(…)`. Nothing has queried the DB yet; it only has the default `TransactionListUiState()` (loading). | `TransactionListViewModel` |
| 9 | `collectAsStateWithLifecycle()` subscribes. `WhileSubscribed` sees a subscriber and **starts** the upstream Flows. | `TransactionListScreen` |
| 10 | Room opens the SQLite file on a background thread. It doesn't exist yet → Room creates the tables → `SeedCallback.onCreate` inserts 10 categories + Cash. | `data/db/AppDatabase.kt` |
| 11 | Both queries run and emit. `combine` builds a new `TransactionListUiState(isLoading = false, …)`. | ViewModel |
| 12 | The StateFlow's value changes → Compose state changes → Compose **recomposes**: it re-runs only the composables that read the changed state, and the screen redraws. | Compose |

## 3. Trace B: you save a ₹20 chai

This is a loop called **unidirectional data flow**: events go *up*, state comes *down*.

```
 ┌───────────── state (StateFlow) ─────────────┐
 ▼                                              │
Screen ── event: save() ──► ViewModel ──► Repository ──► DAO.insert ──► SQLite
                                                                         │
List screen ◄── recompose ◄── StateFlow ◄── combine ◄── Room Flow re-emits ┘
```

1. You type `20`. `OutlinedTextField` calls `onValueChange("20")` → `viewModel.onAmountChange` → `form.update { copy(amountText = "20") }`. The form StateFlow emits → `combine` emits → the screen recomposes with "20" in the box. **The text field shows what's in the state, not what you typed.** If the ViewModel ignored the change, the box would stay empty.
2. You tap Save → `viewModel.save()`.
3. `Money.parseToPaise("20")` → `2000`. Validation happens in the ViewModel, not the screen.
4. `viewModelScope.launch { … }` starts a **coroutine**: work that can pause without blocking the main thread.
5. `TransactionRepository.addManual` applies the **sign rule** (expense → `-2000`), generates a UUIDv7, and stamps `created_at` with `clock.instant()`.
6. `dao.insert(...)` is a `suspend fun`. Room runs it on its own background thread pool. The coroutine pauses here, and **the main thread stays free to draw frames**.
7. The insert commits. Room's **invalidation tracker** notices the `transactions` table changed and re-runs every *active* Flow query that reads that table.
8. The add screen gets `saved = true` → `LaunchedEffect` calls `onDone()` → `popBackStack()` → the list screen is visible again.
9. The list's Flows already re-emitted in step 7, so the new row and the new "Spent this month" total are already there.

**Notice what you didn't write:** no "refresh the list" call anywhere. The list updates because it **observes** the database. That's architecture §2.2 (single source of truth) actually working.

---

## 4. Concepts

### 4.1 Process, components and lifecycle
- Your app = a Linux process + components the OS can create (Application, Activity, later a BroadcastReceiver, Service, Worker). **The OS decides when each one exists.**
- An **Activity** is destroyed and recreated on rotation, dark mode changes and language changes. Anything stored in the Activity is lost. That's why it holds nothing.
- A **ViewModel** belongs to a screen's *back-stack entry*, not to the Activity instance. It survives rotation and is cleared when you leave the screen for good (pressing back). Then `viewModelScope` is cancelled, so any coroutine still running stops.
- **Process death:** in the background, the OS may kill the whole process. ViewModels die too. Room data survives (it's on disk). A half-typed form doesn't (see the experiments).

### 4.2 Coroutines
- `suspend fun` = "this function may pause". It can only be called from another suspend function or from inside a coroutine (`launch`).
- **Scope** = who owns the work. `viewModelScope` is cancelled when the ViewModel is cleared, so work can't outlive the screen that started it.
- **Threads:** you never pick one here. Room moves its suspend and Flow queries off the main thread. Compose runs on the main thread. Rule: the main thread draws; nothing slow runs on it. Room *throws an exception* if you query it on the main thread.

### 4.3 Flow vs StateFlow (the "flowstate" you asked about)
| | `Flow` | `StateFlow` |
|---|---|---|
| Kind | **Cold**: does nothing until someone collects it; each collector gets its own run | **Hot**: one shared stream that exists whether or not anyone is collecting |
| Current value? | No | Yes, always (`.value`) |
| Here | Room queries (`observeRecent`) | `uiState` in the ViewModels, `form` |
| Built with | `dao.observe…()`, `map`, `combine` | `MutableStateFlow(…)` or `.stateIn(scope, started, initial)` |

`stateIn` is the bridge between the two. The cold DB query becomes a hot value the screen can read instantly. `SharingStarted.WhileSubscribed(5_000)` means: run the query while someone is watching, and keep it running 5 s after the last watcher leaves. A rotation reconnects within that window, so the query doesn't restart.

### 4.4 Compose
- A `@Composable` function **describes** the UI for the current state; it doesn't change the UI step by step. The Compose compiler plugin rewrites these functions so they can be **re-run (recomposed)** when the state they read changes.
- **State** = something Compose watches. `collectAsStateWithLifecycle()` turns the StateFlow into Compose state. `remember { mutableStateOf(…) }` is local UI state (e.g. `pendingDelete`), and it's lost on rotation, which is fine for a dialog.
- **Stateful vs stateless split:** `TransactionListScreen` (gets the ViewModel) wraps `TransactionListContent` (only parameters). The content can be previewed and tested without a database.
- **Side effects:** composables can run many times, so anything that should happen *once*, like navigating, goes in `LaunchedEffect(key)`.
- **Keys in lists:** `items(rows, key = { it.id })` lets Compose know row X is the same row after an insert, so only the new row is drawn.

### 4.5 Room and code generation
At build time, **KSP** (Kotlin Symbol Processing) reads your `@Entity`, `@Dao` and `@Database` annotations, **checks your SQL against your tables** (a typo in a query is a *build* error, not a crash), and generates real classes like `TransactionDao_Impl`. After building, look in `app/build/generated/ksp/debug/`: that's the "abstraction" made concrete.

### 4.6 What "Build" actually does
`settings.gradle.kts` (which modules) → each `build.gradle.kts` (plugins, dependencies) → download libraries → **KSP generates code** → the **Kotlin compiler** (built into AGP 9, plus the Compose plugin) → `.class` files → **D8** converts them to Android's `.dex` format → package the dex, resources and manifest into an **APK** → sign it with a debug key → install it.

---

## 5. Migrations (your Alembic question)

Yes, and we have **two databases, so two migration systems**:

| | Alembic (Python) | Room (phone) | Supabase (server) |
|---|---|---|---|
| Version marker | `alembic_version` table | `@Database(version = N)` + SQLite's `user_version` | `supabase_migrations` table |
| A migration is | a Python file with `upgrade()` | `Migration(1, 2) { db.execSQL("ALTER TABLE …") }` or `@AutoMigration` for simple changes | a SQL file in `supabase/migrations/<timestamp>_name.sql` |
| Create one | `alembic revision` | write it, bump `version` | `supabase migration new name` |
| Apply | `alembic upgrade head` | **automatically, when the app opens the DB** on the user's phone | `supabase db push` |
| Schema record | the migration files | `app/schemas/<version>.json`, generated at build, **commit it** | migration files |
| Testing | your own tests | `MigrationTestHelper` uses the JSON files to build v1, migrate it, and check it matches v2 | `supabase db reset` locally |

**The important difference:** a server database is migrated once, by you, while you're watching. A Room migration runs **on the phone, at app startup, without you watching**, against whatever data is there. If it's missing or wrong, Room crashes the app (or, if you set `fallbackToDestructiveMigration()`, **silently deletes all your data**). We'll never use that option.

You'll write the first real Room migration in phase 2 (`version = 2`: add `raw_events`), and the first Supabase migration in phase 4.

---

## 6. Alternatives and wrong answers

| Choice made | Alternative | Why not (or not yet) |
|---|---|---|
| State in a ViewModel | State in the Activity | ❌ Lost on every rotation. |
| `collectAsStateWithLifecycle` | `collectAsState` | It works, but keeps collecting while the app is in the background, which wastes battery. |
| `WhileSubscribed(5_000)` | `Eagerly` | Queries would run for as long as the ViewModel lives, even when nobody's looking. `WhileSubscribed(0)` restarts the queries on every rotation. |
| Amount as `Long` paise | `Double` rupees | ❌ `0.1 + 0.2 = 0.30000000000000004`. Money columns drift. |
| Deterministic IDs for seed data | Random UUIDs | ❌ Reinstall → new random IDs → after sync (phase 4) you'd have two "Food & Dining" categories. |
| Repository applies the sign | The screen negates the amount | ❌ The rule would be duplicated in every future entry point (SMS parsing, import…). Keep business rules in one place. |
| `saved` flag in state + `LaunchedEffect` | A one-off event channel (`Channel<Event>`) | **Both are reasonable**, and people disagree about it. Google's current guidance prefers state, because events can be lost if they're sent while no screen is listening. |
| `Choice(id, label)` for screens | Pass Room entities to the UI | It works, but then the UI depends on the database layer, and renaming a column would break screens. |
| Manual DI (`AppContainer`) | Hilt | Hilt generates this file for you. Learn the manual version first (architecture A3). |
| Feature folders (`transactions/list`) | Type folders (`viewmodels/`, `screens/`) | Type folders spread one feature across five directories. |

---

## 7. Experiments (do these in Android Studio)

1. **Rotate on the add screen** after typing an amount. It survives (ViewModel). Now enable *Developer options → Don't keep activities*, type an amount, press Home, then come back. **The amount is gone.** This time the Activity wasn't recreated for a rotation; it was really destroyed, and its ViewModels went with it. Navigation still brings you back to the add screen, because the back stack is saved in the Activity's *saved instance state* (a small Bundle the OS keeps for you). The real-world version is *process death* (`adb shell am kill dev.swayam.expensetracker` while the app is in the background). The fix, if we want one, is `SavedStateHandle`, which puts form fields into that Bundle. Whether a lost half-typed ₹20 matters is a product judgment, not a technical one.
2. **Database Inspector** (*View → Tool Windows → App Inspection*): open `transactions`, find your rows (negative amounts, UUIDv7 IDs that sort by time). Run `UPDATE transactions SET amount_paise = -999900` in the inspector and **watch the list update live**. That's the invalidation tracker from Trace B, step 7.
3. **Breakpoint in `SeedCallback.onCreate`**, then *Settings → Apps → Expense Tracker → Clear storage* and relaunch. It fires. Relaunch again: it doesn't. Why?
4. **Query on the main thread:** temporarily make `insert` a non-`suspend` function and call it directly from `save()`. Read the crash message.
5. **Read generated code:** open `TransactionDao_Impl` under `app/build/generated/ksp/`. Find where it registers the `transactions` table for invalidation.

## 8. What the first build taught us (2026-12-10)

The code compiled on the first real build. **Everything that broke was build configuration**, which is typical:

| Problem | Cause | Fix | Lesson |
|---|---|---|---|
| Wrong versions | I wrote library versions from memory (mid-2025). Studio 2026.2 ships Java 25, which the old Gradle can't run on. | Looked up current versions from the Maven repositories, so they came from the source rather than from memory | **AI knowledge has a cut-off date.** For versions, check the source of truth (Maven metadata, release notes), not the AI's memory or a blog post. |
| `kotlin-android` plugin rejected | **AGP 9 compiles Kotlin itself** ("built-in Kotlin"), so the separate plugin now conflicts with it | Removed it; kept the Compose compiler plugin | Read the official migration guide when a major version changes. |
| "requires compileSdk 37.1" | Compose 1.13 uses APIs from a **minor** Android release (37.1); Studio had only installed 37.0 | `compileSdk { version = release(37) { minorApiLevel = 2 } }`. AGP downloaded the platform itself. | `compileSdk` = APIs you may *call* (build time only). `targetSdk` = runtime behaviour you opt into. `minSdk` = oldest phone that can install the app. Three different knobs. |
| `Locale(…)` deprecated | Java deprecated the constructor | `Locale.forLanguageTag("en-IN")` | Fix warnings while there are few of them. |

**What was checked on the emulator:** the app launches cold in about 1.5 s; empty-amount validation works; "1,234.50" is parsed correctly; ₹20 + ₹1,234.50 expenses = ₹1,254.50 spent, with the ₹50,000 income excluded; delete is a soft delete (`deleted_at` set); a typed amount survives rotation. The raw database was also inspected: signed paise, UUIDv7 IDs (version digit `7`, sorted by time), Cash with its deterministic ID, `user_version = 1`.

**Building from the terminal** (Android Studio's Run button does the same thing):

```bash
cd android
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest   # JVM unit tests, no emulator needed
./gradlew :app:installDebug        # build and install on the running emulator or phone
```

`gradlew` is the **Gradle wrapper**: a small script, committed to git, that downloads the exact Gradle version named in `gradle/wrapper/gradle-wrapper.properties`. Everyone who builds the project gets the same Gradle version, so there's no "works on my machine".

## 9. Self-check

1. When an SMS arrives in phase 2 and the app is closed, which of today's classes run, and which don't?
2. Why is `AppContainer.database` declared `by lazy`?
3. What exactly makes the list update after a save, when nothing calls "refresh"?
4. Cold vs hot: is `dao.observeRecent()` cold or hot? Is `uiState`?
5. Why does `addManual` refuse a negative amount?
6. What would go wrong if `Ids.deterministic` were used for transaction IDs?
