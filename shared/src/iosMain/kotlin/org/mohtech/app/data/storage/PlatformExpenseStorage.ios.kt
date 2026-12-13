@file:OptIn(ExperimentalForeignApi::class)

package org.mohtech.app.data.storage

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import co.touchlab.sqliter.DatabaseConfiguration
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.db.RaqeemDatabase
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionComplete
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.stringWithContentsOfFile

private class IosLegacyJsonSource : LegacyJsonSource {

    private val documentDir: String by lazy {
        val paths = NSFileManager.defaultManager.URLsForDirectory(
            NSDocumentDirectory,
            NSUserDomainMask
        )
        val first = paths.firstOrNull()
        (first as? NSURL)?.path
            ?: first?.toString()?.removePrefix("file://")?.trimEnd('/')
            ?: ""
    }

    private val jsonPath: String by lazy {
        "$documentDir/raqeem_expenses.json"
    }

    override fun exists(): Boolean {
        if (documentDir.isBlank()) return false
        return NSFileManager.defaultManager.fileExistsAtPath(jsonPath)
    }

    override fun readText(): String? {
        if (!exists()) return null
        return NSString.stringWithContentsOfFile(
            path = jsonPath,
            encoding = NSUTF8StringEncoding,
            error = null
        ) as? String
    }

    override fun markMigrated() {
        if (!exists()) return
        val fm = NSFileManager.defaultManager
        val migratedPath = "$jsonPath.migrated"
        if (fm.fileExistsAtPath(migratedPath)) {
            fm.removeItemAtPath(migratedPath, error = null)
        }
        fm.moveItemAtPath(jsonPath, toPath = migratedPath, error = null)
    }

    override fun quarantine(timestampMs: Long) {
        if (!exists()) return
        val fm = NSFileManager.defaultManager
        val corruptPath = "$documentDir/raqeem_expenses_${timestampMs}.corrupt"
        if (fm.fileExistsAtPath(corruptPath)) {
            fm.removeItemAtPath(corruptPath, error = null)
        }
        fm.moveItemAtPath(jsonPath, toPath = corruptPath, error = null)
    }
}

class IosPlatformExpenseStorage : PlatformExpenseStorage {

    private val driver: SqlDriver by lazy {
        NativeSqliteDriver(
            schema = RaqeemDatabase.Schema,
            name = "raqeem.db",
            onConfiguration = { config ->
                config.copy(
                    extendedConfig = DatabaseConfiguration.Extended(
                        foreignKeyConstraints = true
                    )
                )
            }
        ).also { createdDriver ->
            applyCompleteFileProtection(createdDriver)
        }
    }

    private val database: RaqeemDatabase by lazy {
        RaqeemDatabase(driver)
    }

    private val delegate: SqlDelightExpenseStorage by lazy {
        SqlDelightExpenseStorage(
            database = database,
            cipher = NoOpFieldCipher,
            legacyJsonSource = IosLegacyJsonSource(),
            ioDispatcher = Dispatchers.IO
        )
    }

    override suspend fun saveExpense(item: ExpenseItem) = delegate.saveExpense(item)

    override suspend fun saveAll(items: List<ExpenseItem>) = delegate.saveAll(items)

    override suspend fun getAllExpenses(): List<ExpenseItem> = delegate.getAllExpenses()

    override suspend fun deleteExpense(id: String) = delegate.deleteExpense(id)

    override suspend fun clearAll() = delegate.clearAll()

    private fun applyCompleteFileProtection(sqlDriver: SqlDriver) {
        val dbPath = sqlDriver.executeQuery(
            identifier = null,
            sql = "PRAGMA database_list",
            mapper = { cursor ->
                var mainPath: String? = null
                while (cursor.next().value) {
                    val dbName = cursor.getString(1)
                    val filePath = cursor.getString(2)
                    if (dbName == "main" && !filePath.isNullOrBlank()) {
                        mainPath = filePath
                    }
                }
                QueryResult.Value(mainPath)
            },
            parameters = 0
        ).value ?: return

        val fm = NSFileManager.defaultManager
        val protectionAttrs = mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionComplete)
        for (targetPath in listOf(dbPath, "$dbPath-wal", "$dbPath-shm")) {
            if (fm.fileExistsAtPath(targetPath)) {
                fm.setAttributes(
                    attributes = protectionAttrs,
                    ofItemAtPath = targetPath,
                    error = null
                )
            }
        }
    }
}

actual fun createPlatformExpenseStorage(context: Any?): PlatformExpenseStorage = IosPlatformExpenseStorage()
