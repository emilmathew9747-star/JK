package com.jarvis.assistant.memory

import android.content.Context
import com.jarvis.assistant.data.preferences.AppPreferences

/**
 * Unified MemoryManager coordinating Short-Term and encrypted Long-Term memory.
 * Enforces privacy rules: never stores passwords/secrets, respects memory disable toggle,
 * notifies LiveKit sessions when memory changes, and requires consent for automatic learning.
 */
class MemoryManager(
    context: Context,
    private val preferences: AppPreferences
) {
    private val db = KallMemoryDbHelper(context.applicationContext)
    val shortTerm = ShortTermMemoryManager()

    var onMemoryUpdated: ((String) -> Unit)? = null

    private val secretPatterns = listOf(
        "password", "passcode", "pin ", "otp", "secret", "api key", "token", "cvv", "credit card", "bank"
    )

    fun isSensitiveSecret(text: String): Boolean {
        val lower = text.lowercase()
        return secretPatterns.any { lower.contains(it) }
    }

    fun saveMemory(
        key: String,
        value: String,
        category: MemoryCategory,
        encrypt: Boolean = (category == MemoryCategory.PERSONAL_FACT)
    ): Result<Long> {
        if (!preferences.isMemoryEnabled) {
            return Result.failure(IllegalStateException("Memory is disabled in Settings."))
        }
        if (isSensitiveSecret(key) || isSensitiveSecret(value)) {
            return Result.failure(SecurityException("KALL never stores passwords or authentication secrets."))
        }
        val id = db.upsert(
            MemoryEntry(
                key = key,
                value = value,
                category = category,
                isEncrypted = encrypt
            )
        )
        notifyUpdated()
        return Result.success(id)
    }

    fun recordUsageIfConsented(key: String, value: String, category: MemoryCategory) {
        if (!preferences.isMemoryEnabled || !preferences.isAutoLearnConsent) return
        if (isSensitiveSecret(key) || isSensitiveSecret(value)) return
        db.upsert(MemoryEntry(key = key, value = value, category = category, isEncrypted = false))
        notifyUpdated()
    }

    fun getAllMemories(): List<MemoryEntry> = db.getAll()

    fun searchMemories(query: String): List<MemoryEntry> {
        if (!preferences.isMemoryEnabled) return emptyList()
        return db.search(query)
    }

    fun getMemoryByKey(key: String): MemoryEntry? {
        if (!preferences.isMemoryEnabled) return null
        return db.getByKey(key)
    }

    fun getFavouriteSong(): String? {
        if (!preferences.isMemoryEnabled) return null
        return db.getAll().firstOrNull { it.category == MemoryCategory.FAVOURITE_SONG }?.value
    }

    fun updateMemory(id: Long, newKey: String, newValue: String, category: MemoryCategory): Boolean {
        if (isSensitiveSecret(newKey) || isSensitiveSecret(newValue)) return false
        val ok = db.updateById(
            id,
            newKey,
            newValue,
            category,
            encrypt = (category == MemoryCategory.PERSONAL_FACT)
        )
        if (ok) notifyUpdated()
        return ok
    }

    fun deleteMemory(id: Long): Boolean {
        val ok = db.deleteById(id)
        if (ok) notifyUpdated()
        return ok
    }

    fun deleteMemoryByKey(key: String): Boolean {
        val ok = db.deleteByKey(key)
        if (ok) notifyUpdated()
        return ok
    }

    fun clearAllMemories() {
        db.clearAll()
        shortTerm.clear()
        notifyUpdated()
    }

    fun buildPromptMemoryBlock(): String {
        if (!preferences.isMemoryEnabled) return ""
        val sb = StringBuilder()
        val longTerm = db.getAll().take(12)
        if (longTerm.isNotEmpty()) {
            sb.append("[Long-Term User Memory]\n")
            longTerm.forEach { m ->
                sb.append("- ${m.category.label} (${m.key}): ${m.value}\n")
            }
        }
        val shortSummary = shortTerm.buildContextSummary()
        if (shortSummary.isNotBlank()) {
            sb.append("\n[Short-Term Context]\n$shortSummary\n")
        }
        return sb.toString().trim()
    }

    fun notifyUpdated() {
        onMemoryUpdated?.invoke(buildPromptMemoryBlock())
    }
}
