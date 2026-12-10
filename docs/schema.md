# Expense Tracker — Database Schema

> Status: v0.1 (2026-12-10). It implements [product.md](product.md) and [architecture.md](architecture.md). Postgres (Supabase) is the reference version; Room on the phone mirrors it (§6). References like S3 point to decisions in §8; D2 points to product.md and A3 to architecture.md.

## 1. Why the schema deserves the most care

Code is easy to change. **Data isn't.** Once a year of transactions has been saved in some shape, every change to that shape needs a migration, and a bad one can corrupt your history. So the schema is where to slow down. Each table below says *why* it exists, not just what's in it.

## 2. Conventions (they apply to every table)

| Convention | Rule | Why |
|---|---|---|
| Primary key | `id uuid`, **generated on the phone** (UUIDv7) | Rows can be created offline without clashing with the server's IDs (§4.2 of architecture). UUIDv7 starts with a timestamp, so new rows sort by creation time and index well. |
| Owner | `user_id uuid not null default auth.uid()` | Row-level security (RLS) policies use it (§7). |
| Timestamps | `created_at`, `updated_at`, `deleted_at` (nullable), all `timestamptz` | `deleted_at` = soft delete, needed for sync. `timestamptz` stores an exact moment in UTC; the app converts to IST only for display. |
| Money | `bigint`, in **paise**, column names end in `_paise` | No float rounding errors. The suffix makes the unit obvious at every place the column is used. |
| Fixed value lists | `text` + a `CHECK` constraint, not Postgres `enum` | Postgres enum values are hard to remove or rename. Room stores text anyway. |
| Names | `snake_case`, plural table names | Matches Postgres conventions. |

The SQL below is grouped so it's easy to read. The real migration will create tables in dependency order: a table that is referenced has to exist first. For example, `transactions` comes before `raw_events`, and the `transactions` → `category_rules` reference is added afterwards with `alter table`.

## 3. Overview

```mermaid
erDiagram
    accounts ||--o{ account_identifiers : "known as"
    accounts ||--o{ transactions : "holds"
    accounts ||--o{ balance_snapshots : "observed balance"
    accounts ||--o{ holdings : "Dhan only"
    accounts ||--o{ trades : "Dhan only"
    accounts ||--o{ app_account_links : "default for app"
    categories ||--o{ transactions : "classifies"
    categories ||--o{ category_rules : "target of"
    raw_events }o--o| transactions : "became"
    raw_events |o--o| balance_snapshots : "reported"
    trades }o--|| transactions : "cash movement"
```

| Group | Tables | Written by |
|---|---|---|
| Setup | `accounts`, `account_identifiers`, `app_account_links`, `categories` | Phone (me) |
| Input | `raw_events` | Phone (SMS, notifications), server (Dhan) |
| Core | `transactions`, `balance_snapshots` | Phone, server for Dhan |
| Automation | `category_rules` | Phone |
| Investing | `trades`, `holdings` | Server only |
| Health | `integration_status` | Server only |

## 4. Tables

### 4.1 `accounts`: where money lives

```sql
create table accounts (
  id            uuid primary key,
  user_id       uuid not null default auth.uid() references auth.users,
  name          text not null,                         -- "HDFC Savings"
  type          text not null check (type in ('bank','cash','broker')),
  institution   text check (institution in ('hdfc','idfc','union','dhan')),
  is_archived   boolean not null default false,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  unique (user_id, name)
);
```

**There's no `balance` column, on purpose.** A stored balance is a second copy of information the transactions already contain, and the two copies would eventually disagree. The balance is *calculated* from snapshots and transactions (§5.2). In general: **don't store anything you can calculate** until calculating it is actually too slow.

### 4.2 `account_identifiers`: how to recognise an account in an SMS (D5)

```sql
create table account_identifiers (
  id          uuid primary key,
  user_id     uuid not null default auth.uid() references auth.users,
  account_id  uuid references accounts,  -- null = "me" in general, not one account (S9)
  kind        text not null check (kind in ('vpa','account_last4','holder_name')),
  value       text not null,             -- 'swayam@ybl', '1234', 'SWAYAM CHAURASIA'
  created_at  timestamptz not null default now(),
  updated_at  timestamptz not null default now(),
  deleted_at  timestamptz,
  unique (user_id, account_id, kind, value)
);
create index on account_identifiers (kind, value);
```

**One mechanism handles three jobs:**
- **Which account?** An HDFC SMS mentioning `*1234` matches the HDFC account whose `account_last4` is `1234`. The *bank* is already known from which parser accepted the message, so the sender ID doesn't need storing (an earlier draft had an `sms_sender` kind; the parsers made it redundant).
- **Self-transfer?** If a payment's counterparty matches one of my `vpa` or `holder_name` identifiers, it's a transfer, not spending.
- **Money sent to Dhan?** Store Dhan's collection UPI IDs as `vpa` identifiers *on the Dhan account*. Then "bank → Dhan" is just a self-transfer, with no special code for Dhan.

**Why `holder_name` exists (learned from real SMS):** HDFC's "Sent Rs.X … To NAME" messages print the payee's *name*, not their UPI ID. When I pay myself, the SMS says "To SWAYAM CHAURASIA". A table of my VPAs alone would never match it. Names are compared after normalising (collapse spaces, upper-case).

**These values are personal data, not secrets.** They're entered by hand on the Accounts screen and stored only in the app's private database (backups disabled). They're not in the code and not in git. A real secret, like an API key, would need the Android Keystore or a server instead (architecture §7).

When one well-chosen table removes three special cases, that's usually a sign the data model is right.

### 4.3 `app_account_links`: which account PhonePe pays from

```sql
create table app_account_links (
  id            uuid primary key,
  user_id       uuid not null default auth.uid() references auth.users,
  package_name  text not null,          -- 'com.phonepe.app'
  account_id    uuid not null references accounts,
  created_at    timestamptz not null default now(),
  updated_at    timestamptz not null default now(),
  deleted_at    timestamptz,
  unique (user_id, package_name)
);
```

This is for notification-only transactions (HDFC payments under ₹100; architecture §3.2). PhonePe's notification doesn't say which bank account paid, so this table supplies the default.

### 4.4 `categories`

```sql
create table categories (
  id          uuid primary key,
  user_id     uuid not null default auth.uid() references auth.users,
  name        text not null,
  icon        text,
  sort_order  int  not null default 0,
  is_archived boolean not null default false,
  created_at  timestamptz not null default now(),
  updated_at  timestamptz not null default now(),
  deleted_at  timestamptz,
  unique (user_id, name)
);
```

`is_archived` instead of deleting: old transactions still point to the category, so it has to keep existing. It just disappears from the category picker.

### 4.5 `raw_events`: everything exactly as it arrived

```sql
create table raw_events (
  id              uuid primary key,
  user_id         uuid not null default auth.uid() references auth.users,
  source          text not null check (source in ('sms','notification','dhan_postback','dhan_reconcile')),
  origin          text not null,        -- SMS sender 'VM-HDFCBK' / package 'com.phonepe.app' / 'dhan'
  body            text not null,        -- SMS text, notification title+text, or JSON
  received_at     timestamptz not null, -- when the device or server got it
  fingerprint     text not null,        -- sha256(source|ORIGIN|body). No time: see below
  -- processing state (the only columns ever updated):
  parse_status    text not null default 'pending'
                  check (parse_status in ('pending','parsed','failed','ignored')),
  parser_version  int,
  parse_error     text,
  transaction_id  uuid references transactions,  -- what this event became (null if ignored or failed)
  created_at      timestamptz not null default now(),
  updated_at      timestamptz not null default now(),
  unique (user_id, fingerprint)
);
create index on raw_events (parse_status) where parse_status in ('pending','failed');
```

- **The input columns never change. Only the processing columns do.** That's what makes "fix the parser, re-parse everything" possible.
- **The fingerprint has no timestamp, on purpose.** The receiver uses the timestamp inside the SMS (set by the carrier's message centre); backfill reads the inbox's `date` column (set when the phone stored it). Two clocks, so the same SMS can carry two different times, and a time in the hash would make it look like two messages. Two *different* bank SMS never share text, because each carries its own reference number or balance.
- `ignored` covers bank SMS that aren't transactions (AutoPay "scheduled" notices, low-balance fees). They're kept so you can see what was filtered out and why. **OTPs are never stored at all:** they're refused before the insert, because they're sensitive and useless to us.
- `parser_version`: after a parser fix, re-parse only the events handled by older versions.
- **Many events → one transaction:** an SMS and a notification for the same payment both point to the same `transaction_id`. That's how merging (architecture §3.2) is stored.
- **No `deleted_at`.** Raw events are never deleted.
- **The partial index** only covers pending and failed rows. Those are the only rows the worker searches for, and they're a tiny fraction of the table, so the index stays small and fast.

### 4.6 `transactions`: the core table

```sql
create table transactions (
  id                  uuid primary key,
  user_id             uuid not null default auth.uid() references auth.users,
  account_id          uuid not null references accounts,
  amount_paise        bigint not null check (amount_paise <> 0),   -- signed! see below
  occurred_at         timestamptz not null,
  kind                text not null check (kind in ('expense','income','transfer','trade','adjustment')),
  category_id         uuid references categories,
  counterparty_raw    text,      -- as the source gave it: 'q12345@ybl', 'SWIGGY8@ICICI'
  merchant_name       text,      -- readable name: 'Swiggy'
  note                text,
  external_ref        text,      -- UPI reference / bank ref number
  transfer_group_id   uuid,      -- both legs of a transfer share this
  review_state        text not null default 'unreviewed'
                      check (review_state in ('unreviewed','reviewed')),
  possible_duplicate_of uuid references transactions,
  category_source     text check (category_source in ('rule','user')),
  category_rule_id    uuid references category_rules,
  created_at          timestamptz not null default now(),
  updated_at          timestamptz not null default now(),
  deleted_at          timestamptz,
  unique (account_id, external_ref)          -- D5: per account, not global
);
create index on transactions (user_id, occurred_at desc);
create index on transactions (account_id, occurred_at);
create index on transactions (transfer_group_id) where transfer_group_id is not null;
create index on transactions (user_id) where review_state = 'unreviewed';
```

**Key design choices (S1–S4 in §8):**

- **Signed amounts (S1).** Negative = money left this account, positive = money came in. A balance is then just `sum(amount_paise)`, with no `CASE direction WHEN…` anywhere.
- **A transfer is two rows (S2).** ₹10,000 from HDFC to Dhan = `-1000000` on HDFC + `+1000000` on Dhan, sharing a `transfer_group_id`. Each account's balance comes out right on its own, and total net worth doesn't change. That's exactly what a transfer means.
- **Refunds are positive expenses (S3).** A ₹500 Swiggy refund = `kind='expense'`, `+50000`, category Food. "Food spending this month" automatically subtracts it, with no special refund logic.
- **`adjustment`** fixes balances that don't add up: "my cash is actually ₹X", or an unexplained gap (D4). It never counts as spending.
- **`unique (account_id, external_ref)` doesn't exclude deleted rows, on purpose.** If you delete a transaction and a later re-parse or backfill finds the same SMS again, the insert *fails* instead of quietly bringing back something you deleted. (Both Postgres and SQLite treat NULLs as distinct in unique indexes, so manual entries with no reference never conflict.)
- **The `review_state` index** only covers unreviewed rows, which is exactly what the review screen queries.
- **`counterparty_raw` vs `merchant_name`:** keep what the source said, and separately what you show. Same idea as raw events: never overwrite the original.

### 4.7 `balance_snapshots`: balances observed at a point in time (D4)

```sql
create table balance_snapshots (
  id             uuid primary key,
  user_id        uuid not null default auth.uid() references auth.users,
  account_id     uuid not null references accounts,
  balance_paise  bigint not null,
  as_of          timestamptz not null,
  source         text not null check (source in ('manual','sms','dhan')),
  raw_event_id   uuid references raw_events,
  created_at     timestamptz not null default now(),
  updated_at     timestamptz not null default now(),
  deleted_at     timestamptz,
  unique (account_id, as_of, source)
);
```

**One table serves two features:**
- **Setup (D4):** "my HDFC balance today is ₹X" = one `manual` snapshot. Past balances are calculated backward from it.
- **Checking:** every "Avl bal ₹Y" in an SMS becomes an `sms` snapshot. Between any two snapshots, `older + sum(transactions between them)` should equal `newer`. If it doesn't, the difference is the unexplained gap, and it tells you exactly which period has a missing transaction.

### 4.8 `category_rules`: categorization learned from my corrections

```sql
create table category_rules (
  id           uuid primary key,
  user_id      uuid not null default auth.uid() references auth.users,
  match_field  text not null check (match_field in ('counterparty_raw','merchant_name')),
  match_type   text not null check (match_type in ('exact','contains')),
  pattern      text not null,            -- stored lowercase
  category_id  uuid not null references categories,
  priority     int  not null default 0,  -- higher wins
  created_at   timestamptz not null default now(),
  updated_at   timestamptz not null default now(),
  deleted_at   timestamptz
);
```

The app evaluates the rules (in Kotlin), not the database. There'll be a few dozen of them, so loading them into memory and checking each one is simple and fast. `transactions.category_rule_id` records which rule fired, so the review screen can say *why* a payment landed in Food.

### 4.9 `trades` and `holdings`: Dhan (written by the server only)

```sql
create table trades (
  id               uuid primary key,
  user_id          uuid not null references auth.users,
  account_id       uuid not null references accounts,      -- the Dhan account
  broker_trade_id  text not null,                          -- the exchange's trade ID
  broker_order_id  text not null,
  symbol           text not null,
  isin             text not null,
  exchange         text not null,
  side             text not null check (side in ('buy','sell')),
  quantity         bigint not null check (quantity > 0),
  price_paise      bigint not null check (price_paise > 0),
  charges_paise    bigint not null default 0,
  executed_at      timestamptz not null,
  transaction_id   uuid not null references transactions,  -- cash movement on the Dhan account
  raw_event_id     uuid references raw_events,
  created_at       timestamptz not null default now(),
  updated_at       timestamptz not null default now(),
  unique (user_id, broker_trade_id)
);

create table holdings (
  id              uuid primary key,
  user_id         uuid not null references auth.users,
  account_id      uuid not null references accounts,
  isin            text not null,
  symbol          text not null,
  quantity        bigint not null,
  avg_cost_paise  bigint not null,
  as_of           timestamptz not null,
  updated_at      timestamptz not null default now(),
  unique (account_id, isin)
);
```

- **The unique key is `broker_trade_id`, not `order_id`.** One order for 100 shares can be filled as 60 + 40, which is two trades with the same order ID. A unique constraint on the order ID would reject the second fill. This is the same question as with UPI references: *can this legitimately appear twice?*
- **Each trade has a cash movement:** a buy = a negative `kind='trade'` transaction on the Dhan account (price × quantity + charges), a sell = a positive one. That keeps the Dhan cash balance correct automatically.
- **`holdings` is a copy of what Dhan reports, not something we calculate.** You held shares before this app existed (D4), so the trades table alone can't rebuild your holdings. Dhan's holdings API is the source of truth; the server refreshes this table after each trade and every night. Value at cost (D1) = `quantity × avg_cost_paise`.

### 4.10 `integration_status`

```sql
create table integration_status (
  user_id          uuid not null references auth.users,
  provider         text not null,          -- 'dhan'
  status           text not null check (status in ('ok','token_expired','error')),
  last_success_at  timestamptz,
  last_error       text,
  updated_at       timestamptz not null default now(),
  primary key (user_id, provider)
);
```

It drives the "Dhan token expired" banner (architecture §5).

## 5. Queries the schema has to support

Test a schema against the real questions the app will ask, not just the data it stores.

### 5.1 "Where did my money go?" (product question 1)

```sql
select c.name, -sum(t.amount_paise) as spent_paise
from transactions t
left join categories c on c.id = t.category_id
where t.kind = 'expense'
  and t.deleted_at is null
  and t.occurred_at >= '2026-12-01T00:00+05:30'
  and t.occurred_at <  '2027-01-01T00:00+05:30'
group by c.name
order by spent_paise desc;
```

Transfers, trades and adjustments are excluded just by `kind = 'expense'`, and refunds are subtracted automatically (S3). Notice that month boundaries use the **IST** offset. A payment at 1 a.m. IST on the 1st is still the 31st in UTC, and filtering by UTC month would put it in the wrong month.

### 5.2 "What am I worth?" (product question 2)

The balance of one account at time T, starting from its latest snapshot at or before T:

```sql
-- balance(T) = snapshot.balance + sum(transactions after the snapshot, up to T)
select s.balance_paise + coalesce(sum(t.amount_paise), 0)
from (select * from balance_snapshots
      where account_id = :acc and as_of <= :T and deleted_at is null
      order by as_of desc limit 1) s
left join transactions t
  on t.account_id = :acc and t.deleted_at is null
 and t.occurred_at > s.as_of and t.occurred_at <= :T
group by s.balance_paise;
```

(Going *backward* from a later snapshot is the same calculation with the sign flipped.) Net worth = the sum over all accounts + Dhan holdings at cost. In v1 it's calculated when needed. For a year of personal data that takes milliseconds.

## 6. Room (on the phone)

Room uses the same tables and column names, with types mapped:

| Postgres | Room / SQLite | Kotlin |
|---|---|---|
| `uuid` | `TEXT` | `String` (wrapped in a value class `TxnId` etc. for type safety) |
| `timestamptz` | `INTEGER` (epoch milliseconds, UTC) | `Instant` via a TypeConverter |
| `bigint` | `INTEGER` (64-bit) | `Long` |
| `boolean` | `INTEGER` 0/1 | `Boolean` |
| `text` + check | `TEXT` | Kotlin `enum class` via a TypeConverter |

**Columns only on the phone:** `sync_state` (`dirty` / `synced`) on every table the phone writes, plus a small `sync_cursors` table (`table_name`, `last_pulled_at`).

**Columns only on the server:** `user_id` (it's always me on the phone; the server fills it in with `default auth.uid()`).

**Limitations to know about:** Room enforces foreign keys only if you declare them, and SQLite doesn't support `CHECK` constraints through Room annotations. Kotlin enums give us the same safety at compile time instead. The partial indexes are written as raw SQL in a Room migration callback.

## 7. Server-side rules (Postgres)

```sql
-- every table:
alter table transactions enable row level security;
create policy "own rows" on transactions
  for all using (user_id = auth.uid()) with check (user_id = auth.uid());

-- every table with updated_at:
create trigger set_updated_at before update on transactions
  for each row execute function moddatetime(updated_at);
```

**`updated_at` is always set by the server, never the phone (S5).** The phone's clock can be wrong (manually changed, or just drifted). Sync pulls "rows updated since my last pull", and if timestamps came from different clocks, rows would be skipped. **When comparing timestamps, they should come from one clock.**

The phone talks to Postgres directly through supabase-kt, so there's no custom backend. RLS is what makes that safe.

## 8. Schema decisions

| # | Decision | Why | Cost |
|---|---|---|---|
| S1 | Signed `amount_paise` | Balances are plain sums | You have to remember that negative = money out |
| S2 | Transfers = two rows linked by `transfer_group_id` | Each account's balance is correct on its own | Two rows to keep consistent: create and delete them together |
| S3 | Refunds = positive expenses | Category totals net out refunds automatically | A big refund can make a category's total negative for a month |
| S4 | Unique `(account_id, external_ref)` including deleted rows | Deleted transactions can't come back via re-parse | Restoring a deleted transaction means un-deleting the row, not creating a new one |
| S5 | `updated_at` set by a server trigger | One clock for the sync cursor | The phone's sense of "last edit wins" is really "last push wins" |
| S6 | Manual entries don't create `raw_events` | There's nothing to re-parse | Manual transactions have no source record; `note` and `created_at` are enough |
| S7 | `holdings` copied from Dhan, not calculated from trades | Shares held before the app existed would otherwise be missing | We depend on Dhan's average-cost method |
| S8 | No stored balances or net worth | One source of truth; nothing can drift | Calculated on every view; add a cache only if it's actually slow |
| S9 | `account_identifiers.account_id` nullable; kinds `vpa`, `account_last4`, `holder_name` | "This name is me" doesn't belong to one account; real HDFC SMS show names, not VPAs | Postgres treats NULLs as distinct in a unique key, so two identical "me" rows *could* both exist; the app checks before inserting (`SetupRepository.addSelfIdentifier`); on Postgres 15+ `nulls not distinct` could enforce it in the database too |
