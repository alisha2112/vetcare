package com.alisha2112.vetcare.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Запис журналу (схема v4).
 *
 * [ownerId] — userId облікового запису; NULL лише у записів,
 * створених до впровадження облікових записів (не показуються,
 * доки користувач явно не прив'яже їх до свого акаунта).
 *
 * [note] зберігається як шифротекст `v1:` при [noteEncrypted] = true;
 * false лише у старих записів до завершення міграції шифрування.
 */
@Entity(
    tableName = "observations",
    indices = [
        Index(value = ["owner_id"]),
        Index(value = ["client_event_id"], unique = true)
    ]
)
data class ObservationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(name = "pet_name")
    val petName: String,

    val type: String,

    val value: Double,

    val note: String,

    @ColumnInfo(name = "recorded_at")
    val recordedAt: String,

    val latitude: Double? = null,

    val longitude: Double? = null,

    @ColumnInfo(name = "photo_path")
    val photoPath: String? = null,

    @ColumnInfo(name = "owner_id")
    val ownerId: Long? = null,

    @ColumnInfo(name = "note_encrypted", defaultValue = "0")
    val noteEncrypted: Boolean = false,

    @ColumnInfo(name = "client_event_id")
    val clientEventId: String? = null
)
