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

import io.shubham0204.smollmandroid.data.Chat
import kotlinx.serialization.Serializable
import java.util.Date

@Serializable
data class ImportExportChatDTO(
    var name: String,
    val systemPrompt: String,
    var minP: Float = 0.1f,
    var temperature: Float = 0.8f,
    var nThreads: Int = 4,
    var useMmap: Boolean = true,
    var useMlock: Boolean = false,
    var nGpuLayers: Int = 0,
    var enableCpuInference: Boolean = true,
    var contextSize: Int = 0,
    var contextSizeConsumed: Int = 0,
    var chatTemplate: String = "",
    var isTask: Boolean = false,
    /**
     * The chat's own dates, in epoch milliseconds, and the folder it lived in.
     *
     * All three were missing, so an imported chat claimed it was created today and landed in no
     * folder. They default to zero so a file written by an older build still parses; zero means
     * "the file did not carry it", and only then does the import fall back to the current time.
     */
    var dateCreated: Long = 0L,
    var dateUsed: Long = 0L,
    var folderId: Long = -1L,
    var messages: List<ImportExportChatMessageDTO> = emptyList(),
)

fun Chat.toImportExportChatDTO(): ImportExportChatDTO {
    return ImportExportChatDTO(
        name = name,
        systemPrompt = systemPrompt,
        minP = minP,
        temperature = temperature,
        nThreads = nThreads,
        useMmap = useMmap,
        useMlock = useMlock,
        nGpuLayers = nGpuLayers,
        enableCpuInference = enableCpuInference,
        contextSize = contextSize,
        contextSizeConsumed = contextSizeConsumed,
        chatTemplate = chatTemplate,
        isTask = isTask,
        dateCreated = dateCreated.time,
        dateUsed = dateUsed.time,
        folderId = folderId,
        messages = emptyList(),
    )
}

fun ImportExportChatDTO.toChat(): Chat {
    val now = Date()
    return Chat(
        name = name,
        systemPrompt = systemPrompt,
        minP = minP,
        temperature = temperature,
        nThreads = nThreads,
        useMmap = useMmap,
        useMlock = useMlock,
        nGpuLayers = nGpuLayers,
        enableCpuInference = enableCpuInference,
        contextSize = contextSize,
        contextSizeConsumed = contextSizeConsumed,
        chatTemplate = chatTemplate,
        isTask = isTask,
        dateCreated = if (dateCreated > 0L) Date(dateCreated) else now,
        dateUsed = if (dateUsed > 0L) Date(dateUsed) else now,
        folderId = folderId,
    )
}
