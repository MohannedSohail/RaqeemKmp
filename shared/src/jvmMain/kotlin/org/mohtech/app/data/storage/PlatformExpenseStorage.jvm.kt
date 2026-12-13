package org.mohtech.app.data.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.mohtech.app.data.model.ExpenseCategory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.db.RaqeemDatabase
import java.io.File
import java.util.Properties

private class JvmLegacyJsonSource(
    private val file: File
) : LegacyJsonSource {
    override fun exists(): Boolean = file.exists()

    override fun readText(): String? {
        return if (file.exists()) file.readText(Charsets.UTF_8) else null
    }

    override fun markMigrated() {
        if (!file.exists()) return
        val migratedFile = File(file.parentFile, "${file.name}.migrated")
        if (migratedFile.exists()) {
            migratedFile.delete()
        }
        if (!file.renameTo(migratedFile)) {
            file.copyTo(migratedFile, overwrite = true)
            file.delete()
        }
    }

    override fun quarantine(timestampMs: Long) {
        if (!file.exists()) return
        val corruptFile = File(file.parentFile, "expenses_${timestampMs}.corrupt")
        if (corruptFile.exists()) {
            corruptFile.delete()
        }
        if (!file.renameTo(corruptFile)) {
            file.copyTo(corruptFile, overwrite = true)
            file.delete()
        }
    }
}

class JvmPlatformExpenseStorage(
    baseDir: File = File(System.getProperty("user.home"), ".raqeem"),
    ioDispatcher: CoroutineDispatcher? = null
) : PlatformExpenseStorage {

    private val storageDir: File = baseDir.apply {
        if (!exists()) mkdirs()
    }
    private val dbFile = File(storageDir, "raqeem.db")
    private val keyFile = File(storageDir, ".raqeem_master.key")
    private val legacyJsonFile = File(storageDir, "expenses.json")

    private val driver: JdbcSqliteDriver = JdbcSqliteDriver(
        url = "jdbc:sqlite:${dbFile.absolutePath}",
        properties = Properties().apply { put("foreign_keys", "true") },
        schema = RaqeemDatabase.Schema
    )
    private val database: RaqeemDatabase = RaqeemDatabase(driver)
    private val cipher: FieldCipher = JvmAesGcmFieldCipher(keyFile)
    private val delegate = SqlDelightExpenseStorage(
        database = database,
        cipher = cipher,
        legacyJsonSource = JvmLegacyJsonSource(legacyJsonFile),
        ioDispatcher = ioDispatcher
    )

    override suspend fun saveExpense(item: ExpenseItem) = delegate.saveExpense(item)

    override suspend fun saveAll(items: List<ExpenseItem>) = delegate.saveAll(items)

    override suspend fun getAllExpenses(): List<ExpenseItem> = delegate.getAllExpenses()

    override suspend fun deleteExpense(id: String) = delegate.deleteExpense(id)

    override suspend fun clearAll() = delegate.clearAll()

    suspend fun getActiveExpenses(): List<ExpenseItem> = delegate.getActiveExpenses()

    suspend fun getExpenseById(id: String): ExpenseItem? = delegate.getExpenseById(id)

    suspend fun getActiveExpensesByCategory(category: ExpenseCategory): List<ExpenseItem> =
        delegate.getActiveExpensesByCategory(category)

    suspend fun getActiveExpensesSince(sinceTimestamp: Long): List<ExpenseItem> =
        delegate.getActiveExpensesSince(sinceTimestamp)

    suspend fun sumActiveEffectiveMinorSince(sinceTimestamp: Long, currency: String = ""): Long =
        delegate.sumActiveEffectiveMinorSince(sinceTimestamp, currency)

    suspend fun sumOpenReceivablesMinorByCurrency(currency: String): Long =
        delegate.sumOpenReceivablesMinorByCurrency(currency)

    suspend fun softDeleteExpense(id: String, deletedAt: Long) =
        delegate.softDeleteExpense(id, deletedAt)

    suspend fun voidSettlement(settlementId: String, voidedAt: Long) =
        delegate.voidSettlement(settlementId, voidedAt)

    fun getDatabase(): RaqeemDatabase = database

    fun close() {
        driver.close()
    }
}

actual fun createPlatformExpenseStorage(context: Any?): PlatformExpenseStorage =
    JvmPlatformExpenseStorage(ioDispatcher = Dispatchers.IO)
