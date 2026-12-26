package org.mohtech.app.data.storage

import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.mohtech.app.data.accounting.Money
import org.mohtech.app.data.model.BankSmsProof
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.ExpenseSplit
import org.mohtech.app.data.model.Payer
import org.mohtech.app.data.model.ProofType
import org.mohtech.app.db.Expenses
import org.mohtech.app.db.RaqeemDatabase

/**
 * Cross-platform SQLDelight-backed implementation of [PlatformExpenseStorage].
 * Encrypts sensitive fields via [FieldCipher], stores normalized ledger allocations/settlements
 * inside SQL transactions, and idempotently migrates legacy JSON data before any read or write.
 */
class SqlDelightExpenseStorage(
    private val database: RaqeemDatabase,
    private val cipher: FieldCipher = NoOpFieldCipher,
    legacyJsonSource: LegacyJsonSource? = null,
    private val ioDispatcher: CoroutineDispatcher? = null,
    private val nowMillisProvider: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) : PlatformExpenseStorage {

    private val queries = database.raqeemDatabaseQueries
    private val migrator = LegacyJsonMigrator(legacyJsonSource)
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
    }

    override suspend fun saveExpense(item: ExpenseItem) {
        withStorageLock {
            database.transaction {
                val nextOrder = queries.maxSortOrder().executeAsOne() + 1L
                upsertExpenseTreeLocked(item, nextOrder)
            }
        }
    }

    override suspend fun saveAll(items: List<ExpenseItem>) {
        withStorageLock {
            val uniqueItems = items.distinctBy { it.id }
            if (uniqueItems.isEmpty()) return@withStorageLock
            database.transaction {
                insertOrderedBatchLocked(uniqueItems)
            }
        }
    }

    override suspend fun getAllExpenses(): List<ExpenseItem> {
        return withStorageLock {
            queries.selectAllExpenses()
                .executeAsList()
                .map(::decodeExpenseRow)
                .distinctBy { it.id }
        }
    }

    override suspend fun deleteExpense(id: String) {
        withStorageLock {
            database.transaction {
                queries.deleteExpenseById(id)
            }
        }
    }

    override suspend fun clearAll() {
        withStorageLock {
            database.transaction {
                queries.deleteAllExpenses()
            }
        }
    }

    suspend fun getActiveExpenses(): List<ExpenseItem> {
        return withStorageLock {
            queries.selectActiveExpenses()
                .executeAsList()
                .map(::decodeExpenseRow)
                .distinctBy { it.id }
        }
    }

    suspend fun getExpenseById(id: String): ExpenseItem? {
        return withStorageLock {
            queries.selectExpenseById(id)
                .executeAsOneOrNull()
                ?.let(::decodeExpenseRow)
        }
    }

    suspend fun getActiveExpensesByCategory(category: ExpenseCategory): List<ExpenseItem> {
        return withStorageLock {
            queries.selectActiveExpensesByCategory(category.name)
                .executeAsList()
                .map(::decodeExpenseRow)
                .distinctBy { it.id }
        }
    }

    suspend fun getActiveExpensesSince(sinceTimestamp: Long): List<ExpenseItem> {
        return withStorageLock {
            queries.selectActiveExpensesSince(sinceTimestamp)
                .executeAsList()
                .map(::decodeExpenseRow)
                .distinctBy { it.id }
        }
    }

    suspend fun sumActiveEffectiveMinorSince(sinceTimestamp: Long, currency: String = ""): Long {
        return withStorageLock {
            queries.sumActiveEffectiveMinorSince(sinceTimestamp, currency).executeAsOne()
        }
    }

    suspend fun sumOpenReceivablesMinorByCurrency(currency: String): Long {
        return withStorageLock {
            queries.sumOpenReceivablesMinorByCurrency(currency).executeAsOne()
        }
    }

    suspend fun softDeleteExpense(id: String, deletedAt: Long = nowMillisProvider()) {
        withStorageLock {
            database.transaction {
                queries.softDeleteExpenseById(deletedAt = deletedAt, id = id)
            }
        }
    }

    suspend fun voidSettlement(settlementId: String, voidedAt: Long = nowMillisProvider()) {
        withStorageLock {
            database.transaction {
                queries.voidSettlementById(voidedAt = voidedAt, id = settlementId)
                val allRows = queries.selectAllExpenses().executeAsList()
                for (row in allRows) {
                    val splitRaw = row.split_json ?: continue
                    val decodedSplit = json.decodeFromString<ExpenseSplit>(cipher.decrypt(splitRaw))
                    val containsTarget = decodedSplit.allocations.any { alloc ->
                        alloc.settlements.any { it.id == settlementId }
                    }
                    if (containsTarget) {
                        val updatedAllocations = decodedSplit.allocations.map { alloc ->
                            alloc.copy(
                                settlements = alloc.settlements.map { s ->
                                    if (s.id == settlementId) s.copy(voidedAt = voidedAt) else s
                                }
                            )
                        }
                        val updatedSplit = decodedSplit.copy(allocations = updatedAllocations)
                        val encryptedSplit = cipher.encrypt(json.encodeToString(updatedSplit))
                        queries.updateExpenseSplitJson(
                            split_json = encryptedSplit,
                            id = row.id
                        )
                    }
                }
            }
        }
    }

    fun getDatabase(): RaqeemDatabase = database

    private suspend fun <T> withStorageLock(block: () -> T): T {
        val dispatcher = ioDispatcher
        return if (dispatcher != null) {
            withContext(dispatcher) {
                mutex.withLock {
                    ensureMigratedLocked()
                    block()
                }
            }
        } else {
            mutex.withLock {
                ensureMigratedLocked()
                block()
            }
        }
    }

    private fun ensureMigratedLocked() {
        migrator.ensureMigrated(
            database = database,
            nowMillis = nowMillisProvider()
        ) { legacyItems ->
            insertOrderedBatchLocked(legacyItems)
        }
    }

    private fun insertOrderedBatchLocked(uniqueItems: List<ExpenseItem>) {
        if (uniqueItems.isEmpty()) return
        val baseOrder = queries.maxSortOrder().executeAsOne()
        uniqueItems.forEachIndexed { index, item ->
            val sortOrder = baseOrder + (uniqueItems.size - index).toLong()
            upsertExpenseTreeLocked(item, sortOrder)
        }
    }

    private fun upsertExpenseTreeLocked(item: ExpenseItem, sortOrder: Long) {
        val calcCurrency = item.currency.ifBlank { "₪" }
        val amountMinor = Money.doubleToMinor(item.amount, calcCurrency)
        val myShareMinor = item.myShare?.let { Money.doubleToMinor(it, calcCurrency) }
        val effectiveAmountMinor = Money.doubleToMinor(item.effectiveAmount, calcCurrency)

        val encryptedTitle = cipher.encrypt(item.title)
        val encryptedPayerName = cipher.encrypt(item.payer.name)
        val encryptedRawText = cipher.encrypt(item.rawSpokenText)
        val encryptedSplitJson = item.split?.let { cipher.encrypt(json.encodeToString(it)) }
        val encryptedProofJson = item.proofDetails?.let { cipher.encrypt(json.encodeToString(it)) }
        val encryptedReceiptPath = item.receiptPhotoPath?.let { cipher.encrypt(it) }

        queries.upsertExpense(
            id = item.id,
            title = encryptedTitle,
            amount = item.amount,
            amount_minor = amountMinor,
            currency = item.currency,
            category = item.category.name,
            timestamp = item.timestamp,
            payer_id = item.payer.id,
            payer_name = encryptedPayerName,
            payer_is_current_user = if (item.payer.isCurrentUser) 1L else 0L,
            split_json = encryptedSplitJson,
            proof_type = item.proofType.name,
            proof_json = encryptedProofJson,
            raw_spoken_text = encryptedRawText,
            my_share = item.myShare,
            my_share_minor = myShareMinor,
            effective_amount_minor = effectiveAmountMinor,
            receipt_photo_path = encryptedReceiptPath,
            ref_no = item.refNo,
            deleted_at = item.deletedAt,
            record_type = item.recordType.name,
            split_group_id = item.splitGroupId,
            sort_order = sortOrder
        )

        queries.deleteAllocationsForExpense(item.id)
        val split = item.split ?: return

        if (item.payer.isCurrentUser) {
            if (split.allocations.isNotEmpty()) {
                for (alloc in split.allocations) {
                    val allocId = alloc.id.ifBlank {
                        "alloc_${item.id}_${alloc.party.id.ifBlank { alloc.party.name }}"
                    }
                    queries.upsertAllocation(
                        id = allocId,
                        expense_id = item.id,
                        party_id = alloc.party.id,
                        party_name = cipher.encrypt(alloc.party.name),
                        is_owed_to_me = 1L,
                        amount = alloc.amount,
                        amount_minor = Money.doubleToMinor(alloc.amount, calcCurrency),
                        currency = item.currency,
                        ref_no = alloc.refNo,
                        note = cipher.encrypt(alloc.note)
                    )
                    for (settlement in alloc.settlements) {
                        val settlementId = settlement.id.ifBlank {
                            "settle_${item.id}_${allocId}_${settlement.recordedAt}"
                        }
                        queries.upsertSettlement(
                            id = settlementId,
                            allocation_id = allocId,
                            expense_id = item.id,
                            ref_no = settlement.refNo,
                            amount = settlement.amount,
                            amount_minor = Money.doubleToMinor(settlement.amount, calcCurrency),
                            settled_at = settlement.settledAt,
                            recorded_at = settlement.recordedAt,
                            note = cipher.encrypt(settlement.note),
                            voided_at = settlement.voidedAt
                        )
                    }
                }
            } else {
                val others = split.participants.filterNot { it.isCurrentUser }
                for (party in others) {
                    val allocId = "alloc_${item.id}_${party.id.ifBlank { party.name }}"
                    queries.upsertAllocation(
                        id = allocId,
                        expense_id = item.id,
                        party_id = party.id,
                        party_name = cipher.encrypt(party.name),
                        is_owed_to_me = 1L,
                        amount = split.amountPerPerson,
                        amount_minor = Money.doubleToMinor(split.amountPerPerson, calcCurrency),
                        currency = item.currency,
                        ref_no = 0L,
                        note = cipher.encrypt(split.note)
                    )
                }
            }
        } else {
            val matchedAlloc = split.allocations.firstOrNull {
                it.party.isCurrentUser || it.party.id == "self"
            }
            val payableAmount = matchedAlloc?.amount ?: (item.myShare ?: split.amountPerPerson)
            val allocId = matchedAlloc?.id?.takeIf { it.isNotBlank() } ?: "alloc_payable_${item.id}"
            queries.upsertAllocation(
                id = allocId,
                expense_id = item.id,
                party_id = item.payer.id,
                party_name = cipher.encrypt(item.payer.name),
                is_owed_to_me = 0L,
                amount = payableAmount,
                amount_minor = Money.doubleToMinor(payableAmount, calcCurrency),
                currency = item.currency,
                ref_no = matchedAlloc?.refNo ?: 0L,
                note = cipher.encrypt(matchedAlloc?.note ?: split.note)
            )
            matchedAlloc?.settlements?.forEach { settlement ->
                val settlementId = settlement.id.ifBlank {
                    "settle_${item.id}_${allocId}_${settlement.recordedAt}"
                }
                queries.upsertSettlement(
                    id = settlementId,
                    allocation_id = allocId,
                    expense_id = item.id,
                    ref_no = settlement.refNo,
                    amount = settlement.amount,
                    amount_minor = Money.doubleToMinor(settlement.amount, calcCurrency),
                    settled_at = settlement.settledAt,
                    recorded_at = settlement.recordedAt,
                    note = cipher.encrypt(settlement.note),
                    voided_at = settlement.voidedAt
                )
            }
        }
    }

    private fun decodeExpenseRow(row: Expenses): ExpenseItem {
        val category = runCatching { ExpenseCategory.valueOf(row.category) }
            .getOrDefault(ExpenseCategory.GENERAL)
        val proofType = runCatching { ProofType.valueOf(row.proof_type) }
            .getOrDefault(ProofType.NONE)
        val recordType = runCatching { ExpenseRecordType.valueOf(row.record_type) }
            .getOrDefault(ExpenseRecordType.PERSONAL)

        val title = cipher.decrypt(row.title)
        val payerName = cipher.decrypt(row.payer_name)
        val rawSpokenText = cipher.decrypt(row.raw_spoken_text)
        val split = row.split_json?.let { encrypted ->
            json.decodeFromString<ExpenseSplit>(cipher.decrypt(encrypted))
        }
        val proofDetails = row.proof_json?.let { encrypted ->
            json.decodeFromString<BankSmsProof>(cipher.decrypt(encrypted))
        }
        val receiptPhotoPath = row.receipt_photo_path?.let { cipher.decrypt(it) }

        return ExpenseItem(
            id = row.id,
            title = title,
            amount = row.amount,
            currency = row.currency,
            category = category,
            timestamp = row.timestamp,
            payer = Payer(
                id = row.payer_id,
                name = payerName,
                isCurrentUser = row.payer_is_current_user != 0L
            ),
            split = split,
            proofType = proofType,
            proofDetails = proofDetails,
            rawSpokenText = rawSpokenText,
            myShare = row.my_share,
            receiptPhotoPath = receiptPhotoPath,
            refNo = row.ref_no,
            deletedAt = row.deleted_at,
            recordType = recordType,
            splitGroupId = row.split_group_id
        )
    }
}
