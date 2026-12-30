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

package io.shubham0204.smollmandroid.ui.screens.chat

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityManager.MemoryInfo
import android.content.Context
import android.net.Uri
import android.text.Spanned
import android.util.Log
import android.util.LruCache
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.shubham0204.smollm.SmolLM
import io.shubham0204.smollmandroid.R
import io.shubham0204.smollmandroid.data.AppDB
import io.shubham0204.smollmandroid.data.Chat
import io.shubham0204.smollmandroid.data.ChatMessage
import io.shubham0204.smollmandroid.data.Folder
import io.shubham0204.smollmandroid.data.GlobalChatSettings
import io.shubham0204.smollmandroid.data.LLMModel
import io.shubham0204.smollmandroid.data.SANAD_REPEAT_LAST_N
import io.shubham0204.smollmandroid.data.SANAD_REPEAT_PENALTY
import io.shubham0204.smollmandroid.data.SANAD_TOP_P
import io.shubham0204.smollmandroid.data.SharedPrefStore
import io.shubham0204.smollmandroid.data.SystemPrompt
import io.shubham0204.smollmandroid.data.SystemPromptsStore
import io.shubham0204.smollmandroid.data.Task
import io.shubham0204.smollmandroid.llm.ModelsRepository
import io.shubham0204.smollmandroid.llm.SmolLMManager
import io.shubham0204.smollmandroid.data.DEFAULT_ENGINE_MODE
import io.shubham0204.smollmandroid.data.KEY_ENGINE_MODE
import io.shubham0204.smollmandroid.engine.ContextRules
import io.shubham0204.smollmandroid.engine.CorpusLoader
import io.shubham0204.smollmandroid.engine.DialogueState
import io.shubham0204.smollmandroid.engine.FactsLoader
import io.shubham0204.smollmandroid.engine.ReplyKind
import io.shubham0204.smollmandroid.engine.SanadEngine
import io.shubham0204.smollmandroid.llm.speech2text.AudioTranscriptionService
import io.shubham0204.smollmandroid.services.ImportExportChatService
import io.shubham0204.smollmandroid.ui.components.createAlertDialog
import io.shubham0204.smollmandroid.ui.screens.manage_asr.SETTING_DEF_VALUE_SPEECH2TEXT_CURR_MODEL_NAME
import io.shubham0204.smollmandroid.ui.screens.manage_asr.SETTING_DEF_VALUE_SPEECH2_TEXT_ENABLED
import io.shubham0204.smollmandroid.ui.screens.manage_asr.SETTING_KEY_SPEECH2TEXT_CURR_MODEL_NAME
import io.shubham0204.smollmandroid.ui.screens.manage_asr.SETTING_KEY_SPEECH2TEXT_ENABLED
import io.shubham0204.smollmandroid.ui.screens.manage_asr.availableASRModels
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import io.shubham0204.smollmandroid.memory.MemoryBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.koin.android.annotation.KoinViewModel
import java.util.Date
import kotlin.math.pow

private const val LOGTAG = "[SmolLMAndroid-Kt]"
private val LOGD: (String) -> Unit = { Log.d(LOGTAG, it) }

private val findThinkHtmlBlockRegex = Regex("<blockquote><i><h6>[\\s\\S]*?</i></h6></blockquote>")
internal fun String.stripThinkingForClipboard() = findThinkHtmlBlockRegex.replace(this, "").trim()

sealed class ChatScreenUIEvent {
    sealed class ChatEvents {
        data class UpdateChatModel(val model: LLMModel) : ChatScreenUIEvent()

        data object LoadChatModel : ChatScreenUIEvent()

        data class DeleteModel(val model: LLMModel) : ChatScreenUIEvent()

        data class SendUserQuery(val query: String) : ChatScreenUIEvent()

        data object StopGeneration : ChatScreenUIEvent()

        data class OnTaskSelected(val task: Task) : ChatScreenUIEvent()

        data class OnMessageEdited(
            val chatId: Long,
            val oldMessage: ChatMessage,
            val lastMessage: ChatMessage,
            val newMessageText: String,
        ) : ChatScreenUIEvent()

        data class OnDeleteChat(val chat: Chat) : ChatScreenUIEvent()

        data class OnDeleteChatMessages(val chat: Chat) : ChatScreenUIEvent()

        data object NewChat : ChatScreenUIEvent()

        data class SwitchChat(val chat: Chat) : ChatScreenUIEvent()

        data class UpdateChatSettings(val settings: EditableChatSettings, val existingChat: Chat) :
            ChatScreenUIEvent()

        data class UpdateGlobalChatSettings(val settings: GlobalChatSettings) :
            ChatScreenUIEvent()

        data class StartBenchmark(val onResult: (String) -> Unit) : ChatScreenUIEvent()

        data class StartAudioTranscription(val onLineComplete: (String) -> Unit) :
            ChatScreenUIEvent()

        data object StopAudioTranscription : ChatScreenUIEvent()
    }

    sealed class SystemPromptEvents {
        data class AddSystemPrompt(val name: String, val body: String) : ChatScreenUIEvent()

        data class DeleteSystemPrompt(val id: Long) : ChatScreenUIEvent()
    }

    sealed class FolderEvents {
        data class UpdateChatFolder(val newFolderId: Long) : ChatScreenUIEvent()

        data class AddFolder(val folderName: String) : ChatScreenUIEvent()

        data class UpdateFolder(val folder: Folder) : ChatScreenUIEvent()

        data class DeleteFolder(val folderId: Long) : ChatScreenUIEvent()

        data class DeleteFolderWithChats(val folderId: Long) : ChatScreenUIEvent()

        data class AddChatToFolder(val folderId: Long, val chatId: Long) : ChatScreenUIEvent()
    }

    sealed class DialogEvents {
        data class ToggleChangeFolderDialog(val visible: Boolean) : ChatScreenUIEvent()

        data class ToggleSelectModelListDialog(val visible: Boolean) : ChatScreenUIEvent()

        data class ToggleMoreOptionsPopup(val visible: Boolean) : ChatScreenUIEvent()

        data class ToggleTaskListBottomList(val visible: Boolean) : ChatScreenUIEvent()

        data object ToggleRAMUsageLabel : ChatScreenUIEvent()

        data class ExportChat(val chat: Chat, val jsonFileUri: Uri) : ChatScreenUIEvent()

        data class ImportChat(val jsonFileUri: Uri) : ChatScreenUIEvent()
    }
}

data class AudioTranscriptionUIState(
    val isRecording: Boolean = false,
    val isAvailable: Boolean = false,
)

data class ChatScreenUIState(
    val chat: Chat = Chat(),
    val isGeneratingResponse: Boolean = false,
    val renderedPartialResponse: List<MessageSegment>? = null,
    val modelLoadingState: ChatScreenViewModel.ModelLoadingState =
        ChatScreenViewModel.ModelLoadingState.NOT_LOADED,
    val responseGenerationsSpeed: Float? = null,
    val responseGenerationTimeSecs: Int? = null,
    val timeToFirstTokenSecs: Float? = null,
    val memoryUsage: Pair<Float, Float>? = null,
    val folders: ImmutableList<Folder> = emptyList<Folder>().toImmutableList(),
    val chats: ImmutableList<Chat> = emptyList<Chat>().toImmutableList(),
    val models: ImmutableList<LLMModel> = emptyList<LLMModel>().toImmutableList(),
    val messages: ImmutableList<ChatMessage> = emptyList<ChatMessage>().toImmutableList(),
    val tasks: ImmutableList<Task> = emptyList<Task>().toImmutableList(),
    val systemPrompts: ImmutableList<SystemPrompt> = emptyList<SystemPrompt>().toImmutableList(),
    val globalChatSettings: GlobalChatSettings = GlobalChatSettings(),
    val benchmarkResult: String? = null,
    val audioTranscriptionUIState: AudioTranscriptionUIState = AudioTranscriptionUIState(),
    /** The corpus engine answers instead of a model, so no model file is needed. */
    val engineMode: Boolean = true,
    val showChangeFolderDialog: Boolean = false,
    val showSelectModelListDialog: Boolean = false,
    val showMoreOptionsPopup: Boolean = false,
    val showTasksBottomSheet: Boolean = false,
)

@KoinViewModel
class ChatScreenViewModel(
    val context: Context,
    val appDB: AppDB,
    val modelsRepository: ModelsRepository,
    val smolLMManager: SmolLMManager,
    val audioTranscriptionService: AudioTranscriptionService,
    val mdRenderer: MDRenderer,
    val sharedPrefStore: SharedPrefStore,
    val systemPromptsStore: SystemPromptsStore,
    val importExportChatService: ImportExportChatService,
) : ViewModel() {
    enum class ModelLoadingState {
        NOT_LOADED, // model loading not started
        IN_PROGRESS, // model loading in-progress
        SUCCESS, // model loading finished successfully
        FAILURE, // model loading failed
    }

    private data class RenderedMessageEntry(
        val rawText: String,
        val spanned: Spanned,
        val segments: List<MessageSegment>,
    )

    private val _uiState = MutableStateFlow(initializeUIState())
    val uiState: StateFlow<ChatScreenUIState> = _uiState

    // Cache size of 500 messages (stores rawText, renderedSpanned, and renderedSegments)
    private val renderedMessageCache = LruCache<Long, RenderedMessageEntry>(500)

    // Used to pre-set a value in the query text-field of the chat screen
    // It is set when a query comes from a 'share-text' intent in ChatActivity
    var questionTextDefaultVal: String? = null

    // regex to replace <think> tags with <blockquote>
    // to render them correctly in Markdown
    private val findThinkTagRegex = Regex("<think>(.*?)</think>", RegexOption.DOT_MATCHES_ALL)
    private var activityManager: ActivityManager

    init {
        setupCollectors()
        loadModel()
        activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    }

    /**
     * Load the model for the current chat. If chat is configured with a LLM (i.e. chat.llModelId !=
     * -1), then load the model. If not, show the model list dialog. Once the model is finalized,
     * read the system prompt and user messages from the database and add them to the model.
     */
    fun loadModel(onComplete: (ModelLoadingState) -> Unit = {}) {
        val chat = _uiState.value.chat
        val model =
            if (chat.llmModelId == -1L) null else modelsRepository.getModelFromId(chat.llmModelId)
        if (model == null) {
            // Engine mode answers from the corpus and needs no model file at all. The first screen
            // of an assistant that works offline must not be a dialog asking him to download
            // something for a mode he is not using.
            if (_uiState.value.engineMode) {
                onComplete(ModelLoadingState.SUCCESS)
                return
            }
            if (chat.llmModelId != -1L) {
                val updatedChat = chat.copy(llmModelId = -1L, llmModel = null)
                appDB.updateChat(updatedChat)
                _uiState.update {
                    it.copy(
                        chat = updatedChat,
                        showSelectModelListDialog = true,
                    )
                }
            } else {
                _uiState.update { it.copy(showSelectModelListDialog = true) }
            }
        } else {
            _uiState.update { it.copy(modelLoadingState = ModelLoadingState.IN_PROGRESS) }
            smolLMManager.load(
                chat,
                model.path,
                SmolLM.InferenceParams(
                    minP = chat.minP,
                    temperature = chat.temperature,
                    storeChats = !chat.isTask,
                    contextSize = chat.contextSize.toLong(),
                    chatTemplate = chat.chatTemplate.takeIf { it.isNotBlank() && ("{%" in it || "{{" in it) },
                    numThreads = chat.nThreads,
                    useMmap = chat.useMmap,
                    useMlock = chat.useMlock,
                    nGpuLayers = chat.nGpuLayers,
                    enableCpuInference = chat.enableCpuInference,
                    topP = SANAD_TOP_P,
                    repeatLastN = SANAD_REPEAT_LAST_N,
                    repeatPenalty = SANAD_REPEAT_PENALTY,
                ),
                onError = { e ->
                    _uiState.update { it.copy(modelLoadingState = ModelLoadingState.FAILURE) }
                    onComplete(ModelLoadingState.FAILURE)
                    createAlertDialog(
                        dialogTitle = context.getString(R.string.dialog_err_title),
                        dialogText = context.getString(R.string.dialog_err_text, e.message),
                        dialogPositiveButtonText =
                            context.getString(R.string.dialog_err_change_model),
                        onPositiveButtonClick = {
                            onEvent(
                                ChatScreenUIEvent.DialogEvents.ToggleSelectModelListDialog(
                                    visible = true,
                                ),
                            )
                        },
                        dialogNegativeButtonText = context.getString(R.string.dialog_err_close),
                        onNegativeButtonClick = {},
                    )
                },
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            modelLoadingState = ModelLoadingState.SUCCESS,
                            memoryUsage =
                                if (it.memoryUsage != null) {
                                    getCurrentMemoryUsage()
                                } else {
                                    null
                                },
                        )
                    }
                    onComplete(ModelLoadingState.SUCCESS)
                },
            )
        }
    }

    /** Clears the resources occupied by the model only if the inference is not in progress. */
    fun unloadModel(): Boolean =
        if (!smolLMManager.isInferenceOn) {
            smolLMManager.unload()
            _uiState.update { it.copy(modelLoadingState = ModelLoadingState.NOT_LOADED) }
            true
        } else {
            false
        }

    @SuppressLint("StringFormatMatches")
    fun onEvent(event: ChatScreenUIEvent) {
        when (event) {
            is ChatScreenUIEvent.DialogEvents.ToggleSelectModelListDialog -> {
                _uiState.update { it.copy(showSelectModelListDialog = event.visible) }
            }

            is ChatScreenUIEvent.DialogEvents.ToggleMoreOptionsPopup -> {
                _uiState.update { it.copy(showMoreOptionsPopup = event.visible) }
            }

            is ChatScreenUIEvent.DialogEvents.ToggleTaskListBottomList -> {
                _uiState.update { it.copy(showTasksBottomSheet = event.visible) }
            }

            is ChatScreenUIEvent.DialogEvents.ToggleChangeFolderDialog -> {
                _uiState.update { it.copy(showChangeFolderDialog = event.visible) }
            }

            ChatScreenUIEvent.DialogEvents.ToggleRAMUsageLabel -> {
                _uiState.update {
                    it.copy(
                        memoryUsage =
                            if (it.memoryUsage != null) {
                                null
                            } else {
                                getCurrentMemoryUsage()
                            },
                    )
                }
            }

            is ChatScreenUIEvent.FolderEvents.UpdateChatFolder -> {
                appDB.updateChat(_uiState.value.chat.copy(folderId = event.newFolderId))
            }

            is ChatScreenUIEvent.FolderEvents.AddFolder -> {
                appDB.addFolder(event.folderName)
            }

            is ChatScreenUIEvent.FolderEvents.UpdateFolder -> {
                appDB.updateFolder(event.folder)
            }

            is ChatScreenUIEvent.FolderEvents.DeleteFolder -> {
                appDB.deleteFolder(event.folderId)
            }

            is ChatScreenUIEvent.FolderEvents.DeleteFolderWithChats -> {
                appDB.deleteFolderWithChats(event.folderId)
            }

            is ChatScreenUIEvent.SystemPromptEvents.AddSystemPrompt -> {
                systemPromptsStore.addPrompt(event.name, event.body)
            }

            is ChatScreenUIEvent.SystemPromptEvents.DeleteSystemPrompt -> {
                systemPromptsStore.deletePrompt(event.id)
            }

            is ChatScreenUIEvent.ChatEvents.UpdateChatModel -> {
                updateChatLLMParams(event.model.id, event.model.chatTemplate)
                loadModel()
                onEvent(ChatScreenUIEvent.DialogEvents.ToggleSelectModelListDialog(visible = false))
            }

            is ChatScreenUIEvent.ChatEvents.DeleteModel -> {
                deleteModel(event.model.id)
                Toast.makeText(
                    context,
                    context.getString(R.string.chat_model_deleted, event.model.name),
                    Toast.LENGTH_LONG,
                )
                    .show()
            }

            ChatScreenUIEvent.ChatEvents.LoadChatModel -> {}

            is ChatScreenUIEvent.ChatEvents.SendUserQuery -> {
                sendUserQuery(event.query)
            }

            ChatScreenUIEvent.ChatEvents.StopGeneration -> {
                stopGeneration()
            }

            is ChatScreenUIEvent.ChatEvents.OnTaskSelected -> {
                // Using parameters from the `task`
                // create a `Chat` instance and switch to it
                val model = modelsRepository.getModelFromId(event.task.modelId)
                val newTask =
                    appDB.addChat(
                        chatName = event.task.name,
                        chatTemplate = model?.chatTemplate ?: "",
                        systemPrompt = event.task.systemPrompt,
                        llmModelId = model?.id ?: -1L,
                        isTask = true,
                    )
                switchChat(newTask)
                onEvent(
                    ChatScreenUIEvent.DialogEvents.ToggleTaskListBottomList(visible = false),
                )
            }

            is ChatScreenUIEvent.ChatEvents.OnMessageEdited -> {
                // viewModel.sendUserQuery will add a new message to the chat
                // hence we delete the old message and the corresponding LLM
                // response if there exists one
                // TODO: There should be no need to unload/load the model again
                //       as only the conversation messages have changed.
                //       Currently there's no native function to edit the conversation
                // messages
                //       so unload (remove all messages) and load (add all messages) the
                // model.
                deleteMessage(event.oldMessage.id)
                if (!event.lastMessage.isUserMessage) {
                    deleteMessage(event.lastMessage.id)
                }
                appDB.addUserMessage(event.chatId, event.newMessageText)
                unloadModel()
                loadModel(
                    onComplete = {
                        if (it == ModelLoadingState.SUCCESS) {
                            sendUserQuery(event.newMessageText, addMessageToDB = false)
                        }
                    },
                )
            }

            is ChatScreenUIEvent.ChatEvents.OnDeleteChat -> {
                createAlertDialog(
                    dialogTitle = context.getString(R.string.dialog_title_delete_chat),
                    dialogText =
                        context.getString(R.string.dialog_text_delete_chat, event.chat.name),
                    dialogPositiveButtonText = context.getString(R.string.dialog_pos_delete),
                    dialogNegativeButtonText = context.getString(R.string.dialog_neg_cancel),
                    onPositiveButtonClick = {
                        deleteChat(event.chat)
                        Toast.makeText(
                            context,
                            "Chat '${event.chat.name}' deleted",
                            Toast.LENGTH_LONG,
                        )
                            .show()
                    },
                    onNegativeButtonClick = {},
                )
            }

            is ChatScreenUIEvent.ChatEvents.OnDeleteChatMessages -> {
                createAlertDialog(
                    dialogTitle = context.getString(R.string.chat_options_clear_messages),
                    dialogText = context.getString(R.string.chat_options_clear_messages_text),
                    dialogPositiveButtonText = context.getString(R.string.dialog_pos_clear),
                    dialogNegativeButtonText = context.getString(R.string.dialog_neg_cancel),
                    onPositiveButtonClick = {
                        deleteChatMessages(event.chat)
                        unloadModel()
                        loadModel(
                            onComplete = {
                                if (it == ModelLoadingState.SUCCESS) {
                                    Toast.makeText(
                                        context,
                                        "Chat '${event.chat.name}' cleared",
                                        Toast.LENGTH_LONG,
                                    )
                                        .show()
                                }
                            },
                        )
                    },
                    onNegativeButtonClick = {},
                )
            }

            ChatScreenUIEvent.ChatEvents.NewChat -> {
                val chatCount = appDB.getChatsCount()
                val newChat = appDB.addChat(chatName = "Untitled ${chatCount + 1}")
                switchChat(newChat)
            }

            is ChatScreenUIEvent.ChatEvents.SwitchChat -> {
                switchChat(event.chat)
            }

            is ChatScreenUIEvent.ChatEvents.UpdateChatSettings -> {
                val newChat = event.settings.toChat(event.existingChat)
                _uiState.update { it.copy(chat = newChat) }
                appDB.updateChat(newChat)
                unloadModel()
                loadModel()
            }

            is ChatScreenUIEvent.ChatEvents.UpdateGlobalChatSettings -> {
                val oldSettings = sharedPrefStore.getGlobalChatSettings()
                sharedPrefStore.saveGlobalChatSettings(event.settings)
                appDB.applyGlobalSettingsToChats(oldSettings, event.settings)
                val currentChat = _uiState.value.chat
                val updatedCurrentChat =
                    appDB.getChat(currentChat.id).copy(llmModel = currentChat.llmModel)
                _uiState.update {
                    it.copy(
                        globalChatSettings = event.settings,
                        chat = updatedCurrentChat,
                    )
                }
                if (updatedCurrentChat != currentChat) {
                    unloadModel()
                    loadModel()
                }
            }

            is ChatScreenUIEvent.ChatEvents.StartBenchmark -> {
                smolLMManager.benchmark { result -> event.onResult(result) }
            }

            is ChatScreenUIEvent.ChatEvents.StartAudioTranscription -> {
                _uiState.update {
                    it.copy(
                        audioTranscriptionUIState = AudioTranscriptionUIState(
                            true,
                            isAvailable = true,
                        ),
                    )
                }
                val asrModelName = sharedPrefStore.get(
                    SETTING_KEY_SPEECH2TEXT_CURR_MODEL_NAME,
                    SETTING_DEF_VALUE_SPEECH2TEXT_CURR_MODEL_NAME,
                )
                val asrModel =
                    availableASRModels.firstOrNull {
                        it.name == asrModelName
                    }
                if (asrModel == null) {
                    _uiState.update {
                        it.copy(
                            audioTranscriptionUIState = AudioTranscriptionUIState(
                                false,
                                isAvailable = false,
                            ),
                        )
                    }
                    return
                }
                val error =
                    audioTranscriptionService.startTranscription(asrModel) { transcription ->
                    _uiState.update {
                        it.copy(
                            audioTranscriptionUIState = AudioTranscriptionUIState(
                                false,
                                isAvailable = true,
                            ),
                        )
                    }
                    event.onLineComplete(transcription)
                }
                if (error != null) {
                    // Recording never started (usually the microphone permission is missing).
                    // Clear the listening indicator so voice mode does not look stuck.
                    _uiState.update {
                        it.copy(
                            audioTranscriptionUIState = AudioTranscriptionUIState(
                                false,
                                isAvailable = true,
                            ),
                        )
                    }
                    Log.e("[ChatScreenViewModel]", "Audio transcription failed: $error")
                }
            }

            is ChatScreenUIEvent.ChatEvents.StopAudioTranscription -> {
                _uiState.update {
                    it.copy(
                        audioTranscriptionUIState = AudioTranscriptionUIState(
                            false,
                            isAvailable = true,
                        ),
                    )
                }
                audioTranscriptionService.stopTranscription()
            }

            is ChatScreenUIEvent.FolderEvents.AddChatToFolder -> {
                val chat = appDB.getChat(event.chatId)
                appDB.updateChat(chat.copy(folderId = event.folderId))
            }

            is ChatScreenUIEvent.DialogEvents.ExportChat -> {
                viewModelScope.launch {
                    importExportChatService.export(event.chat, event.jsonFileUri)
                }
            }

            is ChatScreenUIEvent.DialogEvents.ImportChat -> {
                viewModelScope.launch {
                    val (isChatImported, importedChat) =
                        importExportChatService.import(event.jsonFileUri)
                    if (isChatImported) {
                        switchChat(importedChat!!)
                    }
                }
            }
        }
    }

    private fun initializeUIState(): ChatScreenUIState {
        val defaultChat = appDB.loadDefaultChat()

        val isSpeech2TextEnabled = sharedPrefStore.get(
            SETTING_KEY_SPEECH2TEXT_ENABLED,
            SETTING_DEF_VALUE_SPEECH2_TEXT_ENABLED,
        )
        val audioTranscriptionUIState = AudioTranscriptionUIState(
            isAvailable = isSpeech2TextEnabled,
        )

        return ChatScreenUIState(
            chat = defaultChat,
            engineMode = sharedPrefStore.get(KEY_ENGINE_MODE, DEFAULT_ENGINE_MODE),
            globalChatSettings = sharedPrefStore.getGlobalChatSettings(),
            audioTranscriptionUIState = audioTranscriptionUIState,
        )
    }

    private fun setupCollectors() {
        viewModelScope.launch {
            launch {
                appDB.getChats().collect { chats ->
                    _uiState.update { it.copy(chats = chats.toImmutableList()) }
                }
            }
            launch {
                appDB.getFolders().collect { folders ->
                    _uiState.update { it.copy(folders = folders.toImmutableList()) }
                }
            }
            launch {
                appDB.getTasks().collect { tasks ->
                    _uiState.update {
                        it.copy(
                            tasks =
                                tasks
                                    .map { task ->
                                        task.copy(
                                            modelName =
                                                modelsRepository.getModelFromId(task.modelId)?.name
                                                    ?: "",
                                        )
                                    }
                                    .toImmutableList(),
                        )
                    }
                }
            }
            launch {
                appDB.getModels().collect { models ->
                    _uiState.update { it.copy(models = models.toImmutableList()) }
                }
            }
            launch {
                systemPromptsStore.systemPrompts.collect { prompts ->
                    _uiState.update { it.copy(systemPrompts = prompts.toImmutableList()) }
                }
            }
            launch {
                _uiState
                    .map { it.chat }
                    .distinctUntilChanged()
                    .collectLatest { chat ->
                        appDB.getMessages(chat.id).collect { chatMessages ->
                            // Offload Markdown rendering to background thread
                            val renderedMessages =
                                withContext(Dispatchers.Default) {
                                    chatMessages
                                        .map { chatMessage ->
                                            val cached = renderedMessageCache.get(chatMessage.id)
                                            if (cached != null && cached.rawText == chatMessage.message) {
                                                // Cache hit: reuse existing Spanned and segments
                                                chatMessage.renderedMessage = cached.spanned
                                                chatMessage.renderedSegments = cached.segments
                                            } else {
                                                // Cache miss or message edited: parse Markdown and update cache
                                                val rendered =
                                                    mdRenderer.render(chatMessage.message)
                                                val segments =
                                                    mdRenderer.renderSegments(chatMessage.message)
                                                renderedMessageCache.put(
                                                    chatMessage.id,
                                                    RenderedMessageEntry(
                                                        chatMessage.message,
                                                        rendered,
                                                        segments,
                                                    ),
                                                )
                                                chatMessage.renderedMessage = rendered
                                                chatMessage.renderedSegments = segments
                                            }
                                            chatMessage
                                        }
                                        .toImmutableList()
                                }
                            // Update UI state with the rendered list
                            _uiState.update { it.copy(messages = renderedMessages) }
                        }
                    }
            }
            launch {
                _uiState
                    .map { it.chat }
                    .distinctUntilChanged()
                    .collectLatest { chat ->
                        _uiState.update { uiState ->
                            uiState.copy(
                                chat =
                                    uiState.chat.copy(
                                        llmModel =
                                            if (uiState.chat.llmModelId == -1L) {
                                                null
                                            } else {
                                                modelsRepository.getModelFromId(
                                                    uiState.chat.llmModelId,
                                                )
                                            },
                                    ),
                            )
                        }
                    }
            }
            launch {
                sharedPrefStore.sharedPrefStoreChanges.collect { prefKey ->
                    if (prefKey == SETTING_KEY_SPEECH2TEXT_ENABLED) {
                        audioTranscriptionService.stopTranscription()
                        val isSpeech2TextEnabled = sharedPrefStore.get(
                            SETTING_KEY_SPEECH2TEXT_ENABLED,
                            SETTING_DEF_VALUE_SPEECH2_TEXT_ENABLED,
                        )
                        _uiState.update {
                            it.copy(
                                audioTranscriptionUIState = AudioTranscriptionUIState(
                                    isAvailable = isSpeech2TextEnabled,
                                    isRecording = false,
                                ),
                            )
                        }
                    } else if (prefKey == SETTING_KEY_SPEECH2TEXT_CURR_MODEL_NAME) {
                        audioTranscriptionService.stopTranscription()
                        _uiState.update {
                            it.copy(
                                audioTranscriptionUIState = AudioTranscriptionUIState(
                                    isAvailable = true,
                                    isRecording = false,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun updateChatLLMParams(modelId: Long, chatTemplate: String) {
        val newChat = _uiState.value.chat.copy(llmModelId = modelId, chatTemplate = chatTemplate)
        _uiState.update { it.copy(chat = newChat) }
        appDB.updateChat(newChat)
    }

    private fun deleteMessage(messageId: Long) {
        renderedMessageCache.remove(messageId)
        // The uid is read before the row goes. Memory keeps segments, tags, mentions and any
        // summary that quoted this message, all keyed by that uid; without this call the chat says
        // the message is gone and the memory still holds every word of it.
        val uid = appDB.messageUid(messageId)
        // Memory first, then the chat row. Two database files means no transaction spans them, so
        // one of the two orders survives a crash and the other does not: deleting the row first
        // leaves the words in memory, searchable and quotable, with nothing to repair them. This
        // way a crash leaves the message in the chat, and capture is idempotent per uid, so it is
        // re-captured. A visible failure beats an invisible one - do not "fix" this back to
        // children-first, which is the right order only inside a single database.
        if (uid != null) {
            runBlocking(Dispatchers.IO) { MemoryBridge.onMessageDeleted(uid) }
        }
        appDB.deleteMessage(messageId)
    }

    // The context layer is data in assets/context: 38 ordered rules with the marker, shape and
    // reference files beside them. ContextRules reads that data from a directory or from strings,
    // so the four files are read here and handed to parse. A load that throws leaves the engine
    // exactly as it shipped and says so in the log, rather than shipping a context layer that is
    // not there. Verified against the same shift transcripts with the layer off: unchanged.
    private val sanadEngine by lazy {
        val rules =
            runCatching {
                ContextRules.parse(
                    markersJson = assetText("context/markers.json"),
                    rulesJson = assetText("context/rules.json"),
                    referencesJson = assetText("context/references.json"),
                    ellipsisJson = assetText("context/ellipsis.json"),
                )
            }.onFailure {
                Log.e("[ChatScreenViewModel]", "context layer not loaded: ${it.message}")
            }.getOrNull()
        SanadEngine(CorpusLoader.load(context), null, FactsLoader.load(context), null, rules)
    }

    private fun assetText(path: String): String =
        context.assets.open(path).bufferedReader().use { it.readText() }

    private val dialogueStates = HashMap<Long, DialogueState>()

    private fun sendUserQuery(query: String, addMessageToDB: Boolean = true) {
        val chat = uiState.value.chat
        // One unit: touch the chat, clear it if it is a stateless task, and store the message.
        // These were three separate writes, so a crash between them left a chat marked as used with
        // no message in it, or a task still holding the previous turn.
        chat.dateUsed = Date()
        val userRow = appDB.beginUserTurn(chat, query, addMessageToDB)
        if (userRow != null) {
            // Memory is told about the row insertMessage handed back, never about "the newest row
            // in the chat". Every store call blocks, so this runs on IO and never on the thread
            // that drew the screen; a question it wants to ask comes back as a message to show.
            viewModelScope.launch(Dispatchers.IO) {
                val asked = MemoryBridge.onUserMessage(
                    chat.id, userRow.id, userRow.uid, userRow.message, userRow.createdAt,
                )
                if (asked != null) appDB.addAssistantMessage(chat.id, asked)
            }
        }
        if (uiState.value.engineMode) {
            answerWithCorpusEngine(chat, query)
        } else {
            answerWithModel(chat, query)
        }
    }

    /** The corpus engine answers here: deterministic, offline, no model file involved. */
    private fun answerWithCorpusEngine(chat: Chat, query: String) {
        viewModelScope.launch {
            // Memory answers when it is holding a contradiction or when this message is the answer
            // to a question it asked. It used to answer before the engine had even looked at the
            // message, and that order swallowed questions the engine can compute: a chat holding
            // two ordinary notes about his shift made «الشيفت بتاعي هيخلص امتى؟» come back as a dump
            // of those notes, and the engine never saw the turn, so its slots never filled. Both
            // are asked now. A reply the engine recognises (ANSWER or ASK_SLOT) is the one shown,
            // unless memory is waiting on an answer of its own; memory answers everything the
            // engine cannot place. Nothing on this path touches the network.
            val pendingBefore = withContext(Dispatchers.IO) { MemoryBridge.pendingQuestion(chat.id) }
            val remembered = withContext(Dispatchers.IO) { MemoryBridge.handle(chat.id, query) }
            val engineReply =
                withContext(Dispatchers.Default) {
                    val state = dialogueStates.getOrPut(chat.id) { DialogueState() }
                    sanadEngine.respond(query, state).reply
                }
            // ANSWER means the engine answered. ASK_SLOT only means it wants another slot filled,
            // which is not the same as understanding the question: with a note holding the petrol
            // price, «البنزين كام؟» came back as «المشوار كام كيلومتر؟» and the note never spoke.
            // So a slot question only wins when memory has nothing to say.
            val engineOwns =
                pendingBefore == null &&
                    (engineReply.kind == ReplyKind.ANSWER ||
                        (engineReply.kind == ReplyKind.ASK_SLOT && remembered == null))
            val text =
                when {
                    engineOwns -> engineReply.text
                    remembered != null -> remembered
                    else -> engineReply.text
                }
            val reply = appDB.addAssistantMessage(chat.id, text)
            withContext(Dispatchers.IO) {
                MemoryBridge.onAssistantReply(chat.id, reply.id, reply.uid, reply.message, reply.createdAt)
            }
        }
    }

    /** The model answers here, when a model file is loaded and engine mode is off. */
    private fun answerWithModel(chat: Chat, query: String) {
        _uiState.update { it.copy(isGeneratingResponse = true, renderedPartialResponse = null) }
        smolLMManager.getResponse(
            query,
            responseTransform = {
                // Replace <think> tags with <blockquote> tags
                // to get a neat Markdown rendering
                findThinkTagRegex.replace(it) { matchResult ->
                    "<blockquote><i><h6>${matchResult.groupValues[1].trim()}</i></h6></blockquote>"
                }
            },
            onPartialResponseGenerated = { resp ->
                _uiState.update {
                    it.copy(renderedPartialResponse = mdRenderer.renderSegments(resp))
                }
            },
            onSuccess = { response ->
                val updatedChat = chat.copy(contextSizeConsumed = response.contextLengthUsed)
                _uiState.update {
                    it.copy(
                        chat = updatedChat,
                        isGeneratingResponse = false,
                        responseGenerationsSpeed = response.generationSpeed,
                        responseGenerationTimeSecs = response.generationTimeSecs,
                        timeToFirstTokenSecs = response.timeToFirstTokenSecs,
                        memoryUsage =
                            if (it.memoryUsage != null) {
                                getCurrentMemoryUsage()
                            } else {
                                null
                            },
                    )
                }
                appDB.updateChat(updatedChat)
                if (!response.usedJinjaTemplate) {
                    Toast.makeText(
                        context,
                        "Model's Jinja chat template not fully supported, using legacy renderer",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            },
            onCancelled = {
                // ignore CancellationException, as it was called because
                // `responseGenerationJob` was cancelled in the `stopGeneration` method
            },
            onError = { exception ->
                _uiState.update { it.copy(isGeneratingResponse = false) }
                createAlertDialog(
                    dialogTitle = "An error occurred",
                    dialogText =
                        "The app is unable to process the query. The error message is: ${exception.message}",
                    dialogPositiveButtonText = "Change model",
                    onPositiveButtonClick = {},
                    dialogNegativeButtonText = "",
                    onNegativeButtonClick = {},
                )
            },
        )
    }

    private fun stopGeneration() {
        smolLMManager.stopResponseGeneration()
        _uiState.update { it.copy(isGeneratingResponse = false, renderedPartialResponse = null) }
    }

    private fun switchChat(chat: Chat) {
        stopGeneration()
        _uiState.update {
            it.copy(
                chat = chat,
                responseGenerationsSpeed = null,
                responseGenerationTimeSecs = null,
                timeToFirstTokenSecs = null,
            )
        }
        loadModel()
    }

    private fun deleteChat(chat: Chat) {
        stopGeneration()
        // The chat and its messages go together, children first, in one transaction. Memory is told
        // too: it holds every segment of every message in this chat, and a delete that leaves those
        // behind means the chat is gone from the screen and still quotable in the memory.
        // Memory first, for the same reason as deleteMessage: the two files share no transaction,
        // and a chat whose words survive in memory is a lie the settings screen tells.
        runBlocking(Dispatchers.IO) { MemoryBridge.onChatDeleted(chat.id) }
        appDB.deleteChat(chat)
        switchChat(appDB.loadDefaultChat())
    }

    private fun deleteChatMessages(chat: Chat) {
        stopGeneration()
        runBlocking(Dispatchers.IO) { MemoryBridge.onChatDeleted(chat.id) }
        appDB.deleteMessages(chat.id)
    }

    private fun deleteModel(modelId: Long) {
        modelsRepository.deleteModel(modelId)
        if (_uiState.value.chat.llmModelId == modelId) {
            unloadModel()
            val newChat = _uiState.value.chat.copy(llmModelId = -1L, llmModel = null)
            _uiState.update { it.copy(chat = newChat) }
        }
    }

    /**
     * Get the current memory usage of the device. This method returns the memory consumed (in GBs)
     * and the total memory available on the device (in GBs)
     */
    private fun getCurrentMemoryUsage(): Pair<Float, Float> {
        val memoryInfo = MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        val totalMemory = (memoryInfo.totalMem) / 1024.0.pow(3.0)
        val usedMemory = (memoryInfo.availMem) / 1024.0.pow(3.0)
        return Pair(usedMemory.toFloat(), totalMemory.toFloat())
    }
}
