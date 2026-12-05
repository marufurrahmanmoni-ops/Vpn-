package com.moni.pocketmed.data

import com.moni.pocketmed.attach.AttachmentProcessor
import com.moni.pocketmed.attach.ProcessedAttachment
import com.moni.pocketmed.core.security.CryptoBox
import com.moni.pocketmed.data.db.AppDatabase
import com.moni.pocketmed.data.db.AttachmentEntity
import com.moni.pocketmed.data.db.ConversationEntity
import com.moni.pocketmed.data.db.MessageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.util.UUID

data class ConversationSummary(val id: String, val title: String, val updatedAt: Long, val pinned: Boolean)

data class ChatMessage(
    val id: String,
    val conversationId: String,
    val fromUser: Boolean,
    val text: String,
    val attachmentIds: List<String>,
    val createdAt: Long,
    val status: String,
    val statsJson: String?,
)

data class StoredAttachment(val conversationId: String, val createdAt: Long, val data: ProcessedAttachment)

class ChatRepository(
    private val db: AppDatabase,
    private val crypto: CryptoBox,
    private val files: AttachmentProcessor,
) {
    private val json = Json { ignoreUnknownKeys = true }

    val conversations: Flow<List<ConversationSummary>> = db.conversations().observeAll().map { list ->
        list.map { ConversationSummary(it.id, crypto.decrypt(it.titleEnc), it.updatedAt, it.pinned) }
    }.flowOn(Dispatchers.Default)

    fun messages(cid: String): Flow<List<ChatMessage>> =
        db.messages().observe(cid).map { l -> l.map { it.toModel() } }.flowOn(Dispatchers.Default)

    suspend fun messageList(cid: String): List<ChatMessage> = db.messages().list(cid).map { it.toModel() }

    private fun MessageEntity.toModel() = ChatMessage(
        id, conversationId, role == ROLE_USER, crypto.decrypt(textEnc),
        attachmentIds.split(',').filter { it.isNotBlank() }, createdAt, status, statsJson,
    )

    suspend fun createConversation(title: String, modelId: String?): String {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        db.conversations().upsert(ConversationEntity(id, crypto.encrypt(title), now, now, false, modelId))
        return id
    }

    suspend fun rename(id: String, title: String) = db.conversations().rename(id, crypto.encrypt(title.trim().ifBlank { "Untitled" }))
    suspend fun setPinned(id: String, pinned: Boolean) = db.conversations().setPinned(id, pinned)
    suspend fun title(id: String): String? = db.conversations().get(id)?.let { crypto.decrypt(it.titleEnc) }

    suspend fun deleteConversation(id: String) {
        db.attachments().listFor(id).forEach { files.delete(decode(it)) }
        db.conversations().delete(id)
    }

    suspend fun saveMessage(m: ChatMessage) {
        db.messages().upsert(
            MessageEntity(
                m.id, m.conversationId, if (m.fromUser) ROLE_USER else ROLE_MODEL, crypto.encrypt(m.text),
                m.attachmentIds.joinToString(","), m.createdAt, m.status, m.statsJson,
            )
        )
        db.conversations().touch(m.conversationId, System.currentTimeMillis())
    }

    /** Deletes [fromCreatedAt] and everything after it (edit / regenerate). */
    suspend fun truncateFrom(cid: String, fromCreatedAt: Long) = db.messages().deleteFrom(cid, fromCreatedAt)

    // ---- attachments ----

    suspend fun saveAttachment(cid: String, a: ProcessedAttachment) {
        db.attachments().upsert(
            AttachmentEntity(a.id, cid, a.kind.name, a.displayName, a.mime, a.sizeBytes,
                json.encodeToString(ProcessedAttachment.serializer(), a), System.currentTimeMillis())
        )
    }

    suspend fun attachments(ids: List<String>): List<ProcessedAttachment> =
        if (ids.isEmpty()) emptyList() else db.attachments().byIds(ids).map { decode(it) }.sortedBy { ids.indexOf(it.id) }

    val allAttachments: Flow<List<StoredAttachment>> = db.attachments().observeAll().map { l ->
        l.map { StoredAttachment(it.conversationId, it.createdAt, decode(it)) }
    }.flowOn(Dispatchers.Default)

    fun attachmentsFor(cid: String): Flow<List<ProcessedAttachment>> =
        db.attachments().observeFor(cid).map { l -> l.map { decode(it) } }.flowOn(Dispatchers.Default)

    suspend fun renameAttachment(id: String, name: String) {
        val e = db.attachments().byIds(listOf(id)).firstOrNull() ?: return
        val a = decode(e).copy(displayName = name)
        db.attachments().upsert(e.copy(displayName = name, payload = json.encodeToString(ProcessedAttachment.serializer(), a)))
    }

    suspend fun deleteAttachment(id: String) {
        db.attachments().byIds(listOf(id)).firstOrNull()?.let { files.delete(decode(it)) }
        db.attachments().delete(id)
    }

    suspend fun cleanupOrphanFiles() {
        files.cleanupOrphans(db.attachments().listAll().map { it.id }.toSet())
    }

    suspend fun deleteEverything() {
        db.conversations().deleteAll()
        files.root.deleteRecursively()
        files.root.mkdirs()
    }

    private fun decode(e: AttachmentEntity) = json.decodeFromString(ProcessedAttachment.serializer(), e.payload)

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_MODEL = "model"
    }
}
