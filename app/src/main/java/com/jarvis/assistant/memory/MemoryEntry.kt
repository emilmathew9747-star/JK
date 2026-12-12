package com.jarvis.assistant.memory

enum class MemoryCategory(val label: String) {
    PREFERENCE("Preference"),
    FAVOURITE_SONG("Favourite Song"),
    FREQUENT_COMMAND("Frequent Command"),
    RESPONSE_STYLE("Response Style"),
    PERSONAL_FACT("Personal Info")
}

data class MemoryEntry(
    val id: Long = 0L,
    val key: String,
    val value: String,
    val category: MemoryCategory,
    val isEncrypted: Boolean = false,
    val usageCount: Int = 1,
    val updatedAt: Long = System.currentTimeMillis()
)
