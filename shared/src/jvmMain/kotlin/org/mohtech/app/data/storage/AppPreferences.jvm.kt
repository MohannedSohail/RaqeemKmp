package org.mohtech.app.data.storage

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

class JvmAppPreferences : AppPreferences {

    private val configDir = File(System.getProperty("user.home"), ".raqeem").apply {
        if (!exists()) mkdirs()
    }
    private val configFile = File(configDir, "config.properties")
    private val properties = Properties()

    init {
        if (configFile.exists()) {
            configFile.inputStream().use { properties.load(it) }
        }
    }

    override fun isOnboardingCompleted(): Boolean {
        return properties.getProperty("onboarding_completed", "false").toBoolean()
    }

    override fun setOnboardingCompleted(completed: Boolean) {
        properties.setProperty("onboarding_completed", completed.toString())
        save()
    }

    override fun getPreferredCurrency(): String {
        return properties.getProperty("preferred_currency", "₪")
    }

    override fun setPreferredCurrency(currency: String) {
        properties.setProperty("preferred_currency", currency)
        save()
    }

    override fun getWeeklyBudget(): Double {
        return properties.getProperty("weekly_budget")?.toDoubleOrNull() ?: 0.0
    }

    override fun setWeeklyBudget(budget: Double) {
        properties.setProperty("weekly_budget", budget.toString())
        save()
    }

    override fun getWeekStartDay(): Int {
        return properties.getProperty("week_start_day")?.toIntOrNull() ?: 6
    }

    override fun setWeekStartDay(day: Int) {
        properties.setProperty("week_start_day", day.toString())
        save()
    }

    @Synchronized
    private fun save() {
        val tempFile = File(configDir, "${configFile.name}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                properties.store(fos, "Raqeem Config")
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    configFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    configFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }
}

actual fun createAppPreferences(context: Any?): AppPreferences = JvmAppPreferences()

