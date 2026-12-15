package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipDao {
    @Query("SELECT * FROM clips WHERE pendingDelete = 0 ORDER BY isPinned DESC, timestamp DESC")
    fun getAllClips(): Flow<List<ClipItem>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertClip(clip: ClipItem): Long

    @Update
    suspend fun updateClip(clip: ClipItem)

    @Query("SELECT * FROM clips WHERE text = :text AND pendingDelete = 0 LIMIT 1")
    suspend fun getClipByText(text: String): ClipItem?

    @Query("SELECT * FROM clips WHERE text = :text LIMIT 1")
    suspend fun getClipByTextAny(text: String): ClipItem?

    @Query("SELECT * FROM clips WHERE id = :id LIMIT 1")
    suspend fun getClipById(id: Int): ClipItem?

    @Query("SELECT * FROM clips WHERE cloudId = :cloudId LIMIT 1")
    suspend fun getClipByCloudId(cloudId: String): ClipItem?

    @Query("SELECT * FROM clips WHERE pendingDelete = 0")
    suspend fun getAllClipsSync(): List<ClipItem>

    @Query("UPDATE clips SET pendingDelete = 1, isSynced = 0 WHERE timestamp < :timestamp AND isPinned = 0 AND pendingDelete = 0")
    suspend fun softDeleteClipsOlderThan(timestamp: Long): Int

    @Query("UPDATE clips SET pendingDelete = 1, isSynced = 0 WHERE id = :id")
    suspend fun softDeleteClipById(id: Int)

    @Query("UPDATE clips SET pendingDelete = 1, isSynced = 0 WHERE pendingDelete = 0")
    suspend fun softDeleteAllClips()

    @Query("UPDATE clips SET pendingDelete = 1, isSynced = 0 WHERE isPinned = 0 AND pendingDelete = 0")
    suspend fun softDeleteAllUnpinnedClips()

    @Query("DELETE FROM clips WHERE id = :id")
    suspend fun deleteClipById(id: Int)

    @Query("DELETE FROM clips WHERE id IN (:ids)")
    suspend fun hardDeleteClipsByIds(ids: List<Int>)

    @Query("DELETE FROM clips")
    suspend fun hardDeleteAllClips()

    @Query("UPDATE clips SET isPinned = :isPinned, timestamp = :timestamp, isSynced = 0 WHERE id = :id")
    suspend fun updatePinnedStatus(id: Int, isPinned: Boolean, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE clips SET category = :category, isSynced = 0 WHERE id = :id")
    suspend fun updateCategory(id: Int, category: String)

    @Query("UPDATE clips SET text = :text, category = :category, timestamp = :timestamp, isSynced = 0 WHERE id = :id")
    suspend fun updateClipTextAndCategory(id: Int, text: String, category: String, timestamp: Long = System.currentTimeMillis())

    @Query("SELECT * FROM clips WHERE isSynced = 0 AND pendingDelete = 0")
    suspend fun getUnsyncedClips(): List<ClipItem>

    @Query("SELECT * FROM clips WHERE pendingDelete = 1")
    suspend fun getPendingDeleteClips(): List<ClipItem>

    @Query("UPDATE clips SET isSynced = 1, syncedToCloud = 1 WHERE id IN (:ids)")
    suspend fun markAsSynced(ids: List<Int>)

    @Query("UPDATE clips SET isSynced = 0, syncedToCloud = 0")
    suspend fun markAllUnsyncedForAccountSwitch()

    @Query("SELECT COUNT(*) FROM clips WHERE pendingDelete = 0")
    suspend fun getActiveClipCountSync(): Int

    @Query("SELECT (SELECT COUNT(*) FROM clips WHERE isSynced = 0 OR pendingDelete = 1) + (SELECT COUNT(*) FROM prompt_templates WHERE isSynced = 0 OR pendingDelete = 1)")
    fun getUnsyncedCountFlow(): Flow<Int>
}

@Dao
interface PromptTemplateDao {
    @Query("SELECT * FROM prompt_templates WHERE pendingDelete = 0 ORDER BY updatedAtMillis DESC")
    fun getAllTemplates(): Flow<List<PromptTemplateEntity>>

    @Query("SELECT * FROM prompt_templates WHERE pendingDelete = 0 ORDER BY updatedAtMillis DESC")
    suspend fun getAllActiveTemplatesSync(): List<PromptTemplateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTemplate(template: PromptTemplateEntity)

    @Query("SELECT * FROM prompt_templates WHERE id = :id LIMIT 1")
    suspend fun getTemplateById(id: String): PromptTemplateEntity?

    @Query("UPDATE prompt_templates SET pendingDelete = 1, isSynced = 0 WHERE id = :id")
    suspend fun softDeleteTemplate(id: String)

    @Query("DELETE FROM prompt_templates WHERE id IN (:ids)")
    suspend fun hardDeleteTemplatesByIds(ids: List<String>)

    @Query("SELECT * FROM prompt_templates WHERE isSynced = 0 AND pendingDelete = 0")
    suspend fun getUnsyncedTemplates(): List<PromptTemplateEntity>

    @Query("SELECT * FROM prompt_templates WHERE pendingDelete = 1")
    suspend fun getPendingDeleteTemplates(): List<PromptTemplateEntity>

    @Query("UPDATE prompt_templates SET isSynced = 1, syncedToCloud = 1 WHERE id IN (:ids)")
    suspend fun markTemplatesSynced(ids: List<String>)

    @Query("UPDATE prompt_templates SET isSynced = 0, syncedToCloud = 0")
    suspend fun markAllTemplatesUnsyncedForAccountSwitch()

    @Query("DELETE FROM prompt_templates")
    suspend fun hardDeleteAllTemplates()

    @Query("SELECT COUNT(*) FROM prompt_templates WHERE pendingDelete = 0")
    suspend fun getActiveTemplateCountSync(): Int

    @Query("SELECT COUNT(*) FROM prompt_templates")
    suspend fun getTemplateCountSync(): Int
}
