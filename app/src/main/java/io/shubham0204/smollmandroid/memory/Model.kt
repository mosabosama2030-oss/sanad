/*
 * MEMORY PACKAGE RULE — every multi-write path opens a transaction.
 *
 * Capture writes a segment, its tags, its mentions, its facts and its relations. A delete writes
 * across a dozen tables. Chunking and the hierarchy write chunks and summaries in a loop. Any of
 * them stopping halfway would leave the store inconsistent, and for a delete that means the privacy
 * screen promising something untrue.
 *
 * So: wrap it in store.transaction { } — no exceptions, and a new write path without one is a bug,
 * not a style choice.
 *
 * And: a limit belongs on a read for display, never on a read that feeds a delete. A bounded read
 * that feeds a destructive path is a silent partial delete waiting for a table to get big enough —
 * the caller reports success and the rows past the limit are still there. Every wrapped path has a rollback test in the harness: it throws halfway and
 * asserts the store reads exactly as it did before.
 */
package io.shubham0204.smollmandroid.memory

import kotlinx.serialization.Serializable

/**
 * The memory model. One row per thing that was said, never a paraphrase, and every derived record
 * points back to the segment it came from. Nothing here is written twice: a note is a segment, a
 * fact points at a segment, a summary lists segment ids.
 */

const val TOPIC_WORK = "work"
const val TOPIC_MONEY = "money"
const val TOPIC_TIME = "time"
const val TOPIC_HOME = "home"
const val TOPIC_FAMILY = "family"
const val TOPIC_HEALTH = "health"
const val TOPIC_PROJECTS = "projects"
const val TOPIC_EDUCATION = "education"
const val TOPIC_GENERAL = "general"

val ALL_TOPICS = listOf(TOPIC_WORK, TOPIC_MONEY, TOPIC_TIME, TOPIC_HOME, TOPIC_FAMILY, TOPIC_HEALTH, TOPIC_PROJECTS, TOPIC_EDUCATION)

/** A sentence unit of a message: verbatim, with its exact place in the original. */
@Serializable
data class Segment(
    val id: Long = 0,
    val chatId: Long = 0,
    val messageId: Long = 0,
    /** The original message's stable id, so a segment from another database file is still traceable. */
    val messageUid: String = "",
    val userMessage: Boolean = true,
    val ordinal: Int = 0,
    val startChar: Int = 0,
    val endChar: Int = 0,
    val text: String = "",
    val day: String = "",
    val ts: Long = 0,
    val topic: String = TOPIC_GENERAL,
    val isQuestion: Boolean = false,
    val importance: Double = 0.0,
    val pinned: Boolean = false,
)

/** A free tag on a segment, in its own table so «كل حاجة عن المعادي» is an index hit, not a scan. */
@Serializable
data class SegmentTag(val segmentId: Long = 0, val tag: String = "")

/**
 * A typed fact: the subject, and a pointer to the version that is live right now.
 *
 * The value itself lives only in fact_version, so there is one place a value can be read from and
 * no way for the fact row and its history to disagree. status is not a column: a fact with a
 * liveVersionId is current, a fact without one is fully superseded.
 */
@Serializable
data class Fact(
    val id: Long = 0,
    val key: String = "",
    val subject: String = "",
    val kind: String = "stated",
    val topic: String = TOPIC_GENERAL,
    val dateVerified: String = "",
    val reviewDays: Int = 90,
    val liveVersionId: Long? = null,
) {
    val isLive: Boolean get() = liveVersionId != null

    companion object {
        const val KIND_STATED = "stated"
        const val KIND_DERIVED = "derived"
        const val KIND_ASSUMPTION = "assumption"
    }
}

/** One version of a fact. The current version has dateTo == null. */
@Serializable
data class FactVersion(
    val id: Long = 0,
    val factKey: String = "",
    val valueText: String = "",
    /** NULL whenever the value is not a single number: a range, a percentage in prose, a sentence. */
    val valueNum: Double? = null,
    /** number | range | text — what the value is, so arithmetic can refuse the ones that are not numbers. */
    val valueType: String = "number",
    val unit: String = "",
    val dateFrom: String = "",
    val dateTo: String? = null,
    val sourceSegmentId: Long = 0,
    val note: String = "",
)

@Serializable
data class MemoryEntity(
    val id: Long = 0,
    val key: String = "",
    val type: String = "thing",
    val name: String = "",
    val aliases: String = "",
    val firstSeen: String = "",
    val lastSeen: String = "",
    val mentions: Int = 0,
) {
    fun aliasList(): List<String> = if (aliases.isEmpty()) emptyList() else aliases.split('|').filter { it.isNotEmpty() }
}

@Serializable
data class Mention(
    val id: Long = 0,
    val entityKey: String = "",
    val segmentId: Long = 0,
    val surface: String = "",
    val day: String = "",
    val ts: Long = 0,
)

/** A link between two entities, with the segment that created it. Never a bare claim. */
@Serializable
data class Relation(
    val id: Long = 0,
    val aKey: String = "",
    val bKey: String = "",
    val kind: String = "co_occurs",
    val weight: Int = 1,
    val evidenceSegmentId: Long = 0,
    val day: String = "",
)

/** An extractive summary of a period, a chunk or a whole document. Lists the segments it came from. */
@Serializable
data class Summary(
    val id: Long = 0,
    val level: String = "day",
    val period: String = "",
    val text: String = "",
    val sourceIds: String = "",
    val createdAt: Long = 0,
) {
    fun sources(): List<Long> = if (sourceIds.isEmpty()) emptyList() else sourceIds.split(',').mapNotNull { it.toLongOrNull() }
}

/**
 * A slice of a long input, overlapping the next one so a fact on the boundary is whole somewhere.
 * It holds segment ids, not text: the words stay in one place.
 */
@Serializable
data class Chunk(
    val id: Long = 0,
    val docId: String = "",
    val ordinal: Int = 0,
    val segmentIds: String = "",
) {
    fun ids(): List<Long> = if (segmentIds.isEmpty()) emptyList() else segmentIds.split(',').mapNotNull { it.toLongOrNull() }
}

@Serializable
data class ChunkSummary(
    val id: Long = 0,
    val docId: String = "",
    val level: Int = 0,
    val ordinal: Int = 0,
    val text: String = "",
    val parentOrdinal: Int = -1,
    val sourceIds: String = "",
)

/** Two live values for one subject. Never resolved silently. */
@Serializable
data class Contradiction(
    val id: Long = 0,
    val chatId: Long = 0,
    val factKey: String = "",
    val subject: String = "",
    val oldValue: String = "",
    val oldUnit: String = "",
    val newValue: String = "",
    val newValueNum: Double? = null,
    val newUnit: String = "",
    val newSegmentId: Long = 0,
    val askedAt: Long = 0,
    val resolvedAt: Long = 0,
    val resolution: String = "",
) {
    val isOpen: Boolean get() = resolvedAt == 0L
}

/**
 * A promo: a target, a counter, a value and an expiry. «مكسب ضايع» is computed from these, never
 * stored, because a stored one would go stale the moment he finishes a trip.
 */
@Serializable
data class Bonus(
    val id: Long = 0,
    val key: String = "",
    val platform: String = "",
    /** Which account on that platform. A counter never mixes two accounts: that is a bonus he chases and misses. */
    val account: String = "",
    val title: String = "",
    /** Any target he states. Nothing in the model assumes 10, or 100, or trips. */
    val targetCount: Int = 0,
    val progressCount: Int = 0,
    /** What the target counts, in his word: «رحلة», «مشوار», «ساعة». Empty when he did not say. */
    val unitLabel: String = "",
    /** His sentence about the conditions, verbatim. Never replaced by our reading of it. */
    val conditionsText: String = "",
    /** The structured reading, as tokens: platform:Uber, min_km:5, window:06:00-10:00, min_price:40. */
    val conditions: List<String> = emptyList(),
    /** Whatever we could not read, kept word for word so it can be asked about instead of ignored. */
    val unparsed: String = "",
    /** Time bands with their own value: «06:00-10:00=16». A bonus that changes by the hour lives here. */
    val bands: List<String> = emptyList(),
    /** When it was earned, so its income entry is written once and not on every later trip. */
    val earnedAt: Long = 0,
    val valueText: String = "",
    val valueNum: Double? = null,
    val valueMin: Double? = null,
    val valueMax: Double? = null,
    val unit: String = "EGP",
    /** A date he gave, or a time he gave («لحد ٦ المغرب»), whichever he said. */
    val expiresOn: String = "",
    val expiresAt: Long = 0,
    val status: String = STATUS_IN_PROGRESS,
    val sourceSegmentId: Long = 0,
    val updatedAt: Long = 0,
) {
    companion object {
        const val STATUS_IN_PROGRESS = "in_progress"
        const val STATUS_ACHIEVED = "achieved"
        const val STATUS_MISSED = "missed"
    }
}

/**
 * Money that landed. A bonus that is earned becomes one of these, and the day's total is the sum of
 * them — the counter that earned it stays scoped to its own account.
 */
@Serializable
data class IncomeEntry(
    val id: Long = 0,
    val day: String = "",
    val source: String = "",
    val amount: Double = 0.0,
    val unit: String = "EGP",
    val bonusKey: String = "",
    val note: String = "",
    val at: Long = 0,
)

/** One trip offered against a promo: counted or skipped, with the reason, so a wrong rule is visible. */
@Serializable
data class PromoTrip(
    val id: Long = 0,
    val bonusKey: String = "",
    val segmentId: Long = 0,
    val at: Long = 0,
    val counted: Boolean = false,
    val reason: String = "",
    val platform: String = "",
    val price: Double? = null,
    val km: Double? = null,
)

@Serializable
data class QualityEvent(
    val id: Long = 0,
    val intentId: String = "",
    val kind: String = "",
    val topic: String = "",
    val at: Long = 0,
    val followedUp: Boolean = false,
)

@Serializable
data class Tombstone(
    val id: Long = 0,
    val kind: String = "",
    val ref: String = "",
    val at: Long = 0,
)

/** What a pack answers with, or null when it has nothing to say. */
@Serializable
data class MemoryAnswer(
    val text: String,
    val pack: String,
    val sources: List<Long> = emptyList(),
)
