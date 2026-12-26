package org.mohtech.app.data.storage

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.db.RaqeemDatabase
import java.io.File

private class AndroidLegacyJsonSource(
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
        val corruptFile = File(file.parentFile, "raqeem_expenses_${timestampMs}.corrupt")
        if (corruptFile.exists()) {
            corruptFile.delete()
        }
        if (!file.renameTo(corruptFile)) {
            file.copyTo(corruptFile, overwrite = true)
            file.delete()
        }
    }
}

class AndroidPlatformExpenseStorage(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher? = Dispatchers.IO
) : PlatformExpenseStorage {

    private val appContext = context.applicationContext

    private val delegate: SqlDelightExpenseStorage by lazy {
        System.loadLibrary("sqlcipher")
        val passphrase = AndroidKeystoreCipher(appContext).getOrCreateSqlCipherPassphrase()
        val factory = SupportOpenHelperFactory(passphrase)
        val driver = AndroidSqliteDriver(
            schema = RaqeemDatabase.Schema,
            context = appContext,
            name = "raqeem.db",
            factory = factory,
            callback = object : AndroidSqliteDriver.Callback(RaqeemDatabase.Schema) {
                override fun onConfigure(db: SupportSQLiteDatabase) {
                    super.onConfigure(db)
                    db.setForeignKeyConstraintsEnabled(true)
                }

                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    db.setForeignKeyConstraintsEnabled(true)
                }
            }
        )
        val database = RaqeemDatabase(driver)
        val legacySource = AndroidLegacyJsonSource(File(appContext.filesDir, "raqeem_expenses.json"))
        SqlDelightExpenseStorage(
            database = database,
            cipher = NoOpFieldCipher,
            legacyJsonSource = legacySource,
            ioDispatcher = ioDispatcher
        )
    }

    override suspend fun saveExpense(item: ExpenseItem) = delegate.saveExpense(item)

    override suspend fun saveAll(items: List<ExpenseItem>) = delegate.saveAll(items)

    override suspend fun getAllExpenses(): List<ExpenseItem> = delegate.getAllExpenses()

    override suspend fun deleteExpense(id: String) = delegate.deleteExpense(id)

    override suspend fun clearAll() = delegate.clearAll()
}

actual fun createPlatformExpenseStorage(context: Any?): PlatformExpenseStorage {
    val ctx = (context as? Context) ?: AndroidContextHolder.context
        ?: throw IllegalStateException("Android Context must be provided to initialize PlatformExpenseStorage")
    return AndroidPlatformExpenseStorage(ctx.applicationContext)
}
