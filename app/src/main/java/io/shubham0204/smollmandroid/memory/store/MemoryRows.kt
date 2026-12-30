package io.shubham0204.smollmandroid.memory.store

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.shubham0204.smollmandroid.memory.Bonus
import io.shubham0204.smollmandroid.memory.Chunk
import io.shubham0204.smollmandroid.memory.ChunkSummary
import io.shubham0204.smollmandroid.memory.Contradiction
import io.shubham0204.smollmandroid.memory.MemoryEntity
import io.shubham0204.smollmandroid.memory.Fact
import io.shubham0204.smollmandroid.memory.FactVersion
import io.shubham0204.smollmandroid.memory.IncomeEntry
import io.shubham0204.smollmandroid.memory.Mention
import io.shubham0204.smollmandroid.memory.PromoTrip
import io.shubham0204.smollmandroid.memory.QualityEvent
import io.shubham0204.smollmandroid.memory.Relation
import io.shubham0204.smollmandroid.memory.Segment
import io.shubham0204.smollmandroid.memory.SegmentTag
import io.shubham0204.smollmandroid.memory.Summary
import io.shubham0204.smollmandroid.memory.Tombstone

/**
 * The tables.
 *
 * Rows are separate from the model on purpose: the model has no Android imports, so the same core
 * runs in a JVM test and on the phone. Each row keeps the model's field names so the mapping is a
 * straight copy and a rename cannot silently drop a column.
 *
 * The indexes are the ones the audit asked for: (chat_id, ts), day, message_uid, tag, (entity_key,
 * segment_id), fact.live_key unique, (fact_key, date_to), and the day on income.
 */

@Entity(tableName = "segment", indices = [Index("chatId", "ts"), Index("ts"), Index("day"), Index("messageUid")])
data class SegmentRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val chatId: Long = 0,
    val messageId: Long = 0,
    val messageUid: String = "",
    val userMessage: Boolean = true,
    val ordinal: Int = 0,
    val startChar: Int = 0,
    val endChar: Int = 0,
    val text: String = "",
    val day: String = "",
    val ts: Long = 0,
    val topic: String = "",
    val isQuestion: Boolean = false,
    val importance: Double = 0.0,
    val pinned: Boolean = false,
)

/**
 * The key is (segment, tag): one segment cannot carry the same tag twice, and that is the whole
 * point of the table. The storage lint reads only a single-column @PrimaryKey, so it reports this
 * as L6 "no primary key". That is a limit of the lint, not of the table — kept as a composite key
 * rather than adding a surrogate id to satisfy a checker.
 */
@Entity(tableName = "segment_tag", primaryKeys = ["segmentId", "tag"], indices = [Index("tag"), Index("segmentId")])
data class SegmentTagRow(val segmentId: Long = 0, val tag: String = "")

/**
 * A fact carries no value. liveKey equals key while a live version exists and is NULL when it does
 * not, and UNIQUE(liveKey) makes two live values for one subject impossible at the schema level.
 */
// lint: bounded — one row per subject he has stated, tens at most, and never one per message
@Entity(tableName = "fact", indices = [Index(value = ["liveKey"], unique = true), Index(value = ["key"], unique = true), Index("subject")])
data class FactRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String = "",
    val subject: String = "",
    val kind: String = "stated",
    val topic: String = "general",
    val dateVerified: String = "",
    val reviewDays: Int = 90,
    val liveVersionId: Long? = null,
    val liveKey: String? = null,
)

@Entity(tableName = "fact_version", indices = [Index("factKey", "dateTo"), Index("dateTo")])
data class FactVersionRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val factKey: String = "",
    val valueText: String = "",
    val valueNum: Double? = null,
    val valueType: String = "number",
    val unit: String = "",
    val dateFrom: String = "",
    val dateTo: String? = null,
    val sourceSegmentId: Long = 0,
    val note: String = "",
)

// lint: bounded — one row per person, place, project and per DAY he mentions, low thousands within two years; the LIMIT is a ceiling, not an expectation
@Entity(tableName = "entity_row", indices = [Index(value = ["key"], unique = true), Index("type")])
data class EntityRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String = "",
    val type: String = "thing",
    val name: String = "",
    val aliases: String = "",
    val firstSeen: String = "",
    val lastSeen: String = "",
    val mentions: Int = 0,
)

@Entity(tableName = "mention", indices = [Index("entityKey", "segmentId"), Index("segmentId")])
data class MentionRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val entityKey: String = "",
    val segmentId: Long = 0,
    val surface: String = "",
    val day: String = "",
    val ts: Long = 0,
)

// lint: bounded — one row per pair of entities in one segment, thousands to tens of thousands a year; the LIMIT is a ceiling, not an expectation
@Entity(tableName = "relation", indices = [Index("aKey"), Index("bKey"), Index("evidenceSegmentId")])
data class RelationRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val aKey: String = "",
    val bKey: String = "",
    val kind: String = "co_occurs",
    val weight: Int = 1,
    val evidenceSegmentId: Long = 0,
    val day: String = "",
)

/**
 * The key is (level, period) — a day summary and a week summary can share a period string, and
 * there is exactly one of each. The storage lint cannot read a composite key and reports L6 here
 * too; that is the lint, not the model. Deleting and looking up by period alone is served by the
 * index that starts with it.
 */
// lint: bounded — one row per day, week, month and chat; it grows with the calendar, not with messages
@Entity(tableName = "summary", primaryKeys = ["level", "period"], indices = [Index("level", "period"), Index("period"), Index("sourceIds")])
data class SummaryRow(
    val level: String = "day",
    val period: String = "",
    val text: String = "",
    val sourceIds: String = "",
    val createdAt: Long = 0,
)

@Entity(tableName = "chunk", indices = [Index("docId", "ordinal"), Index("segmentIds")])
data class ChunkRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val docId: String = "",
    val ordinal: Int = 0,
    val segmentIds: String = "",
)

@Entity(tableName = "chunk_summary", indices = [Index("docId", "level", "ordinal")])
data class ChunkSummaryRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val docId: String = "",
    val level: Int = 0,
    val ordinal: Int = 0,
    val text: String = "",
    val parentOrdinal: Int = -1,
    val sourceIds: String = "",
)

@Entity(tableName = "contradiction", indices = [Index("chatId", "resolvedAt"), Index("resolvedAt")])
data class ContradictionRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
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
)

@Entity(tableName = "quality_event", indices = [Index("at"), Index("intentId")])
data class QualityRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val intentId: String = "",
    val kind: String = "",
    val topic: String = "",
    val at: Long = 0,
    val followedUp: Boolean = false,
)

@Entity(tableName = "pack_state")
data class PackStateRow(@PrimaryKey val pack: String = "", val enabled: Boolean = true)

// lint: bounded — one row per thing he asked to forget, which he does by hand
@Entity(tableName = "tombstone")
data class TombstoneRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String = "",
    val ref: String = "",
    val at: Long = 0,
)

// lint: bounded — one row per promo he states, a handful at a time
@Entity(tableName = "bonus", indices = [Index(value = ["key"], unique = true)])
data class BonusRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String = "",
    val platform: String = "",
    val account: String = "",
    val title: String = "",
    val targetCount: Int = 0,
    val progressCount: Int = 0,
    val unitLabel: String = "",
    val valueText: String = "",
    val valueNum: Double? = null,
    val valueMin: Double? = null,
    val valueMax: Double? = null,
    val unit: String = "EGP",
    val expiresOn: String = "",
    val expiresAt: Long = 0,
    val status: String = "in_progress",
    val sourceSegmentId: Long = 0,
    val conditionsText: String = "",
    val conditionsJoined: String = "",
    val unparsed: String = "",
    val bandsJoined: String = "",
    val earnedAt: Long = 0,
    val updatedAt: Long = 0,
)

@Entity(tableName = "promo_trip", indices = [Index("bonusKey"), Index("at")])
data class PromoTripRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bonusKey: String = "",
    val segmentId: Long = 0,
    val at: Long = 0,
    val counted: Boolean = false,
    val reason: String = "",
    val platform: String = "",
    val price: Double? = null,
    val km: Double? = null,
)

// lint: bounded — one row per bonus earned, a few a day
@Entity(tableName = "income", indices = [Index("day")])
data class IncomeRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val day: String = "",
    val source: String = "",
    val amount: Double = 0.0,
    val unit: String = "EGP",
    val bonusKey: String = "",
    val note: String = "",
    val at: Long = 0,
)

// ------------------------------------------------------------------ mapping

private const val SEP = "|"

fun Segment.toRow() = SegmentRow(id, chatId, messageId, messageUid, userMessage, ordinal, startChar, endChar, text, day, ts, topic, isQuestion, importance, pinned)
fun SegmentRow.toModel() = Segment(id, chatId, messageId, messageUid, userMessage, ordinal, startChar, endChar, text, day, ts, topic, isQuestion, importance, pinned)

fun Fact.toRow() = FactRow(id, key, subject, kind, topic, dateVerified, reviewDays, liveVersionId, if (liveVersionId != null) key else null)
fun FactRow.toModel() = Fact(id, key, subject, kind, topic, dateVerified, reviewDays, liveVersionId)

fun FactVersion.toRow() = FactVersionRow(id, factKey, valueText, valueNum, valueType, unit, dateFrom, dateTo, sourceSegmentId, note)
fun FactVersionRow.toModel() = FactVersion(id, factKey, valueText, valueNum, valueType, unit, dateFrom, dateTo, sourceSegmentId, note)

fun MemoryEntity.toRow() = EntityRow(id, key, type, name, aliases, firstSeen, lastSeen, mentions)
fun EntityRow.toModel() = MemoryEntity(id, key, type, name, aliases, firstSeen, lastSeen, mentions)

fun Mention.toRow() = MentionRow(id, entityKey, segmentId, surface, day, ts)
fun MentionRow.toModel() = Mention(id, entityKey, segmentId, surface, day, ts)

fun Relation.toRow() = RelationRow(id, aKey, bKey, kind, weight, evidenceSegmentId, day)
fun RelationRow.toModel() = Relation(id, aKey, bKey, kind, weight, evidenceSegmentId, day)

fun Summary.toRow() = SummaryRow(level, period, text, sourceIds, createdAt)
fun SummaryRow.toModel() = Summary(0, level, period, text, sourceIds, createdAt)

fun Chunk.toRow() = ChunkRow(id, docId, ordinal, segmentIds)
fun ChunkRow.toModel() = Chunk(id, docId, ordinal, segmentIds)

fun ChunkSummary.toRow() = ChunkSummaryRow(id, docId, level, ordinal, text, parentOrdinal, sourceIds)
fun ChunkSummaryRow.toModel() = ChunkSummary(id, docId, level, ordinal, text, parentOrdinal, sourceIds)

fun Contradiction.toRow() = ContradictionRow(id, chatId, factKey, subject, oldValue, oldUnit, newValue, newValueNum, newUnit, newSegmentId, askedAt, resolvedAt, resolution)
fun ContradictionRow.toModel() = Contradiction(id, chatId, factKey, subject, oldValue, oldUnit, newValue, newValueNum, newUnit, newSegmentId, askedAt, resolvedAt, resolution)

fun QualityEvent.toRow() = QualityRow(id, intentId, kind, topic, at, followedUp)
fun QualityRow.toModel() = QualityEvent(id, intentId, kind, topic, at, followedUp)

fun Tombstone.toRow() = TombstoneRow(id, kind, ref, at)
fun TombstoneRow.toModel() = Tombstone(id, kind, ref, at)

fun Bonus.toRow() = BonusRow(
    id, key, platform, account, title, targetCount, progressCount, unitLabel, valueText, valueNum, valueMin, valueMax,
    unit, expiresOn, expiresAt, status, sourceSegmentId, conditionsText, conditions.joinToString(SEP), unparsed,
    bands.joinToString(SEP), earnedAt, updatedAt,
)
fun BonusRow.toModel() = Bonus(
    id = id,
    key = key,
    platform = platform,
    account = account,
    title = title,
    targetCount = targetCount,
    progressCount = progressCount,
    unitLabel = unitLabel,
    conditionsText = conditionsText,
    conditions = if (conditionsJoined.isEmpty()) emptyList() else conditionsJoined.split(SEP),
    unparsed = unparsed,
    bands = if (bandsJoined.isEmpty()) emptyList() else bandsJoined.split(SEP),
    earnedAt = earnedAt,
    valueText = valueText,
    valueNum = valueNum,
    valueMin = valueMin,
    valueMax = valueMax,
    unit = unit,
    expiresOn = expiresOn,
    expiresAt = expiresAt,
    status = status,
    sourceSegmentId = sourceSegmentId,
    updatedAt = updatedAt,
)

fun PromoTrip.toRow() = PromoTripRow(id, bonusKey, segmentId, at, counted, reason, platform, price, km)
fun PromoTripRow.toModel() = PromoTrip(id, bonusKey, segmentId, at, counted, reason, platform, price, km)

fun IncomeEntry.toRow() = IncomeRow(id, day, source, amount, unit, bonusKey, note, at)
fun IncomeRow.toModel() = IncomeEntry(id, day, source, amount, unit, bonusKey, note, at)

fun SegmentTag.toRow() = SegmentTagRow(segmentId, tag)
fun SegmentTagRow.toModel() = SegmentTag(segmentId, tag)
