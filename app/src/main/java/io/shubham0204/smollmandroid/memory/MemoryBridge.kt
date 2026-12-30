package io.shubham0204.smollmandroid.memory

/**
 * The one door the app uses.
 *
 * Everything else in this package is behind it: the app calls three things while chatting, and the
 * settings screens call the rest. Nothing here touches Android, so the same bridge runs in a test.
 */
object MemoryBridge {

    private var memory: Memory? = null

    /** Called once at startup with the store (the Room one on the phone). */
    fun install(store: MemoryStore, clock: () -> Long = { System.currentTimeMillis() }) {
        memory = Memory(store, clock)
    }

    fun isInstalled(): Boolean = memory != null

    private fun m(): Memory? = memory

    /**
     * A message he sent. Returns a question the app should show, or null. Call it with the id
     * insertMessage returned, not with "the newest message".
     */
    fun onUserMessage(chatId: Long, messageId: Long, messageUid: String, text: String, ts: Long): String? {
        val mem = m() ?: return null
        val result = mem.onUserMessage(chatId, messageId, messageUid, text, ts)
        return result.asked.firstOrNull()
    }

    /** Sanad's reply. Stored as segments, never as facts. */
    fun onAssistantReply(chatId: Long, messageId: Long, messageUid: String, text: String, ts: Long) {
        m()?.onAssistantReply(chatId, messageId, messageUid, text, ts)
    }

    /**
     * Before the engine is asked: null means memory has nothing, so the engine answers as usual.
     * A non-null string is the whole answer.
     */
    fun handle(chatId: Long, question: String): String? = m()?.handle(chatId, question)?.text

    fun pendingQuestion(chatId: Long): String? = m()?.pendingQuestion(chatId)

    fun applyAnswer(chatId: Long, text: String): String? = m()?.applyAnswer(chatId, text)

    fun onMessageDeleted(messageUid: String): Int = m()?.onMessageDeleted(messageUid) ?: 0

    /** Call when a chat is deleted, with the id, before or after the rows go — the id is all it needs. */
    fun onChatDeleted(chatId: Long): Int = m()?.onChatDeleted(chatId) ?: 0

    // ---- the fact contract the brains agent codes against -------------------------------------
    fun fact(subject: String): FactService.View? = m()?.facts()?.fact(subject)

    fun history(subject: String): List<FactService.HistoryRow> = m()?.facts()?.history(subject) ?: emptyList()

    fun assumption(subject: String): String? = m()?.facts()?.assumption(subject)

    // ---- settings screens ----------------------------------------------------------------------
    //
    // What each store read hands back, in the store's own vocabulary. It is written here because a
    // screen is written by someone who never opens the store, and three of these are easy to read
    // as something they are not:
    //
    //   recentSegments(limit, chatId)  newest first, both sides of the conversation: his words and
    //                                  Sanad's replies are all segments. Segment.id is what
    //                                  deleteNote takes.
    //   segmentsOfChat(chatId)         every segment of one chat, oldest first, no cap. It feeds
    //                                  deletes, so it must not be capped.
    //   entities()                     every type, not people: person, place, project and day.
    //                                  Keys are "type:slug", so "person:مراتي" is a key, not a name.
    //   entitiesOfType("person")       people only. This is the one a person list wants.
    //   mentionsOf(entityKey)          the segments that named that entity, newest first. Deleting
    //                                  the entity deletes those segments, so a place's key here
    //                                  means notes about a place go with it.
    //   factsLive()                    current facts only, one live version each. factsAll() adds
    //                                  the superseded ones, and a key ending in .old is an archived
    //                                  value: readable as history, never a subject to bind to.
    //   versions(key)                  that fact's history, oldest first. A correction is two
    //                                  versions of one key, never two keys with one version each.
    //   counts()                       rows per table, for the screens that report what is stored.
    fun setPack(name: String, enabled: Boolean) {
        m()?.setPack(name, enabled)
    }

    fun packStates(): Map<String, Boolean> = m()?.packStates() ?: emptyMap()

    fun inventory(limit: Int = 200): List<String> = m()?.store?.let { io.shubham0204.smollmandroid.memory.packs.Privacy.inventory(it, limit) } ?: emptyList()

    /**
     * The same list with the id, because [deleteNote] needs an id and [inventory] does not give one:
     * the screen would have to fetch the list twice and hope both fetches agreed.
     */
    fun notes(limit: Int = 200): List<Pair<Long, String>> =
        m()?.store?.let { store ->
            io.shubham0204.smollmandroid.memory.packs.Privacy.notes(store, limit).map { it.segmentId to it.line }
        } ?: emptyList()

    /** The people something is stored about, by name, for «امسح كل حاجة عنه». */
    fun peopleWithMemories(limit: Int = 200): List<String> =
        m()?.store?.let { store ->
            io.shubham0204.smollmandroid.memory.packs.Privacy.people(store, limit).map { it.name }.distinct()
        } ?: emptyList()

    fun deleteNote(segmentId: Long): Boolean = m()?.store?.let { io.shubham0204.smollmandroid.memory.packs.Privacy.deleteNote(it, segmentId) } ?: false

    /** Takes the key or the name the people list showed, because that is what the screen has. */
    fun deleteEverythingAbout(entityKey: String): Int = m()?.store?.let { io.shubham0204.smollmandroid.memory.packs.Privacy.deleteEverythingAbout(it, entityKey) } ?: 0

    fun wipe(): Map<String, Int> = m()?.store?.let { io.shubham0204.smollmandroid.memory.packs.Privacy.wipe(it) } ?: emptyMap()

    fun exportBackup(appSnapshot: String): String = m()?.store?.let { Backup.export(it, appSnapshot) } ?: ""

    fun restoreBackup(text: String): Backup.Report? = m()?.store?.let { Backup.restore(it, text) }

    fun appPartOfBackup(text: String): String = Backup.appPart(text)

    fun qualityReport(): List<io.shubham0204.smollmandroid.memory.packs.QualityPack.Row> = m()?.qualityReport() ?: emptyList()

    /** Used by the app's tests and by the settings screen: what is in the store right now. */
    fun counts(): Map<String, Int> = m()?.store?.counts() ?: emptyMap()

    fun seed(): MemorySeed.Report? = m()?.store?.let { MemorySeed.import(it) }
}
