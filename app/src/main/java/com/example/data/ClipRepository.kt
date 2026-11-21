package com.example.data

import android.content.Context
import android.util.Patterns
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import java.util.UUID

class ClipRepository(
    private val clipDao: ClipDao,
    private val templateDao: PromptTemplateDao? = null,
    var syncManager: FirebaseSyncManager? = null
) {
    val allClips: Flow<List<ClipItem>> = clipDao.getAllClips()
    val allTemplates: Flow<List<PromptTemplateEntity>>? = templateDao?.getAllTemplates()
    val unsyncedCount: Flow<Int> = clipDao.getUnsyncedCountFlow()

    suspend fun insert(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return
        val now = System.currentTimeMillis()
        val existingAny = clipDao.getClipByTextAny(trimmed)
        if (existingAny == null) {
            val cat = autoDetectCategory(trimmed)
            clipDao.insertClip(
                ClipItem(
                    text = trimmed,
                    category = cat,
                    timestamp = now,
                    isSynced = false,
                    cloudId = UUID.randomUUID().toString(),
                    pendingDelete = false,
                    syncedToCloud = false,
                    createdAtMillis = now
                )
            )
        } else {
            clipDao.updateClip(
                existingAny.copy(
                    timestamp = now,
                    pendingDelete = false,
                    isSynced = false
                )
            )
        }
        syncManager?.triggerSync()
    }

    suspend fun deleteById(id: Int) {
        clipDao.softDeleteClipById(id)
        syncManager?.triggerSync()
    }

    suspend fun restoreClip(clip: ClipItem) {
        val existingById = clipDao.getClipById(clip.id)
        if (existingById != null) {
            clipDao.updateClip(
                existingById.copy(
                    text = clip.text,
                    pendingDelete = false,
                    isSynced = false
                )
            )
        } else {
            val existingByText = clipDao.getClipByTextAny(clip.text)
            if (existingByText != null) {
                clipDao.updateClip(
                    existingByText.copy(
                        isPinned = existingByText.isPinned || clip.isPinned,
                        timestamp = maxOf(existingByText.timestamp, clip.timestamp),
                        pendingDelete = false,
                        isSynced = false
                    )
                )
            } else {
                clipDao.insertClip(
                    clip.copy(
                        id = if (clip.id > 0) clip.id else 0,
                        pendingDelete = false,
                        isSynced = false,
                        syncedToCloud = false,
                        cloudId = UUID.randomUUID().toString()
                    )
                )
            }
        }
        syncManager?.triggerSync()
    }

    suspend fun deleteAll() {
        clipDao.softDeleteAllClips()
        syncManager?.triggerSync()
    }

    suspend fun deleteAllUnpinned() {
        clipDao.softDeleteAllUnpinnedClips()
        syncManager?.triggerSync()
    }

    suspend fun clearAllLocalData() {
        clipDao.hardDeleteAllClips()
        templateDao?.hardDeleteAllTemplates()
    }

    suspend fun togglePin(id: Int, currentPinned: Boolean) {
        clipDao.updatePinnedStatus(id, !currentPinned, System.currentTimeMillis())
        syncManager?.triggerSync()
    }

    suspend fun updateCategory(id: Int, category: String) {
        clipDao.updateCategory(id, category)
        syncManager?.triggerSync()
    }

    suspend fun updateClipText(id: Int, newText: String, categoryOverride: String? = null): Result<String> {
        val trimmed = newText.trim()
        if (trimmed.isBlank()) return Result.failure(IllegalArgumentException("Clip text cannot be empty."))
        val cat = categoryOverride?.takeIf { it.isNotBlank() && it != "Auto" } ?: autoDetectCategory(trimmed)
        val now = System.currentTimeMillis()
        val duplicate = clipDao.getClipByTextAny(trimmed)

        if (duplicate != null && duplicate.id != id) {
            if (duplicate.pendingDelete) {
                if (duplicate.syncedToCloud) {
                    // Rename pending-delete row to free the UNIQUE text index while preserving cloudId for Firestore deletion
                    clipDao.updateClip(duplicate.copy(text = "__pending_delete_${duplicate.id}_${duplicate.cloudId}"))
                } else {
                    // Remove never-synced soft-deleted row so current clip can safely take the text
                    clipDao.deleteClipById(duplicate.id)
                }
                clipDao.updateClipTextAndCategory(id, trimmed, cat, now)
                syncManager?.triggerSync()
                return Result.success("Clip updated")
            }
            // Merge into existing active clip to avoid SQLite UNIQUE constraint crash
            val current = clipDao.getClipById(id)
            val mergedPinned = duplicate.isPinned || (current?.isPinned == true)
            clipDao.updateClip(
                duplicate.copy(
                    isPinned = mergedPinned,
                    timestamp = now,
                    category = cat,
                    isSynced = false
                )
            )
            clipDao.softDeleteClipById(id)
            syncManager?.triggerSync()
            return Result.success("Merged with identical existing clip")
        }

        clipDao.updateClipTextAndCategory(id, trimmed, cat, now)
        syncManager?.triggerSync()
        return Result.success("Clip updated")
    }

    suspend fun cleanUpDuplicatesAndOldItems(olderThanMillis: Long): Pair<Int, Int> {
        val allClips = clipDao.getAllClipsSync()
        var duplicatesCount = 0
        val seenTexts = mutableSetOf<String>()

        val sortedClips = allClips.sortedByDescending { it.timestamp }
        for (clip in sortedClips) {
            if (seenTexts.contains(clip.text) && !clip.isPinned) {
                clipDao.softDeleteClipById(clip.id)
                duplicatesCount++
            } else {
                seenTexts.add(clip.text)
            }
        }

        val oldClipsCount = clipDao.softDeleteClipsOlderThan(olderThanMillis)
        if (duplicatesCount > 0 || oldClipsCount > 0) {
            syncManager?.triggerSync()
        }
        return Pair(duplicatesCount, oldClipsCount)
    }

    suspend fun saveCustomTemplate(
        title: String,
        category: String,
        description: String,
        templateText: String
    ) {
        val dao = templateDao ?: return
        val now = System.currentTimeMillis()
        dao.upsertTemplate(
            PromptTemplateEntity(
                id = UUID.randomUUID().toString(),
                title = title.trim().take(120),
                category = category.trim().take(40).ifBlank { "Notes" },
                description = description.trim().take(300),
                templateText = templateText.trim().take(20000),
                createdAtMillis = now,
                updatedAtMillis = now,
                isSynced = false,
                syncedToCloud = false,
                pendingDelete = false
            )
        )
        syncManager?.triggerSync()
    }

    suspend fun deleteCustomTemplate(id: String) {
        val dao = templateDao ?: return
        dao.softDeleteTemplate(id)
        syncManager?.triggerSync()
    }

    suspend fun migrateLegacyTemplatesIfNeeded(context: Context) {
        val dao = templateDao ?: return
        val prefs = context.getSharedPreferences("custom_snippets_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("migrated_to_room_v1", false)) return
        val jsonString = prefs.getString("custom_snippets_json", null)
        if (!jsonString.isNullOrBlank()) {
            try {
                val array = JSONArray(jsonString)
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val title = obj.optString("title", "").trim()
                    val body = obj.optString("templateText", "").trim()
                    if (title.isNotEmpty() && body.isNotEmpty()) {
                        val rawId = obj.optString("id", UUID.randomUUID().toString())
                            .replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
                            .ifBlank { UUID.randomUUID().toString() }
                        dao.upsertTemplate(
                            PromptTemplateEntity(
                                id = rawId,
                                title = title.take(120),
                                category = obj.optString("category", "Notes").take(40).ifBlank { "Notes" },
                                description = obj.optString("description", "").take(300),
                                templateText = body.take(20000),
                                isSynced = false,
                                syncedToCloud = false
                            )
                        )
                    }
                }
                syncManager?.triggerSync()
            } catch (_: Exception) {
            }
        }
        prefs.edit().putBoolean("migrated_to_room_v1", true).apply()
    }

    private fun autoDetectCategory(text: String): String {
        val trimmed = text.trim()
        val urlMatcher = Patterns.WEB_URL.matcher(trimmed)
        if (urlMatcher.find() || trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("www.")) {
            return "Link"
        }
        val emailMatcher = Patterns.EMAIL_ADDRESS.matcher(trimmed)
        if (emailMatcher.find()) {
            return "Email"
        }
        val phoneMatcher = Patterns.PHONE.matcher(trimmed)
        val digitCount = trimmed.count { it.isDigit() }
        if (phoneMatcher.find() && digitCount in 7..15 && trimmed.length <= 25) {
            return "Phone"
        }
        if (trimmed.contains("```") ||
            (trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]")) ||
            trimmed.contains("class ") || trimmed.contains("fun ") ||
            trimmed.contains("val ") || trimmed.contains("var ") ||
            trimmed.contains("function") || trimmed.contains("def ") ||
            trimmed.contains("import ") || trimmed.contains("<html") ||
            trimmed.contains("<?php")
        ) {
            return "Code"
        }
        if (trimmed.length > 200 || trimmed.contains("\n")) {
            return "Snippet"
        }
        return "Text"
    }
}
