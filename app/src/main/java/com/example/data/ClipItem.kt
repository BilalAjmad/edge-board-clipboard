package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "clips",
    indices = [
        Index(value = ["text"], unique = true),
        Index(value = ["isPinned", "timestamp"])
    ]
)
data class ClipItem(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isPinned: Boolean = false,
    val category: String = "Text",
    val isSynced: Boolean = false,
    val cloudId: String = UUID.randomUUID().toString(),
    val pendingDelete: Boolean = false,
    val syncedToCloud: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis()
)
