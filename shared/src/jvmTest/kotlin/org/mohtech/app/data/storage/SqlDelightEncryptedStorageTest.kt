package org.mohtech.app.data.storage

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.mohtech.app.data.model.Allocation
import org.mohtech.app.data.model.BankSmsProof
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.data.model.ExpenseRecordType
import org.mohtech.app.data.model.ExpenseSplit
import org.mohtech.app.data.model.Payer
import org.mohtech.app.data.model.ProofType
import org.mohtech.app.data.model.Settlement
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SqlDelightEncryptedStorageTest {

    private lateinit var tempDir: File
    private val openedStorages = mutableListOf<JvmPlatformExpenseStorage>()

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("raqeem_sqldelight_test_").toFile()
        openedStorages.clear()
    }

    @AfterTest
    fun tearDown() {
        for (storage in openedStorages) {
            runCatching { storage.close() }
        }
        openedStorages.clear()
        tempDir.deleteRecursively()
    }

    private fun openStorage(dir: File = tempDir): JvmPlatformExpenseStorage {
        return JvmPlatformExpenseStorage(baseDir = dir).also { openedStorages.add(it) }
    }

    private fun sampleItem(
        id: String,
        title: String = "قهوة الصباح",
        amount: Double = 25.0,
        currency: String = "₪",
        category: ExpenseCategory = ExpenseCategory.DINING,
        timestamp: Long = 1_731_168_000_000L,
        payer: Payer = Payer("self", "أنا", isCurrentUser = true),
        split: ExpenseSplit? = null,
        myShare: Double? = null,
        recordType: ExpenseRecordType = ExpenseRecordType.PERSONAL,
        deletedAt: Long? = null
    ): ExpenseItem = ExpenseItem(
        id = id,
        title = title,
        amount = amount,
        currency = currency,
        category = category,
        timestamp = timestamp,
        payer = payer,
        split = split,
        rawSpokenText = "$title ب $amount $currency",
        myShare = myShare,
        recordType = recordType,
        deletedAt = deletedAt
    )

    // =========================================================================
    // 1. SQLDelight CRUD, Deduplication & Ordering
    // =========================================================================

    @Test
    fun testCrudDeduplicationAndNewestFirstOrdering() = runTest {
        val storage = openStorage()

        val first = sampleItem(id = "exp_1", title = "بنزين", amount = 50.0, category = ExpenseCategory.TRANSPORT, timestamp = 1000L)
        val second = sampleItem(id = "exp_2", title = "سوبرماركت", amount = 120.0, category = ExpenseCategory.GROCERIES, timestamp = 2000L)
        storage.saveExpense(first)
        storage.saveExpense(second)

        val initial = storage.getAllExpenses()
        assertEquals(2, initial.size)
        assertEquals(listOf("exp_2", "exp_1"), initial.map { it.id }, "Newest-first sort_order DESC ordering must apply")

        // Deduplication on upsert with same id moves/updates cleanly without duplicate rows
        val updatedFirst = first.copy(title = "بنزين محدث", amount = 65.0)
        storage.saveExpense(updatedFirst)

        val afterUpsert = storage.getAllExpenses()
        assertEquals(2, afterUpsert.size, "Upserting an existing ID must not create duplicate rows")
        assertEquals("exp_1", afterUpsert.first().id, "Re-saved item gets higher sort_order and appears first")
        assertEquals("بنزين محدث", afterUpsert.first().title)
        assertEquals(65.0, afterUpsert.first().amount)

        // Batch saveAll preserves order and deduplicates repeated IDs in batch
        storage.clearAll()
        assertTrue(storage.getAllExpenses().isEmpty())

        val b1 = sampleItem(id = "batch_1", timestamp = 5000L)
        val b2 = sampleItem(id = "batch_2", timestamp = 4000L)
        val b1Dup = sampleItem(id = "batch_1", title = "مكرر", timestamp = 5000L)
        storage.saveAll(listOf(b1, b2, b1Dup))

        val afterBatch = storage.getAllExpenses()
        assertEquals(2, afterBatch.size)
        assertEquals(listOf("batch_1", "batch_2"), afterBatch.map { it.id })

        // Delete single item
        storage.deleteExpense("batch_1")
        val afterDelete = storage.getAllExpenses()
        assertEquals(listOf("batch_2"), afterDelete.map { it.id })

        // Clear all
        storage.clearAll()
        assertEquals(0, storage.getAllExpenses().size)
    }

    // =========================================================================
    // 2. Schema Queries, Accounting Sums & Foreign Key Cascades
    // =========================================================================

    @Test
    fun testSchemaQueriesAndEffectiveMinorSums() = runTest {
        val storage = openStorage()

        val activeDining = sampleItem(
            id = "e_dining",
            amount = 40.50,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = 10_000L
        )
        val activeTransportOlder = sampleItem(
            id = "e_transport_old",
            amount = 30.00,
            currency = "₪",
            category = ExpenseCategory.TRANSPORT,
            timestamp = 5_000L
        )
        val activeReceivable = sampleItem(
            id = "e_receivable",
            amount = 200.00,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = 12_000L,
            myShare = 0.0,
            recordType = ExpenseRecordType.RECEIVABLE
        )
        val activeSharedWithMyShare = sampleItem(
            id = "e_shared_personal",
            amount = 100.00,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = 15_000L,
            myShare = 25.25,
            recordType = ExpenseRecordType.PERSONAL
        )
        val softDeletedDining = sampleItem(
            id = "e_deleted",
            amount = 999.00,
            currency = "₪",
            category = ExpenseCategory.DINING,
            timestamp = 20_000L,
            deletedAt = 21_000L
        )
        val activeUsd = sampleItem(
            id = "e_usd",
            amount = 10.00,
            currency = "$",
            category = ExpenseCategory.DINING,
            timestamp = 18_000L
        )

        storage.saveAll(
            listOf(
                activeDining,
                activeTransportOlder,
                activeReceivable,
                activeSharedWithMyShare,
                softDeletedDining,
                activeUsd
            )
        )

        assertEquals(6, storage.getAllExpenses().size)
        val active = storage.getActiveExpenses()
        assertEquals(5, active.size)
        assertFalse(active.any { it.id == "e_deleted" })

        val fetchedById = storage.getExpenseById("e_shared_personal")
        assertNotNull(fetchedById)
        assertEquals(25.25, fetchedById.myShare)
        assertNull(storage.getExpenseById("non_existent_id"))

        val diningOnly = storage.getActiveExpensesByCategory(ExpenseCategory.DINING)
        assertEquals(
            setOf("e_dining", "e_receivable", "e_shared_personal", "e_usd"),
            diningOnly.map { it.id }.toSet()
        )

        val since10k = storage.getActiveExpensesSince(10_000L)
        assertEquals(
            setOf("e_dining", "e_receivable", "e_shared_personal", "e_usd"),
            since10k.map { it.id }.toSet()
        )

        // sumActiveEffectiveMinorSince excludes RECEIVABLE and soft-deleted items:
        // e_dining (40.50 -> 4050) + e_shared_personal (myShare 25.25 -> 2525) = 6575
        val ilsSumSince10k = storage.sumActiveEffectiveMinorSince(sinceTimestamp = 10_000L, currency = "₪")
        assertEquals(6575L, ilsSumSince10k)

        val usdSumSince10k = storage.sumActiveEffectiveMinorSince(sinceTimestamp = 10_000L, currency = "$")
        assertEquals(1000L, usdSumSince10k)

        // Soft delete an active item and verify queries update immediately
        storage.softDeleteExpense("e_dining", deletedAt = 30_000L)
        assertEquals(4, storage.getActiveExpenses().size)
        assertEquals(2525L, storage.sumActiveEffectiveMinorSince(sinceTimestamp = 10_000L, currency = "₪"))
    }

    @Test
    fun testOpenReceivablesMinorSumWithPartialVoidedAndSoftDeletedExclusion() = runTest {
        val storage = openStorage()
        val self = Payer("self", "أنا", isCurrentUser = true)
        val ahmad = Payer("u_ahmad", "أحمد", isCurrentUser = false)
        val sara = Payer("u_sara", "سارة", isCurrentUser = false)
        val khaled = Payer("u_khaled", "خالد", isCurrentUser = false)

        // 1. Open receivable 100.00 ₪ with partial settlement 35.00 ₪ + voided settlement 20.00 ₪ -> remaining 65.00 ₪ (6500 minor)
        val partialSettlement = Settlement(
            id = "settle_valid_1",
            amount = 35.0,
            settledAt = 2000L,
            recordedAt = 2001L,
            note = "دفعة جزئية سرية",
            voidedAt = null
        )
        val toBeVoidedSettlement = Settlement(
            id = "settle_to_void_2",
            amount = 20.0,
            settledAt = 3000L,
            recordedAt = 3001L,
            note = "دفعة ملغاة لاحقا",
            voidedAt = null
        )
        val rec1 = sampleItem(
            id = "rec_1",
            title = "عشاء مشترك",
            amount = 100.0,
            currency = "₪",
            recordType = ExpenseRecordType.RECEIVABLE,
            myShare = 0.0,
            payer = self,
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = self,
                participants = listOf(self, ahmad),
                amountPerPerson = 50.0,
                allocations = listOf(
                    Allocation(
                        id = "alloc_ahmad",
                        party = ahmad,
                        amount = 100.0,
                        note = "نصيب أحمد السري",
                        settlements = listOf(partialSettlement, toBeVoidedSettlement)
                    )
                )
            )
        )

        // 2. Soft-deleted receivable 500.00 ₪ must be excluded
        val deletedRec = sampleItem(
            id = "rec_deleted",
            title = "فاتورة محذوفة",
            amount = 500.0,
            currency = "₪",
            recordType = ExpenseRecordType.RECEIVABLE,
            myShare = 0.0,
            payer = self,
            deletedAt = 9999L,
            split = ExpenseSplit(
                totalAmount = 500.0,
                payer = self,
                participants = listOf(self, sara),
                amountPerPerson = 250.0,
                allocations = listOf(
                    Allocation(id = "alloc_sara", party = sara, amount = 500.0)
                )
            )
        )

        // 3. Payable (external payer, is_owed_to_me = 0) must NOT count in receivables sum
        val payable = sampleItem(
            id = "pay_1",
            title = "غداء على حساب خالد",
            amount = 80.0,
            currency = "₪",
            recordType = ExpenseRecordType.PAYABLE,
            myShare = 80.0,
            payer = khaled,
            split = ExpenseSplit(
                totalAmount = 80.0,
                payer = khaled,
                participants = listOf(self, khaled),
                amountPerPerson = 40.0,
                allocations = listOf(
                    Allocation(id = "alloc_self_payable", party = self, amount = 80.0)
                )
            )
        )

        storage.saveAll(listOf(rec1, deletedRec, payable))

        // Before voiding settle_to_void_2: 100 - (35 + 20) = 45.00 ₪ (4500 minor)
        assertEquals(4500L, storage.sumOpenReceivablesMinorByCurrency("₪"))

        // Void settle_to_void_2 -> remaining jumps back to 100 - 35 = 65.00 ₪ (6500 minor)
        storage.voidSettlement("settle_to_void_2", voidedAt = 4000L)
        assertEquals(6500L, storage.sumOpenReceivablesMinorByCurrency("₪"))

        // Verify voidSettlement updated both ledger_settlements row and encrypted split_json
        val reloaded = storage.getExpenseById("rec_1")
        assertNotNull(reloaded)
        val reloadedVoided = reloaded.split?.allocations?.first()?.settlements?.find { it.id == "settle_to_void_2" }
        assertEquals(4000L, reloadedVoided?.voidedAt)
    }

    @Test
    fun testForeignKeysEnabledAndDeleteExpenseCascadesAllocationsAndSettlements() = runTest {
        val storage = openStorage()
        val self = Payer("self", "أنا", isCurrentUser = true)
        val omar = Payer("u_omar", "عمر", isCurrentUser = false)

        val item = sampleItem(
            id = "exp_cascade",
            title = "تذكرة سفر",
            amount = 300.0,
            currency = "₪",
            recordType = ExpenseRecordType.RECEIVABLE,
            myShare = 0.0,
            payer = self,
            split = ExpenseSplit(
                totalAmount = 300.0,
                payer = self,
                participants = listOf(self, omar),
                amountPerPerson = 150.0,
                allocations = listOf(
                    Allocation(
                        id = "alloc_cascade",
                        party = omar,
                        amount = 300.0,
                        settlements = listOf(
                            Settlement(
                                id = "settle_cascade",
                                amount = 100.0,
                                settledAt = 1000L,
                                recordedAt = 1001L
                            )
                        )
                    )
                )
            )
        )
        storage.saveExpense(item)

        val queries = storage.getDatabase().raqeemDatabaseQueries
        assertEquals(1, queries.selectAllocationsForExpense("exp_cascade").executeAsList().size)
        assertEquals(1, queries.selectSettlementsForAllocation("alloc_cascade").executeAsList().size)

        // Delete parent expense -> ON DELETE CASCADE must remove child allocations & settlements
        storage.deleteExpense("exp_cascade")

        assertNull(storage.getExpenseById("exp_cascade"))
        assertEquals(0, queries.selectAllocationsForExpense("exp_cascade").executeAsList().size)
        assertEquals(0, queries.selectSettlementsForAllocation("alloc_cascade").executeAsList().size)
    }

    // =========================================================================
    // 3. Encryption at Rest & Fail-Closed Cipher
    // =========================================================================

    @Test
    fun testSensitiveColumnsEncryptedAtRestWithZeroPlaintextLeaksInSqliteDb() = runTest {
        val storage = openStorage()
        val self = Payer("self", "أنا", isCurrentUser = true)
        val partner = Payer("u_secret", "زياد_السري", isCurrentUser = false)

        val secretTitle = "عنوان_مصروف_سري_للغاية"
        val secretRawText = "دفعت مية شيكل لزياد_السري في متجر_سري"
        val secretAllocNote = "ملاحظة_ذمة_سرية"
        val secretSettlementNote = "ملاحظة_سداد_سرية"
        val secretReceiptPath = "/private/receipts/secret_receipt_99.jpg"
        val secretMerchant = "تاجر_بنكي_سري"

        val item = ExpenseItem(
            id = "exp_encrypted_probe",
            title = secretTitle,
            amount = 100.0,
            currency = "₪",
            category = ExpenseCategory.GROCERIES,
            timestamp = 1_731_168_000_000L,
            payer = self,
            split = ExpenseSplit(
                totalAmount = 100.0,
                payer = self,
                participants = listOf(self, partner),
                amountPerPerson = 50.0,
                note = "ملاحظة_تقسيم_سرية",
                allocations = listOf(
                    Allocation(
                        id = "alloc_enc",
                        party = partner,
                        amount = 50.0,
                        note = secretAllocNote,
                        settlements = listOf(
                            Settlement(
                                id = "settle_enc",
                                amount = 20.0,
                                settledAt = 1000L,
                                recordedAt = 1001L,
                                note = secretSettlementNote
                            )
                        )
                    )
                )
            ),
            proofType = ProofType.BANK_SMS,
            proofDetails = BankSmsProof(
                bankName = "بنك_سري",
                rawText = "خصم 100 من $secretMerchant",
                extractedAmount = 100.0,
                currency = "₪",
                merchant = secretMerchant,
                transactionTimestamp = 1_731_168_000_000L
            ),
            rawSpokenText = secretRawText,
            myShare = 50.0,
            receiptPhotoPath = secretReceiptPath
        )

        storage.saveExpense(item)
        storage.close()
        openedStorages.remove(storage)

        val dbFile = File(tempDir, "raqeem.db")
        assertTrue(dbFile.exists())
        val rawDbString = dbFile.readBytes().toString(Charsets.UTF_8)

        val sensitivePlaintexts = listOf(
            secretTitle,
            "أنا",
            partner.name,
            secretRawText,
            secretAllocNote,
            secretSettlementNote,
            secretReceiptPath,
            secretMerchant,
            "ملاحظة_تقسيم_سرية"
        )
        for (secret in sensitivePlaintexts) {
            assertFalse(
                rawDbString.contains(secret),
                "Raw raqeem.db file bytes must NEVER contain plaintext '$secret'"
            )
        }

        // Inspect raw SQL columns via JDBC without decryption
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, payer_name, raw_spoken_text, split_json, proof_json, receipt_photo_path FROM expenses WHERE id = 'exp_encrypted_probe'"
                ).use { rs ->
                    assertTrue(rs.next())
                    for (col in listOf("title", "payer_name", "raw_spoken_text", "split_json", "proof_json", "receipt_photo_path")) {
                        val rawVal = rs.getString(col)
                        assertNotNull(rawVal, "Column $col must be populated")
                        assertTrue(rawVal.startsWith("v1:"), "Column $col must be encrypted with v1: prefix, got $rawVal")
                    }
                }

                stmt.executeQuery("SELECT party_name, note FROM ledger_allocations WHERE id = 'alloc_enc'").use { rs ->
                    assertTrue(rs.next())
                    assertTrue(rs.getString("party_name").startsWith("v1:"))
                    assertTrue(rs.getString("note").startsWith("v1:"))
                }

                stmt.executeQuery("SELECT note FROM ledger_settlements WHERE id = 'settle_enc'").use { rs ->
                    assertTrue(rs.next())
                    assertTrue(rs.getString("note").startsWith("v1:"))
                }
            }
        }

        // Re-opening storage with same master key decrypts everything faithfully
        val reopened = openStorage()
        val decoded = reopened.getExpenseById("exp_encrypted_probe")
        assertNotNull(decoded)
        assertEquals(secretTitle, decoded.title)
        assertEquals(secretRawText, decoded.rawSpokenText)
        assertEquals(secretReceiptPath, decoded.receiptPhotoPath)
        assertEquals(secretMerchant, decoded.proofDetails?.merchant)
        assertEquals(secretAllocNote, decoded.split?.allocations?.first()?.note)
        assertEquals(secretSettlementNote, decoded.split?.allocations?.first()?.settlements?.first()?.note)
    }

    @Test
    fun testJvmAesGcmFieldCipherRoundTripAndFailClosedBehavior() {
        val keyFileA = File(tempDir, "key_a.key")
        val keyFileB = File(tempDir, "key_b.key")
        val cipherA = JvmAesGcmFieldCipher(keyFileA)
        val cipherB = JvmAesGcmFieldCipher(keyFileB)

        val plaintext = "مصروف سري ١٢٣ ₪"
        val ct1 = cipherA.encrypt(plaintext)
        val ct2 = cipherA.encrypt(plaintext)

        assertTrue(ct1.startsWith("v1:"))
        assertTrue(ct2.startsWith("v1:"))
        assertNotEquals(ct1, ct2, "Fresh 12-byte SecureRandom IV must produce distinct ciphertexts")
        assertEquals(plaintext, cipherA.decrypt(ct1))
        assertEquals(plaintext, cipherA.decrypt(ct2))

        // 1. Fail closed on non-"v1:" plaintext
        assertFailsWith<IllegalArgumentException> {
            cipherA.decrypt(plaintext)
        }

        // 2. Fail closed on malformed/too-short "v1:" payload
        assertFailsWith<IllegalArgumentException> {
            cipherA.decrypt("v1:" + Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)))
        }

        // 3. Fail closed on tampered ciphertext / GCM tag
        val rawPayload = Base64.getDecoder().decode(ct1.removePrefix("v1:"))
        rawPayload[rawPayload.lastIndex] = (rawPayload.last().toInt() xor 0xFF).toByte()
        val tampered = "v1:" + Base64.getEncoder().encodeToString(rawPayload)
        assertFailsWith<Exception> {
            cipherA.decrypt(tampered)
        }

        // 4. Fail closed on wrong key
        assertFailsWith<Exception> {
            cipherB.decrypt(ct1)
        }
    }

    // =========================================================================
    // 4. Idempotent Legacy JSON Migration & Corrupt Quarantine
    // =========================================================================

    @Test
    fun testValidLegacyJsonMigratedIdempotentlyViaGetAllExpenses() = runTest {
        val legacyItems = listOf(
            sampleItem(
                id = "legacy_1",
                title = "فطور قديم",
                amount = 20.0,
                timestamp = 1000L
            ),
            sampleItem(
                id = "legacy_2",
                title = "عشاء قديم",
                amount = 80.0,
                timestamp = 2000L,
                split = ExpenseSplit(
                    totalAmount = 80.0,
                    payer = Payer("self", "أنا", true),
                    participants = listOf(Payer("self", "أنا", true), Payer("p_ali", "علي", false)),
                    amountPerPerson = 40.0
                )
            )
        )
        val legacyFile = File(tempDir, "expenses.json")
        legacyFile.writeText(Json.encodeToString(legacyItems), Charsets.UTF_8)

        val storage1 = openStorage()
        val loaded1 = storage1.getAllExpenses()

        assertEquals(2, loaded1.size)
        assertEquals(setOf("legacy_1", "legacy_2"), loaded1.map { it.id }.toSet())
        assertFalse(legacyFile.exists(), "expenses.json must be moved after successful migration")
        assertTrue(File(tempDir, "expenses.json.migrated").exists(), "expenses.json.migrated marker must exist")

        storage1.close()
        openedStorages.remove(storage1)

        // Second init on same directory must remain idempotent and not duplicate rows
        val storage2 = openStorage()
        val loaded2 = storage2.getAllExpenses()
        assertEquals(2, loaded2.size)
        assertEquals(setOf("legacy_1", "legacy_2"), loaded2.map { it.id }.toSet())
    }

    @Test
    fun testValidLegacyJsonMigratedAtomicallyWhenTriggeredBySaveExpenseFirst() = runTest {
        val legacyItems = listOf(
            sampleItem(id = "legacy_first_1", title = "قديم 1", amount = 15.0, timestamp = 1000L),
            sampleItem(id = "legacy_first_2", title = "قديم 2", amount = 25.0, timestamp = 2000L)
        )
        val legacyFile = File(tempDir, "expenses.json")
        legacyFile.writeText(Json.encodeToString(legacyItems), Charsets.UTF_8)

        val storage = openStorage()
        val newItem = sampleItem(id = "new_first_3", title = "جديد 3", amount = 35.0, timestamp = 3000L)

        // Trigger storage via saveExpense BEFORE getAllExpenses
        storage.saveExpense(newItem)

        val all = storage.getAllExpenses()
        assertEquals(3, all.size, "Migration before saveExpense must preserve both legacy items and newly saved item")
        assertEquals("new_first_3", all.first().id)
        assertEquals(setOf("legacy_first_1", "legacy_first_2", "new_first_3"), all.map { it.id }.toSet())
        assertFalse(legacyFile.exists())
        assertTrue(File(tempDir, "expenses.json.migrated").exists())
    }

    @Test
    fun testCorruptLegacyJsonIsQuarantinedAndStorageStartsEmptyCleanly() = runTest {
        val legacyFile = File(tempDir, "expenses.json")
        legacyFile.writeText("{not valid json array !!!", Charsets.UTF_8)

        val storage = openStorage()
        val loaded = storage.getAllExpenses()

        assertTrue(loaded.isEmpty(), "Corrupt legacy JSON must not crash and must yield empty expenses")
        assertFalse(legacyFile.exists(), "Corrupt expenses.json must be moved to quarantine")

        val quarantinedFiles = tempDir.listFiles().orEmpty().filter {
            it.name.matches(Regex("""expenses_\d+\.corrupt"""))
        }
        assertEquals(1, quarantinedFiles.size, "Expected exactly one expenses_<timestamp>.corrupt quarantine file")
        assertEquals("{not valid json array !!!", quarantinedFiles.single().readText(Charsets.UTF_8))

        // Storage remains fully writable afterwards
        storage.saveExpense(sampleItem(id = "post_quarantine_1", title = "بعد الحجر", amount = 10.0))
        assertEquals(1, storage.getAllExpenses().size)
    }

    @Test
    fun testVoidSettlementUpdatesOnlyTargetExpenseAndPreservesOthers() = runTest {
        val storage = openStorage()
        val selfUser = org.mohtech.app.data.model.Payer(id = "self", name = "أنا", isCurrentUser = true)
        val ahmad = org.mohtech.app.data.model.Payer(id = "ahmad", name = "أحمد", isCurrentUser = false)
        val settlement = org.mohtech.app.data.model.Settlement(
            id = "settle_o1_target",
            amount = 25.0,
            settledAt = 2000L,
            recordedAt = 2000L,
            refNo = 1001L
        )
        val targetExpense = sampleItem(
            id = "exp_target_void",
            title = "عشاء مستهدف",
            amount = 100.0,
            timestamp = 1500L,
            split = org.mohtech.app.data.model.ExpenseSplit(
                totalAmount = 100.0,
                payer = selfUser,
                participants = listOf(selfUser, ahmad),
                amountPerPerson = 50.0,
                allocations = listOf(
                    org.mohtech.app.data.model.Allocation(
                        id = "alloc_target_void",
                        party = ahmad,
                        amount = 50.0,
                        refNo = 101L,
                        settlements = listOf(settlement)
                    )
                )
            ),
            myShare = 50.0
        )
        val unrelatedExpense = sampleItem(
            id = "exp_unrelated",
            title = "قهوة",
            amount = 15.0,
            timestamp = 1600L
        )

        storage.saveExpense(targetExpense)
        storage.saveExpense(unrelatedExpense)

        storage.voidSettlement("settle_o1_target", voidedAt = 3000L)

        val reloadedTarget = storage.getExpenseById("exp_target_void")
        assertNotNull(reloadedTarget)
        assertEquals(3000L, reloadedTarget.split?.allocations?.single()?.settlements?.single()?.voidedAt)
        val reloadedUnrelated = storage.getExpenseById("exp_unrelated")
        assertNotNull(reloadedUnrelated)
        assertEquals("قهوة", reloadedUnrelated.title)
    }
}
