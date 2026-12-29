package com.example.data

import com.example.data.db.ActionLog
import com.example.data.db.ActionLogDao
import com.example.data.db.ConversationMessage
import com.example.data.db.MemoryDao
import com.example.data.db.MemoryEntry
import com.example.data.db.MessageDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

class SaraRepository(
    private val memoryDao: MemoryDao,
    private val messageDao: MessageDao,
    private val actionLogDao: ActionLogDao,
    val keyVault: EncryptedKeyVault,
    val preferencesRepo: SaraPreferencesRepository
) {
    val memories: Flow<List<MemoryEntry>> = memoryDao.observeAll()
    val messages: Flow<List<ConversationMessage>> = messageDao.observeAll()
    val actionLogs: Flow<List<ActionLog>> = actionLogDao.observeRecent()
    val preferences: Flow<UserPreferences> = preferencesRepo.preferences
    val providerConfigs: StateFlow<Map<AiProvider, ProviderKeyState>> = keyVault.configs

    suspend fun getMemoriesSnapshot(): List<MemoryEntry> = memoryDao.getRecentSnapshot()

    /**
     * Filters local memories by relevance to the current user query while always preserving
     * core profile memories and recent items — saves tokens and speeds up voice responses.
     */
    suspend fun getRelevantMemories(query: String, limit: Int = 18): List<MemoryEntry> {
        val all = memoryDao.getAllSnapshot()
        if (all.size <= limit) return all

        val tokens = query.lowercase()
            .split(Regex("""[\s,.;:!?()\[\]{}"'/\\]+"""))
            .map { it.trim() }
            .filter { it.length >= 2 }
            .toSet()

        val now = System.currentTimeMillis()
        return all.sortedByDescending { entry ->
            var score = 0
            if (entry.category == MemoryCategory.PROFILE.id) score += 40
            if (entry.category == MemoryCategory.PREFERENCE.id) score += 15
            val haystack = "${entry.title} ${entry.content}".lowercase()
            for (token in tokens) {
                if (haystack.contains(token)) score += 25
            }
            val ageDays = ((now - entry.updatedAt).coerceAtLeast(0L)) / (24L * 60L * 60L * 1000L)
            score += (14 - ageDays.coerceAtMost(14).toInt())
            score
        }.take(limit)
    }

    suspend fun getRecentMessagesContext(): List<ConversationMessage> =
        messageDao.getRecentContext().reversed()

    suspend fun saveMemory(
        title: String,
        content: String,
        category: MemoryCategory,
        existingId: Long = 0L
    ): Boolean {
        if (com.example.actions.OrionSafety.containsSecretForMemory("$title $content")) {
            return false
        }
        val entry = MemoryEntry(
            id = existingId,
            title = title.trim(),
            content = content.trim(),
            category = category.id,
            updatedAt = System.currentTimeMillis()
        )
        if (existingId == 0L) memoryDao.insert(entry) else memoryDao.update(entry)
        return true
    }

    suspend fun clearMemories() = memoryDao.clearAll()

    suspend fun deleteMemory(id: Long) = memoryDao.deleteById(id)

    suspend fun deleteMemoryByQuery(query: String): String? {
        val needle = query.trim().lowercase()
        if (needle.isBlank()) return null
        val all = memoryDao.getAllSnapshot()
        val match = all.firstOrNull {
            it.title.lowercase().contains(needle) || it.content.lowercase().contains(needle)
        } ?: return null
        memoryDao.deleteById(match.id)
        return match.title
    }

    suspend fun exportMemoriesAsJson(): String {
        val all = memoryDao.getAllSnapshot()
        val array = JSONArray()
        all.forEach { item ->
            array.put(
                JSONObject()
                    .put("title", item.title)
                    .put("content", item.content)
                    .put("category", item.category)
                    .put("updatedAt", item.updatedAt)
            )
        }
        return JSONObject()
            .put("app", "Orion")
            .put("version", 2)
            .put("exportedAt", System.currentTimeMillis())
            .put("memories", array)
            .toString(2)
    }

    suspend fun importMemoriesFromJson(rawJson: String): Int {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("memories") ?: return 0
        var count = 0
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val content = obj.optString("content").trim()
            val title = obj.optString("title").trim().ifBlank { content.take(30) }
            if (title.isBlank() && content.isBlank()) continue
            val category = MemoryCategory.fromId(obj.optString("category"))
            memoryDao.insert(
                MemoryEntry(
                    title = title,
                    content = content.ifBlank { title },
                    category = category.id,
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                )
            )
            count++
        }
        return count
    }

    suspend fun appendMessage(
        role: String,
        text: String,
        providerName: String = "",
        hasScreenAttached: Boolean = false
    ) {
        messageDao.insert(
            ConversationMessage(
                role = role,
                text = text,
                providerName = providerName,
                hasScreenAttached = hasScreenAttached
            )
        )
    }

    suspend fun clearConversation() = messageDao.clearAll()

    suspend fun logAction(actionType: ActionType, targetSummary: String, status: String) {
        actionLogDao.insert(
            ActionLog(
                actionType = actionType.id,
                targetSummary = targetSummary,
                status = status
            )
        )
    }
}
