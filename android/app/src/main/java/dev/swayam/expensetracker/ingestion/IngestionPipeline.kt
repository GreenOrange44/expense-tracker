package dev.swayam.expensetracker.ingestion

import androidx.room.withTransaction
import dev.swayam.expensetracker.core.Identity
import dev.swayam.expensetracker.core.Ids
import dev.swayam.expensetracker.core.Money
import dev.swayam.expensetracker.data.db.AppDatabase
import dev.swayam.expensetracker.data.db.BalanceSnapshotEntity
import dev.swayam.expensetracker.data.db.ParseStatus
import dev.swayam.expensetracker.data.db.RawEventEntity
import dev.swayam.expensetracker.data.db.RawSource
import dev.swayam.expensetracker.data.db.ReviewState
import dev.swayam.expensetracker.data.db.SnapshotSource
import dev.swayam.expensetracker.data.db.SyncState
import dev.swayam.expensetracker.data.db.TransactionEntity
import dev.swayam.expensetracker.data.db.TransactionKind
import dev.swayam.expensetracker.parser.MessageParser
import dev.swayam.expensetracker.parser.ParseResult
import dev.swayam.expensetracker.parser.ParsedTransaction
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Architecture §3: raw event → parse → find account → dedupe → link transfers → save.
 *
 * Three guarantees (architecture §3.1):
 *  1. The raw event is saved FIRST (capture), processed LATER (processPending).
 *  2. Processing the same event twice gives the same result (dedupe by ref / fingerprint).
 *  3. Arrival order doesn't matter (transfer linking works whichever half arrives first).
 */
class IngestionPipeline(
    private val db: AppDatabase,
    private val parsers: List<MessageParser>,
    private val clock: Clock,
) {
    private val rawEvents = db.rawEventDao()
    private val transactions = db.transactionDao()

    // ---------------------------------------------------------------- step 1: capture

    /**
     * Store an incoming message, fast, without parsing it. Called from SmsReceiver
     * (which has ~10 s) and from the inbox backfill.
     *
     * Returns false if the message was dropped: not from a bank (privacy: friends' SMS
     * never touch the database), or already stored (same fingerprint).
     */
    suspend fun capture(source: RawSource, origin: String, body: String, receivedAt: Instant): Boolean {
        if (parsers.none { it.canParse(origin, body) }) return false
        val now = clock.instant()
        val event = RawEventEntity(
            id = Ids.newId(now.toEpochMilli()),
            source = source,
            origin = origin,
            body = body,
            receivedAt = receivedAt,
            fingerprint = fingerprint(source, origin, body),
            parseStatus = ParseStatus.PENDING,
            parserVersion = null,
            parseError = null,
            transactionId = null,
            createdAt = now,
            updatedAt = now,
            syncState = SyncState.DIRTY,
        )
        return rawEvents.insert(event) != -1L
    }

    // ---------------------------------------------------------------- step 2: process

    /** Process everything waiting. Runs inside IngestionWorker, never on the main thread. */
    suspend fun processPending(): Int {
        var processed = 0
        while (true) {
            val batch = rawEvents.pending(limit = 50)
            if (batch.isEmpty()) return processed
            for (event in batch) {
                try {
                    process(event)
                } catch (e: Exception) {
                    // Never leave an event 'pending' after a crash, or this loop would spin forever.
                    mark(event, ParseStatus.FAILED, null, "Pipeline error: ${e::class.simpleName}: ${e.message}")
                }
                processed++
            }
        }
    }

    /** Re-parse after a fix: a new account added, or a parser updated. */
    suspend fun requeueFailed(): Int = rawEvents.requeueFailed()

    private suspend fun process(event: RawEventEntity) {
        val parser = parsers.firstOrNull { it.canParse(event.origin, event.body) }
            ?: return mark(event, ParseStatus.IGNORED, null, "No parser for this sender")

        when (val result = parser.parse(event.origin, event.body, event.receivedAt)) {
            is ParseResult.Ignored -> mark(event, ParseStatus.IGNORED, parser.version, result.reason)
            is ParseResult.Failed -> mark(event, ParseStatus.FAILED, parser.version, result.error)
            // One database transaction: either everything below is saved, or nothing is.
            is ParseResult.Parsed -> db.withTransaction { record(event, parser.version, result.transaction) }
        }
    }

    private suspend fun record(event: RawEventEntity, parserVersion: Int, parsed: ParsedTransaction) {
        // Same limit as manual entry. An absurd amount from an SMS (a parser bug, or a forged
        // business-sender SMS) would otherwise overflow SUM() and crash every launch (ISS-02).
        if (abs(parsed.amountPaise) > Money.MAX_PAISE) {
            return mark(event, ParseStatus.FAILED, parserVersion, "Amount is larger than the app accepts (₹100 crore)")
        }
        val account = db.accountDao().findByBankAndLast4(parsed.bank, parsed.accountLast4)
            ?: return mark(
                event, ParseStatus.FAILED, parserVersion,
                "No ${bankLabel(parsed.bank)} account ending ${parsed.accountLast4}. Add it in Accounts, then retry.",
            )

        // Dedupe (schema S4): the same bank reference in the same account is the same transaction.
        val existing = parsed.externalRef?.let { transactions.findByRef(account.id, it) }
        val transactionId = existing?.id ?: insertNew(account.id, parsed)

        parsed.availableBalancePaise?.let { balance ->
            val now = clock.instant()
            db.balanceSnapshotDao().insert(
                BalanceSnapshotEntity(
                    id = Ids.newId(now.toEpochMilli()), accountId = account.id, balancePaise = balance,
                    asOf = parsed.occurredAt, source = SnapshotSource.SMS, rawEventId = event.id,
                    createdAt = now, updatedAt = now, deletedAt = null, syncState = SyncState.DIRTY,
                )
            )
        }
        mark(event, ParseStatus.PARSED, parserVersion, null, transactionId)
    }

    private suspend fun insertNew(accountId: String, parsed: ParsedTransaction): String {
        val now = clock.instant()
        val toMyself = parsed.counterparty?.let { Identity.normalize(it) in selfValues() } == true
        val entity = TransactionEntity(
            id = Ids.newId(now.toEpochMilli()),
            accountId = accountId,
            amountPaise = parsed.amountPaise,
            occurredAt = parsed.occurredAt,
            kind = when {
                toMyself -> TransactionKind.TRANSFER
                parsed.amountPaise < 0 -> TransactionKind.EXPENSE
                else -> TransactionKind.INCOME
            },
            categoryId = null, // categorisation rules arrive in phase 3
            counterpartyRaw = parsed.counterparty,
            // A UPI ID isn't a readable name; leave merchant_name empty for those.
            merchantName = parsed.counterparty?.takeUnless { '@' in it },
            note = null,
            externalRef = parsed.externalRef,
            transferGroupId = null,
            reviewState = ReviewState.UNREVIEWED,
            possibleDuplicateOf = null,
            categorySource = null,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            syncState = SyncState.DIRTY,
        )
        transactions.insert(entity)
        linkTransfer(entity)
        return entity.id
    }

    // ---------------------------------------------------------------- transfers (product D5)

    /**
     * Find the other half of a transfer between two of my accounts and link them.
     *
     * Works whichever half arrives first (guarantee 3): each new transaction looks for a
     * partner that's already there. Matching rules, strongest first:
     *  - same bank reference in another of my accounts, opposite amount; or
     *  - opposite amount within ±30 min, where at least one side is already known to be
     *    "to/from me" (e.g. HDFC "Sent … To SWAYAM CHAURASIA"). We don't pair two
     *    unrelated payments just because the amounts match.
     */
    private suspend fun linkTransfer(transaction: TransactionEntity) {
        val window = Duration.ofMinutes(30)
        val candidates = transactions.transferCandidates(
            accountId = transaction.accountId,
            amountPaise = -transaction.amountPaise,
            fromMillis = transaction.occurredAt.minus(window).toEpochMilli(),
            toMillis = transaction.occurredAt.plus(window).toEpochMilli(),
        )
        val partner = candidates.firstOrNull { transaction.externalRef != null && it.externalRef == transaction.externalRef }
            ?: candidates
                .filter { transaction.kind == TransactionKind.TRANSFER || it.kind == TransactionKind.TRANSFER }
                .minByOrNull { abs(it.occurredAt.toEpochMilli() - transaction.occurredAt.toEpochMilli()) }
            ?: return

        val now = clock.millis()
        val groupId = Ids.newId(now)
        transactions.markTransfer(transaction.id, groupId, now)
        transactions.markTransfer(partner.id, groupId, now)
    }

    /**
     * After I add "my name" or "my UPI ID", earlier payments to that name are actually
     * transfers. Fix them and try to pair them.
     */
    suspend fun recheckSelfTransfers(): Int = db.withTransaction {
        val self = selfValues()
        var fixed = 0
        for (t in transactions.withCounterparty()) {
            if (Identity.normalize(t.counterpartyRaw!!) !in self) continue
            transactions.markTransfer(t.id, null, clock.millis())
            transactions.get(t.id)?.let { linkTransfer(it) }
            fixed++
        }
        fixed
    }

    // ---------------------------------------------------------------- helpers

    private suspend fun selfValues(): Set<String> = db.identifierDao().selfValues().map(Identity::normalize).toSet()

    private suspend fun mark(
        event: RawEventEntity, status: ParseStatus, parserVersion: Int?, error: String?, transactionId: String? = null,
    ) = rawEvents.markProcessed(event.id, status, parserVersion, error, transactionId, clock.millis())

    companion object {
        /**
         * Identifies "the same message". Deliberately NOT the timestamp: the SMS broadcast
         * and the inbox can report slightly different times for the same SMS, and then
         * backfill would store every message twice. Bank SMS bodies already contain a
         * reference, a balance or a time, so two different transactions practically
         * never have identical text.
         */
        fun fingerprint(source: RawSource, origin: String, body: String): String {
            val bytes = MessageDigest.getInstance("SHA-256")
                .digest("${source.dbValue}|${origin.uppercase()}|$body".toByteArray())
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun bankLabel(bank: String): String = when (bank) {
            "hdfc" -> "HDFC"
            "idfc" -> "IDFC FIRST"
            "union" -> "Union Bank"
            else -> bank
        }
    }
}
