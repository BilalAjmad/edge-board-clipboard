package com.example.data

import android.content.Context
import android.util.Patterns
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.UUID

class ClipRepository(
    private val clipDao: ClipDao,
    private val templateDao: PromptTemplateDao? = null
) {
    val allClips: Flow<List<ClipItem>> = clipDao.getAllClips()
    val allTemplates: Flow<List<PromptTemplateEntity>>? = templateDao?.getAllTemplates()
    val unsyncedCount: Flow<Int> = clipDao.getUnsyncedCountFlow()

    suspend fun insert(text: String) = withContext(Dispatchers.IO) {
        val trimmed = text.trim().take(MAX_CLIP_LENGTH)
        if (trimmed.isBlank()) return@withContext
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
    }

    suspend fun deleteById(id: Int) {
        clipDao.softDeleteClipById(id)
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
    }

    suspend fun deleteAll() {
        clipDao.softDeleteAllClips()
    }

    suspend fun deleteAllUnpinned() {
        clipDao.softDeleteAllUnpinnedClips()
    }

    suspend fun clearAllLocalData() {
        clipDao.hardDeleteAllClips()
        templateDao?.hardDeleteAllTemplates()
    }

    suspend fun togglePin(id: Int, currentPinned: Boolean) {
        clipDao.updatePinnedStatus(id, !currentPinned, System.currentTimeMillis())
    }

    suspend fun updateCategory(id: Int, category: String) {
        val safeCategory = category.trim().takeIf { it in ALLOWED_CATEGORIES } ?: "Text"
        clipDao.updateCategory(id, safeCategory)
    }

    suspend fun updateClipText(id: Int, newText: String, categoryOverride: String? = null): Result<String> =
        withContext(Dispatchers.IO) {
            val trimmed = newText.trim().take(MAX_CLIP_LENGTH)
            if (trimmed.isBlank()) return@withContext Result.failure(IllegalArgumentException("Clip text cannot be empty."))
            val cat = categoryOverride?.trim()
                ?.takeIf { it in ALLOWED_CATEGORIES }
                ?: autoDetectCategory(trimmed)
            val now = System.currentTimeMillis()
            val duplicate = clipDao.getClipByTextAny(trimmed)

            if (duplicate != null && duplicate.id != id) {
                if (duplicate.pendingDelete) {
                    clipDao.deleteClipById(duplicate.id)
                    clipDao.updateClipTextAndCategory(id, trimmed, cat, now)
                    return@withContext Result.success("Clip updated")
                }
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
                return@withContext Result.success("Merged with identical existing clip")
            }

            clipDao.updateClipTextAndCategory(id, trimmed, cat, now)
            Result.success("Clip updated")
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
        return Pair(duplicatesCount, oldClipsCount)
    }

    suspend fun saveCustomTemplate(
        title: String,
        category: String,
        description: String,
        templateText: String
    ) {
        val dao = templateDao ?: return
        val cleanTitle = title.trim().take(120)
        val cleanBody = templateText.trim().take(20000)
        if (cleanTitle.isBlank() || cleanBody.isBlank()) return
        val now = System.currentTimeMillis()
        dao.upsertTemplate(
            PromptTemplateEntity(
                id = UUID.randomUUID().toString(),
                title = cleanTitle,
                category = category.trim().take(40).ifBlank { "Notes" },
                description = description.trim().take(300),
                templateText = cleanBody,
                createdAtMillis = now,
                updatedAtMillis = now,
                isSynced = false,
                syncedToCloud = false,
                pendingDelete = false
            )
        )
    }

    suspend fun deleteCustomTemplate(id: String) {
        val dao = templateDao ?: return
        dao.softDeleteTemplate(id)
    }

    suspend fun getAllActiveClipsSync(): List<ClipItem> = clipDao.getAllClipsSync()

    suspend fun getAllActiveTemplatesSync(): List<PromptTemplateEntity> =
        templateDao?.getAllActiveTemplatesSync() ?: emptyList()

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
            } catch (_: Exception) {
            }
        }
        prefs.edit { putBoolean("migrated_to_room_v1", true) }
    }

    private fun autoDetectCategory(text: String): String {
        val trimmed = text.trim()
        val sample = trimmed.take(2048)
        val hasExplicitWebScheme = sample.startsWith("http://", ignoreCase = true) ||
            sample.startsWith("https://", ignoreCase = true) ||
            sample.startsWith("www.", ignoreCase = true)
        val isFencedOrJson = sample.contains("```") ||
            (trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
        if (isFencedOrJson) {
            return "Code"
        }
        if (hasExplicitWebScheme) {
            return "Link"
        }
        val looksLikeCode = sample.contains("class ") || sample.contains("fun ") ||
            sample.contains("val ") || sample.contains("var ") ||
            sample.contains("function ") || sample.contains("function(") ||
            sample.contains("def ") || sample.contains("import ") ||
            sample.contains("<html") || sample.contains("<?php")
        if (looksLikeCode) {
            return "Code"
        }
        val urlMatcher = Patterns.WEB_URL.matcher(sample)
        if (urlMatcher.find()) {
            return "Link"
        }
        val emailMatcher = Patterns.EMAIL_ADDRESS.matcher(sample)
        if (emailMatcher.find()) {
            return "Email"
        }
        val phoneMatcher = Patterns.PHONE.matcher(sample.take(64))
        val digitCount = sample.take(64).count { it.isDigit() }
        if (phoneMatcher.find() && digitCount in 7..15 && trimmed.length <= 25) {
            return "Phone"
        }
        if (trimmed.length > 200 || trimmed.contains("\n")) {
            return "Snippet"
        }
        return "Text"
    }

    companion object {
        const val MAX_CLIP_LENGTH = 50_000
        private val ALLOWED_CATEGORIES = setOf("Text", "Link", "Email", "Phone", "Code", "Snippet")
    }
}
