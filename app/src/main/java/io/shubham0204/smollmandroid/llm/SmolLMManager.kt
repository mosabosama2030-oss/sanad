/*
 * Copyright (C) 2025 Shubham Panchal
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

package io.shubham0204.smollmandroid.llm

import android.util.Log
import io.shubham0204.smollm.SmolLM
import io.shubham0204.smollmandroid.data.AppDB
import io.shubham0204.smollmandroid.data.Chat
import io.shubham0204.smollmandroid.data.ChatMessage
import io.shubham0204.smollmandroid.data.SANAD_KEEP_RECENT_MESSAGES
import io.shubham0204.smollmandroid.data.SANAD_SUMMARY_INSTRUCTION
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.annotation.Single
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

private const val LOGTAG = "[SmolLMManager-Kt]"

/** How much of the older conversation is handed to the model for the recap, in characters. */
private const val MAX_SUMMARY_INPUT_CHARS = 2000
private val LOGD: (String) -> Unit = { Log.d(LOGTAG, it) }

@Single
class SmolLMManager(private val appDB: AppDB) {
    private val instance = SmolLM()

    // Local search over everything the user already wrote (L4). Built lazily, on the phone only.
    private val localSearch = LocalSearch(appDB)

    // The few things the model should not guess: arithmetic, the clock, and what was said before.
    private val toolRunner = ToolRunner(localSearch)

    // Use ReentrantLock for thread-safe state management without suspending
    private val stateLock = ReentrantLock()

    @Volatile
    private var responseGenerationJob: Job? = null

    @Volatile
    private var modelInitJob: Job? = null

    @Volatile
    private var chat: Chat? = null

    // Recaps written by the model itself, keyed by chat and by how many older messages they
    // cover, so the same recap is never generated twice in one session.
    private val summaries = java.util.concurrent.ConcurrentHashMap<String, String>()

    // Use java.util.concurrent.atomic for better thread safety
    val isInstanceLoaded = AtomicBoolean(false)

    @Volatile
    var isInferenceOn = false
        private set

    data class SmolLMResponse(
        val response: String,
        val generationSpeed: Float,
        val generationTimeSecs: Int,
        val contextLengthUsed: Int,
        val usedJinjaTemplate: Boolean = true,
        val timeToFirstTokenSecs: Float = 0f,
    )

    fun load(
        chat: Chat,
        modelPath: String,
        params: SmolLM.InferenceParams = SmolLM.InferenceParams(),
        onError: (Exception) -> Unit,
        onSuccess: () -> Unit,
    ) {
        stateLock.withLock {
            // Cancel any existing load operation
            modelInitJob?.cancel()

            try {
                this.chat = chat
                modelInitJob = CoroutineScope(Dispatchers.Default).launch {
                    try {
                        instance.load(modelPath, params)
                        LOGD("Model loaded")

                        // Keep the last few turns verbatim and fold everything older into one
                        // short note, so a long chat never fills the context with stale text.
                        val storedMessages =
                            if (chat.isTask) {
                                emptyList()
                            } else {
                                appDB.getMessagesForModel(chat.id)
                            }
                        val keptMessages =
                            if (storedMessages.size > SANAD_KEEP_RECENT_MESSAGES) {
                                storedMessages.takeLast(SANAD_KEEP_RECENT_MESSAGES)
                            } else {
                                storedMessages
                            }
                        val earlierMessages = storedMessages.dropLast(keptMessages.size)
                        // A recap the model writes itself, instead of a digest of quoted lines.
                        // Costs one short generation the first time a long chat is opened, and is
                        // cached for the rest of the session.
                        val earlierNote =
                            if (earlierMessages.isEmpty()) {
                                ""
                            } else {
                                summarizeEarlier(chat.id, earlierMessages)
                            }
                        val systemPrompt =
                            listOf(chat.systemPrompt, earlierNote)
                                .filter { it.isNotBlank() }
                                .joinToString("\n\n")

                        if (systemPrompt.isNotEmpty()) {
                            instance.addSystemPrompt(systemPrompt)
                            LOGD("System prompt added")
                        }

                        keptMessages.forEach { message ->
                            if (message.isUserMessage) {
                                instance.addUserMessage(message.message)
                                LOGD("User message added: ${message.message}")
                            } else {
                                instance.addAssistantMessage(message.message)
                                LOGD("Assistant message added: ${message.message}")
                            }
                        }

                        withContext(Dispatchers.Main) {
                            isInstanceLoaded.set(true)
                            onSuccess()
                        }
                    } catch (e: CancellationException) {
                        LOGD("Model loading cancelled")
                        throw e
                    } catch (e: Exception) {
                        LOGD("Error loading model: ${e.message}")
                        withContext(Dispatchers.Main) {
                            onError(e)
                        }
                    }
                }
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    /**
     * Asks the model to write the recap that stands in for the turns that no longer fit in the
     * context window. The recap is generated with the same loaded model, in a clean context, and
     * the conversation is restored afterwards. If generation fails for any reason the plain digest
     * is used instead, so a long chat always gets continuity rather than an error.
     */
    private fun summarizeEarlier(chatId: Long, earlierMessages: List<ChatMessage>): String {
        val cacheKey = "$chatId:${earlierMessages.size}"
        summaries[cacheKey]?.let { return it }
        val transcript =
            earlierMessages.joinToString("\n") { message ->
                (if (message.isUserMessage) "المستخدم: " else "سند: ") + message.message.trim()
            }
        val fallback = buildEarlierContextNote(earlierMessages)
        return try {
            instance.clearMessages()
            instance.addSystemPrompt(SANAD_SUMMARY_INSTRUCTION)
            val summary = instance.getResponse(transcript.takeLast(MAX_SUMMARY_INPUT_CHARS)).trim()
            instance.clearMessages()
            if (summary.isBlank()) {
                fallback
            } else {
                val note = "ملخص اللي فات من المحادثة (كتبه الموديل):\n" + summary
                summaries[cacheKey] = note
                note
            }
        } catch (e: Exception) {
            LOGD("Summary generation failed, falling back to the digest: ${e.message}")
            try {
                instance.clearMessages()
            } catch (ignored: Exception) {
                LOGD("Could not clear the context after a failed summary")
            }
            fallback
        }
    }

    /**
     * Builds the short note that stands in for the turns that no longer fit in the context window.
     * It only reuses text the user or the model already produced, so nothing is invented.
     */
    private fun buildEarlierContextNote(earlierMessages: List<ChatMessage>): String {
        val firstUserMessage = earlierMessages.firstOrNull { it.isUserMessage }?.message
        val lastEarlierMessage = earlierMessages.lastOrNull()?.message
        val note = StringBuilder()
        note.append("سياق من أول المحادثة (")
        note.append(earlierMessages.size)
        note.append(" رسالة سابقة، ملخصة):")
        if (!firstUserMessage.isNullOrBlank()) {
            note.append(" الموضوع بدأ بـ \"")
            note.append(firstUserMessage.trim().take(160))
            note.append("\".")
        }
        if (!lastEarlierMessage.isNullOrBlank()) {
            note.append(" آخر نقطة قبل الجزء الحالي: \"")
            note.append(lastEarlierMessage.trim().take(200))
            note.append("\".")
        }
        return note.toString()
    }

    fun unload() {
        stateLock.withLock {
            // Cancel jobs
            responseGenerationJob.safeCancelJobIfActive()
            modelInitJob.safeCancelJobIfActive()

            isInstanceLoaded.set(false)
            chat = null

            // Close synchronously to prevent race with subsequent load()
            try {
                instance.close()
            } catch (e: Exception) {
                LOGD("Error closing instance: ${e.message}")
            }
        }
    }

    @OptIn(FlowPreview::class)
    fun getResponse(
        query: String,
        responseTransform: (String) -> String,
        onPartialResponseGenerated: (String) -> Unit,
        onSuccess: (SmolLMResponse) -> Unit,
        onCancelled: () -> Unit,
        onError: (Exception) -> Unit,
    ) {
        stateLock.withLock {
            // Check if model is loaded
            if (!isInstanceLoaded.get()) {
                onError(IllegalStateException("Model not loaded"))
                return
            }

            // Cancel any existing response generation
            responseGenerationJob?.cancel()

            responseGenerationJob = CoroutineScope(Dispatchers.Default).launch {
                try {
                    isInferenceOn = true

                    // Bring back what was said before about this question, if anything matches.
                    // The note goes in as a system message right before the question, so the
                    // model gets facts from the user's own words instead of guessing.
                    runCatching {
                        val currentChat = chat
                        val recent =
                            if (currentChat == null) {
                                emptySet()
                            } else {
                                appDB
                                    .getMessagesForModel(currentChat.id)
                                    .takeLast(SANAD_KEEP_RECENT_MESSAGES)
                                    .map { it.id }
                                    .toSet()
                            }
                        localSearch.ensureIndexed()
                        val note = toolRunner.run(query, recent)
                        if (note.isNotBlank()) {
                            instance.addSystemPrompt(note)
                            LOGD("Tool note added")
                        }
                    }.onFailure { LOGD("Recall skipped: ${it.message}") }

                    val responseBuilder = StringBuilder()
                    var lastDispatchedResponse = ""

                    val duration = measureTime {
                        instance
                            .getResponseAsFlow(query)
                            .map { piece ->
                                responseBuilder.append(piece)
                                responseBuilder.toString()
                            }
                            .sample(50.milliseconds)
                            .collect { sampledResponse ->
                                lastDispatchedResponse = sampledResponse
                                withContext(Dispatchers.Main) {
                                    onPartialResponseGenerated(sampledResponse)
                                }
                            }
                    }

                    var response = responseBuilder.toString()
                    if (response.isNotEmpty() && response != lastDispatchedResponse) {
                        withContext(Dispatchers.Main) {
                            onPartialResponseGenerated(response)
                        }
                    }

                    response = responseTransform(response)

                    // Thread-safe access to chat
                    val currentChat = stateLock.withLock { chat }

                    if (currentChat != null) {
                        // Add response to database
                        appDB.addAssistantMessage(currentChat.id, response)
                    }

                    withContext(Dispatchers.Main) {
                        isInferenceOn = false
                        onSuccess(
                            SmolLMResponse(
                                response = response,
                                generationSpeed = instance.getResponseGenerationSpeed(),
                                generationTimeSecs = duration.inWholeSeconds.toInt(),
                                contextLengthUsed = instance.getContextLengthUsed(),
                                usedJinjaTemplate = instance.usedJinjaTemplate,
                                timeToFirstTokenSecs = instance.getTimeToFirstToken(),
                            )
                        )
                    }
                } catch (e: CancellationException) {
                    isInferenceOn = false
                    withContext(Dispatchers.Main) {
                        onCancelled()
                    }
                } catch (e: Exception) {
                    isInferenceOn = false
                    withContext(Dispatchers.Main) {
                        onError(e)
                    }
                }
            }
        }
    }

    private val BENCH_PROMPT_PROCESSING_TOKENS = 512
    private val BENCH_TOKEN_GENERATION_TOKENS = 128
    private val BENCH_SEQUENCE = 1
    private val BENCH_REPETITION = 3

    fun benchmark(onResult: (String) -> Unit) {
        CoroutineScope(Dispatchers.Default).launch {
            val result = instance.benchModel(
                BENCH_PROMPT_PROCESSING_TOKENS,
                BENCH_TOKEN_GENERATION_TOKENS,
                BENCH_SEQUENCE,
                BENCH_REPETITION
            )
            withContext(Dispatchers.Main) {
                onResult(result)
            }
        }
    }

    fun stopResponseGeneration() {
        stateLock.withLock {
            responseGenerationJob.safeCancelJobIfActive()
            isInferenceOn = false
        }
    }

    private fun Job?.safeCancelJobIfActive() {
        this?.cancel()
    }
}
