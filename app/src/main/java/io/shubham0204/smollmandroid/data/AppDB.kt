package io.shubham0204.smollmandroid.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import io.shubham0204.smollmandroid.data.dto.ImportExportChatDTO
import io.shubham0204.smollmandroid.data.dto.toChat
import io.shubham0204.smollmandroid.data.dto.toChatMessage
import io.shubham0204.smollmandroid.memory.MemoryBridge
import io.shubham0204.smollmandroid.memory.store.MemoryDao
import io.shubham0204.smollmandroid.memory.store.MemoryRoomStore
import io.shubham0204.smollmandroid.memory.store.SegmentRow
import io.shubham0204.smollmandroid.memory.store.SegmentTagRow
import io.shubham0204.smollmandroid.memory.store.FactRow
import io.shubham0204.smollmandroid.memory.store.FactVersionRow
import io.shubham0204.smollmandroid.memory.store.EntityRow
import io.shubham0204.smollmandroid.memory.store.MentionRow
import io.shubham0204.smollmandroid.memory.store.RelationRow
import io.shubham0204.smollmandroid.memory.store.SummaryRow
import io.shubham0204.smollmandroid.memory.store.ChunkRow
import io.shubham0204.smollmandroid.memory.store.ChunkSummaryRow
import io.shubham0204.smollmandroid.memory.store.ContradictionRow
import io.shubham0204.smollmandroid.memory.store.QualityRow
import io.shubham0204.smollmandroid.memory.store.PackStateRow
import io.shubham0204.smollmandroid.memory.store.TombstoneRow
import io.shubham0204.smollmandroid.memory.store.BonusRow
import io.shubham0204.smollmandroid.memory.store.PromoTripRow
import io.shubham0204.smollmandroid.memory.store.IncomeRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.koin.core.annotation.Single
import java.io.File
import java.util.Date

@Database(
    // One flat list. Written as [a, b] + [c, d] the annotation stops being a constant KSP can
    // read, and the build fails with "this entity is not in the database" while the list looks
    // complete.
    entities = [
        Chat::class, ChatMessage::class, LLMModel::class, Task::class, Folder::class,
        SegmentRow::class, SegmentTagRow::class, FactRow::class, FactVersionRow::class,
        EntityRow::class, MentionRow::class, RelationRow::class, SummaryRow::class,
        ChunkRow::class, ChunkSummaryRow::class, ContradictionRow::class, QualityRow::class,
        PackStateRow::class, TombstoneRow::class, BonusRow::class, PromoTripRow::class,
        IncomeRow::class,
    ],
    version = 5,
)
@TypeConverters(Converters::class)
abstract class AppRoomDatabase : RoomDatabase() {
    abstract fun chatsDao(): ChatsDao

    abstract fun chatMessagesDao(): ChatMessageDao

    abstract fun llmModelDao(): LLMModelDao

    abstract fun taskDao(): TaskDao

    abstract fun folderDao(): FolderDao

    /** The memory tables live in this same file, so a backup cannot capture half of him. */
    abstract fun memoryDao(): MemoryDao
}

private val MIGRATION_1_2 =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Chat ADD COLUMN nGpuLayers INTEGER NOT NULL DEFAULT 0")
        }
    }

private val MIGRATION_2_3 =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE Chat ADD COLUMN enableCpuInference INTEGER NOT NULL DEFAULT 1")
        }
    }

/**
 * 3 -> 4: a message gets a time and an identity that outlives the row id.
 *
 * Existing rows get a real unique uid rather than sharing one empty string, because the unique index
 * would otherwise refuse to be created. Their createdAt stays 0, which the app reads as "unknown" -
 * the alternative was to stamp every old message with the migration's own clock, which would be a
 * made-up date sitting in his history forever.
 */
private val MIGRATION_3_4 =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE ChatMessage ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE ChatMessage ADD COLUMN uid TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE ChatMessage SET uid = lower(hex(randomblob(16)))")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS index_ChatMessage_uid ON ChatMessage(uid)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_ChatMessage_chatId ON ChatMessage(chatId)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS index_Chat_folderId ON Chat(folderId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_Chat_dateUsed ON Chat(dateUsed)")
        }
    }

@Single
class AppDB(private val context: Context, private val sharedPrefStore: SharedPrefStore) {
    private val db =
        Room.databaseBuilder(context, AppRoomDatabase::class.java, "app-database")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
            .build()

    init {
        // The one install. Every store call blocks on purpose (Room refuses a main-thread query),
        // so the seed runs on its own thread instead of on whoever happened to build this object.
        MemoryBridge.install(MemoryRoomStore(db, db.memoryDao()))
        thread(name = "sanad-memory-seed") { MemoryBridge.seed() }
    }

    /** Get all chats from the database sorted by dateUsed in descending order. */
    fun getChats(): Flow<List<Chat>> = db.chatsDao().getChats()

    fun getChat(chatId: Long): Chat =
        runBlocking(Dispatchers.IO) { db.chatsDao().getChat(chatId) }

    fun loadDefaultChat(): Chat {
        val defaultChat =
            if (getChatsCount() == 0L) {
                addChat("Untitled")
                getRecentlyUsedChat()!!
            } else {
                // Given that chatsDB has at least one chat
                // chatsDB.getRecentlyUsedChat() will never return null
                getRecentlyUsedChat()!!
            }
        return defaultChat
    }

    /**
     * Get the most recently used chat from the database. This function might return null, if there
     * are no chats in the database.
     */
    fun getRecentlyUsedChat(): Chat? =
        runBlocking(Dispatchers.IO) { db.chatsDao().getRecentlyUsedChat() }

    fun addChat(chat: Chat): Chat =
        runBlocking(Dispatchers.IO) {
            val newChatId = db.chatsDao().insertChat(chat)
            chat.copy(id = newChatId)
        }

    /**
     * Adds a new chat to the database initialized with given arguments and returns the new Chat
     * object
     */
    fun addChat(
        chatName: String,
        chatTemplate: String = "",
        systemPrompt: String? = null,
        llmModelId: Long = -1,
        isTask: Boolean = false,
    ): Chat =
        runBlocking(Dispatchers.IO) {
            val globalSettings = sharedPrefStore.getGlobalChatSettings()
            val newChat =
                Chat(
                    name = chatName,
                    systemPrompt = systemPrompt ?: globalSettings.systemPrompt,
                    dateCreated = Date(),
                    dateUsed = Date(),
                    llmModelId = llmModelId,
                    minP = globalSettings.minP,
                    temperature = globalSettings.temperature,
                    nThreads = globalSettings.nThreads,
                    useMmap = globalSettings.useMmap,
                    useMlock = globalSettings.useMlock,
                    nGpuLayers = globalSettings.nGpuLayers,
                    enableCpuInference = globalSettings.enableCpuInference,
                    contextSize = globalSettings.contextSize,
                    chatTemplate = chatTemplate,
                    isTask = isTask,
                )
            val newChatId = db.chatsDao().insertChat(newChat)
            newChat.copy(id = newChatId)
        }

    fun applyGlobalSettingsToChats(
        oldSettings: GlobalChatSettings,
        newSettings: GlobalChatSettings,
    ) =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
            db.chatsDao().getAllChatsList().forEach { chat ->
                val updatedChat =
                    chat.copy(
                        systemPrompt =
                            if (!chat.isTask && chat.systemPrompt == oldSettings.systemPrompt) {
                                newSettings.systemPrompt
                            } else {
                                chat.systemPrompt
                            },
                        minP =
                            if (chat.minP == oldSettings.minP) {
                                newSettings.minP
                            } else {
                                chat.minP
                            },
                        temperature =
                            if (chat.temperature == oldSettings.temperature) {
                                newSettings.temperature
                            } else {
                                chat.temperature
                            },
                        contextSize =
                            if (chat.contextSize == oldSettings.contextSize) {
                                newSettings.contextSize
                            } else {
                                chat.contextSize
                            },
                        nThreads =
                            if (chat.nThreads == oldSettings.nThreads) {
                                newSettings.nThreads
                            } else {
                                chat.nThreads
                            },
                        useMmap =
                            if (chat.useMmap == oldSettings.useMmap) {
                                newSettings.useMmap
                            } else {
                                chat.useMmap
                            },
                        useMlock =
                            if (chat.useMlock == oldSettings.useMlock) {
                                newSettings.useMlock
                            } else {
                                chat.useMlock
                            },
                        nGpuLayers =
                            if (chat.nGpuLayers == oldSettings.nGpuLayers) {
                                newSettings.nGpuLayers
                            } else {
                                chat.nGpuLayers
                            },
                        enableCpuInference =
                            if (chat.enableCpuInference == oldSettings.enableCpuInference) {
                                newSettings.enableCpuInference
                            } else {
                                chat.enableCpuInference
                            },
                    )
                if (updatedChat != chat) {
                    db.chatsDao().updateChat(updatedChat)
                }
            }
            }
        }

    /** Update the chat in the database. */
    fun updateChat(modifiedChat: Chat) =
        runBlocking(Dispatchers.IO) { db.chatsDao().updateChat(modifiedChat) }

    /**
     * Deletes a chat and everything in it.
     *
     * Children first and both inside one transaction: the old code deleted the chat row and left the
     * messages to a second call, so a crash between them orphaned every message in the chat for good,
     * and local search kept handing them to the model.
     */
    fun deleteChat(chat: Chat) =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                db.chatMessagesDao().deleteMessages(chat.id)
                db.chatsDao().deleteChat(chat.id)
            }
        }

    fun deleteChat(chatId: Long) =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                db.chatMessagesDao().deleteMessages(chatId)
                db.chatsDao().deleteChat(chatId)
            }
        }

    fun getChatsCount(): Long = runBlocking(Dispatchers.IO) { db.chatsDao().getChatsCount() }

    fun getChatsForFolder(folderId: Long): Flow<List<Chat>> =
        db.chatsDao().getChatsForFolder(folderId)

    // Chat Messages

    fun getMessages(chatId: Long): Flow<List<ChatMessage>> =
        db.chatMessagesDao().getMessages(chatId)

    fun getMessagesForModel(chatId: Long): List<ChatMessage> =
        runBlocking(Dispatchers.IO) { db.chatMessagesDao().getMessagesForModel(chatId) }

    /** How many messages are stored, so search can tell whether it needs to rebuild. */
    fun countMessages(): Long = runBlocking(Dispatchers.IO) { db.chatMessagesDao().countMessages() }

    /** One page of messages, newest first. Search walks pages; nothing reads the whole table. */
    fun getMessagesPage(limit: Int, offset: Int): List<ChatMessage> =
        runBlocking(Dispatchers.IO) { db.chatMessagesDao().getMessagesPage(limit, offset) }

    fun getMessageByUid(uid: String): ChatMessage? =
        runBlocking(Dispatchers.IO) { db.chatMessagesDao().getMessageByUid(uid) }

    fun addMessages(messages: List<ChatMessage>): List<Long> =
        runBlocking(Dispatchers.IO) {
            db.chatMessagesDao().insertMessages(messages)
        }

    /**
     * Stores a user message and hands it back, because whoever captures it needs its uid and its
     * time, not "the newest row in this chat".
     */
    fun addUserMessage(chatId: Long, message: String): ChatMessage =
        runBlocking(Dispatchers.IO) { insertMessage(chatId, message, isUserMessage = true) }

    fun messageUid(messageId: Long): String? =
        runBlocking(Dispatchers.IO) { db.chatMessagesDao().uidOf(messageId) }

    fun addAssistantMessage(chatId: Long, message: String): ChatMessage =
        runBlocking(Dispatchers.IO) { insertMessage(chatId, message, isUserMessage = false) }

    private suspend fun insertMessage(
        chatId: Long,
        message: String,
        isUserMessage: Boolean,
    ): ChatMessage {
        val row =
            ChatMessage(
                chatId = chatId,
                message = message,
                isUserMessage = isUserMessage,
                createdAt = System.currentTimeMillis(),
            )
        val id = db.chatMessagesDao().insertMessage(row)
        return row.copy(id = id)
    }

    /**
     * One user turn, atomically: touch the chat, clear it if it is a stateless task, and store the
     * message. Three separate writes with a crash between them left a chat marked as used with no
     * message in it, or a task holding the previous turn's leftovers.
     */
    fun beginUserTurn(chat: Chat, text: String, store: Boolean): ChatMessage? =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                db.chatsDao().updateChat(chat)
                if (chat.isTask) {
                    db.chatMessagesDao().deleteMessages(chat.id)
                }
                if (store) insertMessage(chat.id, text, isUserMessage = true) else null
            }
        }

    /** A whole chat from a file: the chat and its messages land together or not at all. */
    fun importChat(dto: ImportExportChatDTO, folderExists: (Long) -> Boolean): Chat =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                val chat = dto.toChat().let { if (folderExists(it.folderId)) it else it.copy(folderId = -1L) }
                val newChatId = db.chatsDao().insertChat(chat)
                db.chatMessagesDao().insertMessages(dto.messages.map { it.toChatMessage(newChatId) })
                chat.copy(id = newChatId)
            }
        }

    /**
     * A new chat and its messages written together, for the quick-action screen.
     *
     * The three writes that stood here were separate: a failure after the chat row left an empty
     * chat with the right name and nothing in it, and no error he would see.
     */
    fun addChatWithMessages(
        chatName: String,
        chatTemplate: String,
        systemPrompt: String?,
        llmModelId: Long,
        messages: List<ChatMessage>,
    ): Chat =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                val globalSettings = sharedPrefStore.getGlobalChatSettings()
                val newChat =
                    Chat(
                        name = chatName,
                        systemPrompt = systemPrompt ?: globalSettings.systemPrompt,
                        dateCreated = Date(),
                        dateUsed = Date(),
                        llmModelId = llmModelId,
                        minP = globalSettings.minP,
                        temperature = globalSettings.temperature,
                        nThreads = globalSettings.nThreads,
                        useMmap = globalSettings.useMmap,
                        useMlock = globalSettings.useMlock,
                        nGpuLayers = globalSettings.nGpuLayers,
                        enableCpuInference = globalSettings.enableCpuInference,
                        contextSize = globalSettings.contextSize,
                        chatTemplate = chatTemplate,
                        isTask = false,
                    )
                val newChatId = db.chatsDao().insertChat(newChat)
                val now = System.currentTimeMillis()
                db.chatMessagesDao()
                    .insertMessages(
                        messages.map {
                            it.copy(chatId = newChatId, id = 0L, createdAt = it.createdAt.takeIf { t -> t > 0L } ?: now)
                        },
                    )
                newChat.copy(id = newChatId)
            }
        }

    /**
     * One consistent copy of this database for the backup pack to carry.
     *
     * A checkpoint first, so the copy is the database as it stands rather than a file missing
     * whatever is still sitting in the write-ahead log.
     */
    fun snapshotTo(target: File) =
        runBlocking(Dispatchers.IO) {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").close()
            val source = context.getDatabasePath("app-database")
            source.copyTo(target, overwrite = true)
            for (suffix in listOf("-wal", "-shm")) {
                val side = File(source.path + suffix)
                if (side.exists()) side.copyTo(File(target.path + suffix), overwrite = true)
            }
        }

    fun deleteMessage(messageId: Long) =
        runBlocking(Dispatchers.IO) { db.chatMessagesDao().deleteMessage(messageId) }

    fun deleteMessages(chatId: Long) =
        runBlocking(Dispatchers.IO) { db.chatMessagesDao().deleteMessages(chatId) }

    // Models

    fun addModel(name: String, url: String, path: String, contextSize: Int, chatTemplate: String) =
        runBlocking(Dispatchers.IO) {
            db.llmModelDao()
                .insertModels(
                    LLMModel(
                        name = name,
                        url = url,
                        path = path,
                        contextSize = contextSize,
                        chatTemplate = chatTemplate,
                    ),
                )
        }

    fun getModel(id: Long): LLMModel? =
        runBlocking(Dispatchers.IO) { db.llmModelDao().getModel(id) }

    fun getModels(): Flow<List<LLMModel>> =
        runBlocking(Dispatchers.IO) { db.llmModelDao().getAllModels() }

    fun getModelsList(): List<LLMModel> =
        runBlocking(Dispatchers.IO) { db.llmModelDao().getAllModelsList() }

    fun deleteModel(id: Long) =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                db.llmModelDao().deleteModel(id)
                db.chatsDao().clearModelId(id)
            }
        }

    // Tasks

    fun getTask(taskId: Long): Task = runBlocking(Dispatchers.IO) { db.taskDao().getTask(taskId) }

    fun getTasks(): Flow<List<Task>> = db.taskDao().getTasks()

    fun addTask(name: String, systemPrompt: String, modelId: Long) =
        runBlocking(Dispatchers.IO) {
            db.taskDao()
                .insertTask(Task(name = name, systemPrompt = systemPrompt, modelId = modelId))
        }

    fun deleteTask(taskId: Long) = runBlocking(Dispatchers.IO) { db.taskDao().deleteTask(taskId) }

    fun updateTask(task: Task) = runBlocking(Dispatchers.IO) { db.taskDao().updateTask(task) }

    // Folders

    fun getFolders(): Flow<List<Folder>> = db.folderDao().getFolders()

    fun addFolder(folderName: String) =
        runBlocking(Dispatchers.IO) { db.folderDao().insertFolder(Folder(name = folderName)) }

    fun updateFolder(folder: Folder) =
        runBlocking(Dispatchers.IO) { db.folderDao().updateFolder(folder) }

    fun folderExists(folderId: Long): Boolean =
        folderId >= 0L && runBlocking(Dispatchers.IO) { db.folderDao().countFolder(folderId) } > 0L

    /** Deletes the folder from the Folder table only */
    fun deleteFolder(folderId: Long) =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                db.folderDao().deleteFolder(folderId)
                db.chatsDao().updateFolderIds(folderId, -1L)
            }
        }

    /**
     * Deletes the folder, its chats, and the messages inside those chats.
     *
     * The messages were the leak: the chats went and every message in them stayed in the table,
     * orphaned and still handed to local search. One transaction, children first.
     */
    fun deleteFolderWithChats(folderId: Long) =
        runBlocking(Dispatchers.IO) {
            db.withTransaction {
                db.chatMessagesDao().deleteMessagesInFolder(folderId)
                db.chatsDao().deleteChatsInFolder(folderId)
                db.folderDao().deleteFolder(folderId)
            }
        }
}
