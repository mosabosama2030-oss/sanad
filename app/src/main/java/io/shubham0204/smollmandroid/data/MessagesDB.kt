/*
 * Copyright (C) 2024 Shubham Panchal
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.shubham0204.smollmandroid.data

import android.text.Spanned
import androidx.compose.runtime.Stable
import androidx.core.text.toSpanned
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import io.shubham0204.smollmandroid.ui.screens.chat.MessageSegment
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
@Entity(
    tableName = "ChatMessage",
    indices = [Index("chatId"), Index(value = ["uid"], unique = true)],
)
@Stable
data class ChatMessage(
    @PrimaryKey(autoGenerate = true) var id: Long = 0,
    var chatId: Long = 0,
    var message: String = "",
    var isUserMessage: Boolean = false,
    /**
     * When the message was written, in epoch milliseconds. Zero means the row predates this column,
     * so its time is unknown. Nothing invents a time for those: an unknown date is honest, a made-up
     * one is a lie the memory store would repeat back to him later.
     */
    // Field order is load-bearing: ALTER TABLE ADD COLUMN appends, so a database migrated from
    // version 3 holds its columns in v3's order followed by createdAt and then uid. That matches
    // this declaration only while these two stay last. Reorder them and the migration breaks on
    // his phone and not in the build.
    @ColumnInfo(defaultValue = "0")
    var createdAt: Long = 0L,
    /**
     * A stable identity for the message. Anything outside this table that points at a message (the
     * memory store, a summary, a citation) points at the uid and never at [id]: [id] is storage-local
     * and is reassigned on import, export and restore.
     */
    @ColumnInfo(defaultValue = "")
    var uid: String = UUID.randomUUID().toString(),
    @Ignore var renderedMessage: Spanned = "".toSpanned(),
    @Ignore var renderedSegments: List<MessageSegment> = emptyList(),
)

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM ChatMessage WHERE chatId = :chatId ORDER BY id ASC")
    fun getMessages(chatId: Long): Flow<List<ChatMessage>>

    @Query("SELECT * FROM ChatMessage WHERE chatId = :chatId ORDER BY id ASC")
    suspend fun getMessagesForModel(chatId: Long): List<ChatMessage>

    /**
     * One page of the message table, newest first. The whole table never comes back in one call:
     * at 200k messages that is 4.9 MB and 137 ms, and it grows with every conversation he has.
     */
    @Query("SELECT * FROM ChatMessage ORDER BY id DESC LIMIT :limit OFFSET :offset")
    suspend fun getMessagesPage(limit: Int, offset: Int): List<ChatMessage>

    @Query("SELECT COUNT(*) FROM ChatMessage") suspend fun countMessages(): Long

    @Query("SELECT * FROM ChatMessage WHERE uid = :uid LIMIT 1")
    suspend fun getMessageByUid(uid: String): ChatMessage?

    /** Returns the new row id, because the caller has to be able to point at what it just wrote. */
    @Insert
    suspend fun insertMessage(message: ChatMessage): Long

    @Insert suspend fun insertMessages(messages: List<ChatMessage>): List<Long>

    @Query("DELETE FROM ChatMessage WHERE chatId = :chatId")
    suspend fun deleteMessages(chatId: Long)

    /** Messages of every chat in a folder, so deleting a folder does not leave them behind. */
    @Query("DELETE FROM ChatMessage WHERE chatId IN (SELECT id FROM Chat WHERE folderId = :folderId)")
    suspend fun deleteMessagesInFolder(folderId: Long)

    /** Read before deleting: memory is keyed by the uid, and after the delete there is nothing to ask. */
    @Query("SELECT uid FROM ChatMessage WHERE id = :id") suspend fun uidOf(id: Long): String?

    @Query("DELETE FROM ChatMessage WHERE id = :messageId")
    suspend fun deleteMessage(messageId: Long)
}
