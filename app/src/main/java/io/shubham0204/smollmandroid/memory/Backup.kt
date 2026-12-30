package io.shubham0204.smollmandroid.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One file he can move to a new phone.
 *
 * Losing the device is the realistic disaster, so the backup carries everything the memory knows —
 * segments, tags, facts and their versions, entities, mentions, relations, summaries, chunks, open
 * questions, quality rows, pack switches — and, injected by the app, its own database snapshot for
 * chats, folders, tasks and models. Two files exported at different moments can disagree, so the
 * app's snapshot goes inside this one, taken in the same call.
 */
@Serializable
data class Snapshot(
    val version: Int = 1,
    val createdAt: Long = 0,
    val segments: List<Segment> = emptyList(),
    val tags: List<SegmentTag> = emptyList(),
    val facts: List<Fact> = emptyList(),
    val versions: List<FactVersion> = emptyList(),
    val entities: List<MemoryEntity> = emptyList(),
    val mentions: List<Mention> = emptyList(),
    val relations: List<Relation> = emptyList(),
    val summaries: List<Summary> = emptyList(),
    val chunks: List<Chunk> = emptyList(),
    val chunkSummaries: List<ChunkSummary> = emptyList(),
    val contradictions: List<Contradiction> = emptyList(),
    val quality: List<QualityEvent> = emptyList(),
    val packs: Map<String, Boolean> = emptyMap(),
    val tombstones: List<Tombstone> = emptyList(),
    val bonuses: List<Bonus> = emptyList(),
    val promoTrips: List<PromoTrip> = emptyList(),
    val incomes: List<IncomeEntry> = emptyList(),
    /** The app's own snapshot (chats, folders, tasks, models), produced by the app agent's call. */
    val app: String = "",
)

object Backup {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    data class Report(
        val segments: Int,
        val facts: Int,
        val versions: Int,
        val entities: Int,
        val summaries: Int,
        val appBytes: Int,
        /** True when the file was refused and the store was left exactly as it was. */
        val refused: Boolean = false,
        val rejected: Int = 0,
        val question: String? = null,
        val rejectedKeys: List<String> = emptyList(),
    )

    /** Everything, in one object, so the file cannot be half of one database and half of another. */
    fun snapshot(store: MemoryStore, appSnapshot: String = "", now: Long = System.currentTimeMillis()): Snapshot {
        val segs = store.recentSegments(Int.MAX_VALUE)
        val facts = store.factsAll()
        val ents = store.entities()
        val vers = facts.flatMap { store.versions(it.key) }
        return Snapshot(
            createdAt = now,
            segments = segs,
            tags = segs.flatMap { s -> store.tagsOf(s.id).map { SegmentTag(s.id, it) } },
            facts = facts,
            versions = vers,
            entities = ents,
            mentions = ents.flatMap { store.mentionsOf(it.key) },
            relations = store.relations(),
            summaries = listOf("day", "week", "month").flatMap { store.summaries(it, Int.MAX_VALUE) },
            chunks = segs.map { it.chatId }.distinct().flatMap { c -> store.chunksOf("chat:$c") },
            chunkSummaries = segs.map { it.chatId }.distinct().flatMap { c -> store.chunkSummaries("chat:$c") },
            contradictions = store.openContradictions(-1),
            quality = store.qualityEvents(Int.MAX_VALUE),
            packs = store.packStates(),
            tombstones = store.tombstones(),
            bonuses = store.bonuses(),
            promoTrips = store.bonuses().flatMap { store.promoTrips(it.key) },
            incomes = store.allIncomes(),
            app = appSnapshot,
        )
    }

    fun export(store: MemoryStore, appSnapshot: String = ""): String = json.encodeToString(Snapshot.serializer(), snapshot(store, appSnapshot))

    /**
     * Restore. It replaces the store rather than merging: merging two histories of one fact is how a
     * wrong value gets in.
     *
     * It parses and validates FIRST, and it refuses rather than clearing on trust. Snapshot is all
     * defaults with ignoreUnknownKeys, so `{}` parses as a perfectly valid empty backup — and an
     * empty backup restored over a real store would empty his memory and report success. A restore
     * that can silently destroy what it was meant to save is worse than no restore at all.
     */
    fun restore(store: MemoryStore, text: String, force: Boolean = false): Report {
        val snap = try {
            json.decodeFromString(Snapshot.serializer(), text)
        } catch (e: Exception) {
            return Report(0, 0, 0, 0, 0, 0, refused = true, question = "الملف مش مقروء كنسخة احتياطية. مغيرتش حاجة.")
        }
        val incoming = snap.segments.size + snap.facts.size + snap.versions.size + snap.entities.size + snap.bonuses.size
        val existing = store.segmentCount() + store.factsAll().size
        if (incoming == 0 && existing > 0 && !force) {
            return Report(
                snap.segments.size, snap.facts.size, snap.versions.size, snap.entities.size, snap.summaries.size, snap.app.length,
                refused = true,
                question = "الملف ده فاضي: صفر ملاحظات وصفر حقائق، وعندك $existing متسجلين. أرجّع الفاضي وأمسح اللي موجود؟",
            )
        }
        val kept = snap.facts.filter { validSubject(it.subject) }
        val rejectedFacts = snap.facts.filter { !validSubject(it.subject) }
        val rejected = rejectedFacts.size
        return store.transaction {
            store.clearAll()
            for (s in snap.segments) store.insertSegment(s.copy(id = s.id), snap.tags.filter { it.segmentId == s.id }.map { it.tag })
            for (f in kept) store.insertFact(f)
            val keptVersions = snap.versions.filter { v -> kept.any { it.key == v.factKey } }
            for (v in keptVersions) store.insertVersion(v)
            for (e in snap.entities) store.insertEntity(e)
            for (m in snap.mentions) store.insertMention(m)
            for (r in snap.relations) store.insertRelation(r)
            for (s in snap.summaries) store.upsertSummary(s)
            for (c in snap.chunks) store.insertChunk(c)
            for (c in snap.chunkSummaries) store.insertChunkSummary(c)
            for (c in snap.contradictions) store.insertContradiction(c)
            for (q in snap.quality) store.insertQuality(q)
            for ((k, v) in snap.packs) store.setPackEnabled(k, v)
            for (t in snap.tombstones) store.insertTombstone(t)
            for (b in snap.bonuses) store.insertBonus(b)
            for (t in snap.promoTrips) store.insertPromoTrip(t)
            for (i in snap.incomes) store.insertIncome(i)
            Report(kept.size, kept.size, keptVersions.size, snap.entities.size, snap.summaries.size, snap.app.length, rejected = rejected, rejectedKeys = rejectedFacts.map { it.key + " = " + it.subject })
        }
    }

    /**
     * The same rule the extractor uses for a new subject: one or two content words, never a clause.
     * A restore is a way into the store like any other, so it gets the same check.
     */
    fun validSubject(subject: String): Boolean {
        if (subject.isBlank()) return false
        val norm = Text.normalise(subject)
        val words = Text.contentWords(norm)
        if (words.isEmpty() || words.size > 4) return false
        // A subject is a name for a thing. If it carries a day, a place, or a verb from the sentence
        // around it, it is a clause that was mistaken for a subject.
        val hasDay = listOf("النهارده", "امبارح", "بكره", "اليوم").any { norm.contains(it) }
        val hasPlace = Classifier.PLACES.any { norm.contains(Text.normalise(it)) }
        val hasGlue = Text.words(norm).any { Text.isVerbGlue(it) }
        return !(hasDay || hasPlace || hasGlue)
    }

    /** The app's own part, handed back so it can restore chats, folders, tasks and models. */
    fun appPart(text: String): String = json.decodeFromString(Snapshot.serializer(), text).app

    /** A restore that silently loses a fact is worse than no restore, so it is checked. */
    fun verify(before: Snapshot, store: MemoryStore): List<String> {
        val problems = ArrayList<String>()
        if (store.segmentCount() != before.segments.size) problems.add("segments ${store.segmentCount()} != ${before.segments.size}")
        if (store.factsAll().size != before.facts.size) problems.add("facts ${store.factsAll().size} != ${before.facts.size}")
        if (store.entities().size != before.entities.size) problems.add("entities ${store.entities().size} != ${before.entities.size}")
        for (f in before.facts) {
            val v = store.liveVersion(f.key)
            val was = before.versions.firstOrNull { it.factKey == f.key && it.dateTo == null }
            if (was != null && v?.valueText != was.valueText) problems.add("fact ${f.key} value ${v?.valueText} != ${was.valueText}")
        }
        return problems
    }
}
