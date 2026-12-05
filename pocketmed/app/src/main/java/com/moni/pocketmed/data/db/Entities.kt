package com.moni.pocketmed.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Title is stored encrypted (CryptoBox). */
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "title_enc") val titleEnc: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val pinned: Boolean = false,
    @ColumnInfo(name = "model_id") val modelId: String? = null,
)

/** Text is stored encrypted (CryptoBox). attachment_ids is a comma-separated list. */
@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(
        entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversation_id"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("conversation_id")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    val role: String,
    @ColumnInfo(name = "text_enc") val textEnc: String,
    @ColumnInfo(name = "attachment_ids") val attachmentIds: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val status: String = "done",
    /** JSON with measured generation stats (TTFT, tokens/s, backend), when known. */
    @ColumnInfo(name = "stats_json") val statsJson: String? = null,
)

@Entity(
    tableName = "attachments",
    foreignKeys = [ForeignKey(
        entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversation_id"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("conversation_id")],
)
data class AttachmentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    val kind: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    val mime: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    /** JSON-encoded ProcessedAttachment payload (file paths are inside the app sandbox). */
    val payload: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)
