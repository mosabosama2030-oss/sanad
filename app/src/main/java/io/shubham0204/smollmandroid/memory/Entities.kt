package io.shubham0204.smollmandroid.memory

import java.time.LocalDate

/**
 * People, places, projects and days as pages, beside the topic taxonomy rather than inside it.
 *
 * A note can be filed under work and still belong to المعادي and to his wife. The entity layer is
 * what makes «إيه اللي فاكره عن …» answer from the thing he named instead of the topic he was in.
 */
class EntityResolver(private val store: MemoryStore) {

    data class Found(val surface: String, val type: String)

    /** What this text names, from the gazetteers plus anything already known by an alias. */
    fun found(raw: String, today: LocalDate): List<Found> {
        val n = " " + Text.normalise(raw) + " "
        val out = LinkedHashMap<String, Found>()

        for (p in Classifier.PLACES) {
            val pn = Text.normalise(p)
            if (n.contains(" $pn ") || n.contains(" $pn،") || n.contains(" $pn.")) out.putIfAbsent(slugOf(p), Found(p, "place"))
        }
        for (p in Classifier.FAMILY_WORDS) {
            val pn = Text.normalise(p)
            if (n.contains(" $pn ")) out.putIfAbsent(slugOf(p), Found(p, "person"))
        }
        for (p in Classifier.PROJECT_WORDS) {
            val pn = Text.normalise(p)
            if (n.contains(" $pn ") || n.contains(" $pn،")) out.putIfAbsent(slugOf(p), Found(p, "project"))
        }
        for (e in store.entities()) {
            if (e.type == "day") continue
            val forms = listOf(e.name) + e.aliasList()
            for (f in forms) {
                val fn = Text.normalise(f)
                if (fn.length < 3) continue
                if (n.contains(" $fn ") || n.contains(" $fn،")) {
                    out.putIfAbsent(e.key, Found(f, e.type))
                    break
                }
            }
        }
        Days.dayIn(raw, today)?.let { d -> out.putIfAbsent("day:$d", Found(d, "day")) }
        return out.values.toList()
    }

    private fun slugOf(surface: String): String = Text.slug(surface)

    /**
     * Resolve a surface form to one entity, merging variants rather than creating near-duplicates:
     * المعادي and المعادى, مصعب and مصعب., فليت كوماندر and فليت كوماندر.
     */
    fun resolve(surface: String, type: String, day: String, ts: Long): MemoryEntity =
        store.transaction { resolveIn(surface, type, day, ts) }

    // tx-inherited: resolve() opens the transaction and calls this
    private fun resolveIn(surface: String, type: String, day: String, ts: Long): MemoryEntity {
        val key = if (type == "day") "day:$surface" else type + ":" + Text.slug(surface)
        store.entity(key)?.let { e ->
            store.updateEntity(e.copy(lastSeen = day, mentions = e.mentions + 1))
            return e.copy(lastSeen = day, mentions = e.mentions + 1)
        }
        // A variant: same words after stemming, or an alias already recorded.
        val target = Text.contentWords(surface).toSet()
        for (e in store.entities()) {
            if (e.type != type) continue
            val forms = listOf(e.name) + e.aliasList()
            for (f in forms) {
                if (Text.contentWords(f).toSet() == target && target.isNotEmpty()) {
                    val aliases = (e.aliasList() + surface).distinct().joinToString("|")
                    val merged = e.copy(aliases = aliases, lastSeen = day, mentions = e.mentions + 1)
                    store.updateEntity(merged)
                    return merged
                }
            }
        }
        val created = MemoryEntity(key = key, type = type, name = surface, aliases = "", firstSeen = day, lastSeen = day, mentions = 1)
        val id = store.insertEntity(created)
        return created.copy(id = id)
    }
}

/** How much a segment deserves to survive decay. Pinning beats everything. */
object Importance {

    const val PINNED = 1.0

    fun score(s: Segment, store: MemoryStore, carriesFact: Boolean = false): Double {
        if (s.pinned) return PINNED
        var v = if (s.isQuestion) 0.2 else 0.55
        if (carriesFact) v += 0.3
        // A subject he keeps coming back to matters more than a one-off remark.
        val prior = store.segmentsOfDay(s.day, limit = 200).count { it.topic == s.topic }
        v += minOf(0.15, prior * 0.02)
        return minOf(0.95, v)
    }

    /**
     * Retrieval weight: importance decaying with age, at a speed that depends on what it is. A
     * stated fact fades slowly, a passing remark fades fast, a pinned item never fades.
     */
    fun weight(s: Segment, today: LocalDate): Double {
        if (s.pinned) return PINNED
        val day = Days.parse(s.day) ?: return s.importance
        val age = java.time.temporal.ChronoUnit.DAYS.between(day, today).coerceAtLeast(0)
        val halfLife = if (s.importance >= 0.8) 180.0 else if (s.isQuestion) 14.0 else 45.0
        val decay = Math.pow(0.5, age / halfLife)
        return s.importance * decay
    }
}
