package com.moni.pocketmed.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY pinned DESC, updated_at DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun get(id: String): ConversationEntity?

    @Upsert
    suspend fun upsert(c: ConversationEntity)

    @Query("UPDATE conversations SET title_enc = :titleEnc WHERE id = :id")
    suspend fun rename(id: String, titleEnc: String)

    @Query("UPDATE conversations SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean)

    @Query("UPDATE conversations SET updated_at = :t WHERE id = :id")
    suspend fun touch(id: String, t: Long)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM conversations")
    suspend fun deleteAll()
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversation_id = :cid ORDER BY created_at ASC")
    fun observe(cid: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversation_id = :cid ORDER BY created_at ASC")
    suspend fun list(cid: String): List<MessageEntity>

    @Query("SELECT * FROM messages")
    suspend fun listAll(): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(m: MessageEntity)

    @Query("DELETE FROM messages WHERE conversation_id = :cid AND created_at >= :from")
    suspend fun deleteFrom(cid: String, from: Long)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachments ORDER BY created_at DESC")
    fun observeAll(): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE conversation_id = :cid ORDER BY created_at DESC")
    fun observeFor(cid: String): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE id IN (:ids)")
    suspend fun byIds(ids: List<String>): List<AttachmentEntity>

    @Query("SELECT * FROM attachments WHERE conversation_id = :cid")
    suspend fun listFor(cid: String): List<AttachmentEntity>

    @Query("SELECT * FROM attachments")
    suspend fun listAll(): List<AttachmentEntity>

    @Upsert
    suspend fun upsert(a: AttachmentEntity)

    @Query("UPDATE attachments SET display_name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String)

    @Query("DELETE FROM attachments WHERE id = :id")
    suspend fun delete(id: String)
}
