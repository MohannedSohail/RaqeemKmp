package org.mohtech.app.data.storage

import kotlinx.serialization.json.Json
import org.mohtech.app.data.model.ExpenseItem
import org.mohtech.app.db.RaqeemDatabase

/**
 * Platform-abstracted legacy JSON source/sink so [LegacyJsonMigrator] remains
 * 100% pure Kotlin inside commonMain with zero java.io or platform imports.
 */
interface LegacyJsonSource {
    fun exists(): Boolean
    fun readText(): String?
    fun markMigrated()
    fun quarantine(timestampMs: Long)
}

/**
 * Idempotently migrates legacy JSON expense files into [RaqeemDatabase] when
 * the legacy file exists and the database has zero expense rows.
 * Corrupt JSON files are quarantined to `<name>_<timestamp>.corrupt` without crashing.
 */
class LegacyJsonMigrator(
    private val source: LegacyJsonSource?
) {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    private var completedForInstance = false

    fun ensureMigrated(
        database: RaqeemDatabase,
        nowMillis: Long,
        insertBatchInCurrentTransaction: (List<ExpenseItem>) -> Unit
    ) {
        if (completedForInstance) return
        val legacySource = source ?: return
        if (!legacySource.exists()) return

        val existingCount = database.raqeemDatabaseQueries.countExpenses().executeAsOne()
        if (existingCount > 0L) {
            completedForInstance = true
            return
        }

        val rawText = runCatching { legacySource.readText() }.getOrNull()
        if (rawText.isNullOrBlank()) {
            runCatching { legacySource.markMigrated() }
            completedForInstance = true
            return
        }

        try {
            val decoded = json.decodeFromString<List<ExpenseItem>>(rawText)
            val distinct = decoded.distinctBy { it.id }
            database.transaction {
                insertBatchInCurrentTransaction(distinct)
            }
            runCatching { legacySource.markMigrated() }
        } catch (_: Exception) {
            runCatching { legacySource.quarantine(nowMillis) }
        } finally {
            completedForInstance = true
        }
    }
}
