/*
 * Copyright (C) 2026 Shubham Panchal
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

package io.shubham0204.smollmandroid.data.dto

import io.shubham0204.smollmandroid.data.ChatMessage
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class ImportExportChatMessageDTO(
    var message: String = "",
    var isUserMessage: Boolean = false,
    /** When it was written, in epoch milliseconds. Zero means the file did not carry it. */
    var createdAt: Long = 0L,
    /**
     * The message's stable identity. This is what a stored reference points at, so it travels with
     * the message through export and import while the row id does not.
     */
    var uid: String = "",
)

fun ChatMessage.toImportExportChatMessageDTO(): ImportExportChatMessageDTO {
    return ImportExportChatMessageDTO(
        message = message,
        isUserMessage = isUserMessage,
        createdAt = createdAt,
        uid = uid,
    )
}

fun ImportExportChatMessageDTO.toChatMessage(chatId: Long): ChatMessage {
    return ChatMessage(
        id = 0L,
        chatId = chatId,
        message = message,
        isUserMessage = isUserMessage,
        createdAt = createdAt,
        uid = uid.ifBlank { UUID.randomUUID().toString() },
    )
}
