package io.shubham0204.smollmandroid.memory.harness

import io.shubham0204.smollmandroid.memory.*
import io.shubham0204.smollmandroid.memory.packs.Pack
import io.shubham0204.smollmandroid.memory.packs.Privacy
import io.shubham0204.smollmandroid.memory.packs.RelationsPack
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private var passed = 0
private var failed = 0
private val failures = ArrayList<String>()

fun check(name: String, body: () -> Boolean) {
    val t0 = System.nanoTime()
    val ok = try { body() } catch (e: Throwable) { println("   ! exception: ${e.javaClass.simpleName}: ${e.message}"); false }
    val ms = (System.nanoTime() - t0) / 1_000_000
    if (ok) { passed++; println("PASS  $name  (${ms}ms)") } else { failed++; failures.add(name); println("FAIL  $name  (${ms}ms)") }
}

val zone: ZoneId = ZoneId.systemDefault()
fun ts(d: LocalDate, h: Int = 10, m: Int = 0): Long = LocalDateTime.of(d, java.time.LocalTime.of(h, m)).atZone(zone).toInstant().toEpochMilli()

/** A clean store, seeded, with a fixed clock. Every scenario gets its own so tests cannot lean on each other. */
class Fx(val day: LocalDate = LocalDate.of(2026, 12, 30), seed: Boolean = true) {
    val store = InMemoryStore()
    var now: Long = ts(day, 10)
    val mem = Memory(store) { now }
    init { if (seed) MemorySeed.import(store) }
    fun say(text: String, uid: String = "u" + counter++, at: Long = ts(day, 10)): Capture.Result =
        mem.onUserMessage(1, 0, uid, text, at)
    companion object { var counter = 0 }
}

fun PackContext(f: Fx, day: java.time.LocalDate) = Pack.Context(today = day, chatId = 1, store = f.store)

fun main(args: Array<String>) {
    if (args.contains("debug")) { debug(); return }
    val day = LocalDate.of(2026, 12, 30)

    // ---------------------------------------------------------------- segmenter
    check("segmenter keeps a decimal whole") {
        val s = Segmenter.split("البنزين بقى ١٢٫٥ جنيه في الكيلو")
        s.size == 1 && s[0].text.contains("١٢٫٥")
    }
    check("segmenter keeps a time whole") {
        val s = Segmenter.split("الموعد ٨:٣٠ الصبح. وبعدين هروح الشغل")
        s.size == 2 && s[0].text.contains("٨:٣٠") && s[1].text.startsWith("وبعدين")
    }
    check("segmenter offsets point at the original text") {
        val raw = "أنا رايح المعادي الساعة ٨:٣٠. الشيفت النهاردة كويس، وبعدين هرجع البيت."
        Segmenter.split(raw).all { raw.substring(it.start, it.end) == it.text }
    }
    check("segmenter splits a long run-on message") {
        val raw = (1..40).joinToString(" ") { "كلمة$it" }
        Segmenter.split(raw).size >= 2
    }
    check("segmenter does not split a short clause on a comma") {
        Segmenter.split("البنزين، الإيجار، والمية ٥٠٠ جنيه").size == 1
    }
    check("segmenter keeps a date whole") {
        Segmenter.split("الشيفت 2026-12-30 كان كويس").size == 1
    }

    // ---------------------------------------------------------------- notes and facts
    check("a new subject with a number and a unit becomes a live fact") {
        val f = Fx(day)
        val r = f.say("الغسيل بقى ٥٠ جنيه")
        val fact = f.store.factsLive().firstOrNull { it.key.contains("غسيل") }
        r.facts.isNotEmpty() && fact != null && f.store.liveVersion(fact.key)?.valueNum == 50.0
    }
    check("a number with no subject is asked about, not typed") {
        val f = Fx(day)
        val r = f.say("بقى ٤٥٠")
        r.facts.isEmpty() && r.asked.isNotEmpty()
    }
    check("a number with no unit and no known subject is asked about") {
        val f = Fx(day)
        val r = f.say("الرحلة كانت ٣٥ النهاردة")
        r.facts.isEmpty() && r.asked.isNotEmpty()
    }
    check("the note itself is stored even when the number is not typed") {
        val f = Fx(day)
        f.say("بقى ٤٥٠")
        f.store.segmentCount() == 1 && f.store.recentSegments(5).first().text == "بقى ٤٥٠"
    }
    check("a contradiction is held and he is asked which one, in his own numbers") {
        val f = Fx(day)
        val r = f.say("البنزين بقى ٣٢٠")
        r.contradiction != null && f.store.liveVersion("work.fuel_per_shift")?.valueNum == 300.0 &&
            r.asked.first().contains("٣٠٠") && r.asked.first().contains("٣٢٠")
    }
    check("answering «الجديد» switches the live value and keeps the old as history") {
        val f = Fx(day)
        f.say("البنزين بقى ٣٢٠")
        val q = f.mem.pendingQuestion(1)
        val reply = f.mem.applyAnswer(1, "الجديد")
        val v = f.mem.facts().fact("البنزين في الشيفت")
        q != null && reply != null && v != null && v.numeric && v.value.startsWith("320") && reply.contains("٣٢٠")
    }
    check("answering «القديم» keeps the old value live") {
        val f = Fx(day)
        f.say("البنزين بقى ٣٢٠")
        f.mem.applyAnswer(1, "القديم")
        f.store.liveVersion("work.fuel_per_shift")?.valueNum == 300.0
    }
    check("a reply that is neither keeps the question open") {
        val f = Fx(day)
        f.say("البنزين بقى ٣٢٠")
        val reply = f.mem.applyAnswer(1, "مش فاهم")
        reply == null && f.mem.pendingQuestion(1) != null
    }
    check("history keeps both values with their dates") {
        val f = Fx(day)
        f.say("البنزين بقى ٣٢٠")
        f.mem.applyAnswer(1, "الجديد")
        val h = f.mem.facts().history("البنزين في الشيفت")
        h.size >= 2 && h.any { it.value == "250" } && h.any { it.value == "320" } && h.any { it.dateTo != null }
    }
    check("a superseded seed value is one subject with two versions") {
        val f = Fx(day)
        f.store.factsLive().count { it.subject.contains("البنزين في الشيفت") } == 1 &&
            f.store.versions("work.fuel_per_shift").size == 2 &&
            f.store.versions("work.fuel_per_shift").none { it.factKey == "work.fuel_per_shift.old" }
    }
    check("non-numeric seed values carry no number") {
        val f = Fx(day)
        val v = f.store.liveVersion("work.didi_bonus")
        v != null && v.valueNum == null && v.valueType != "number"
    }
    check("repeating the same value is a confirmation, not a contradiction") {
        val f = Fx(day)
        val r = f.say("هدف الشيفت ١٠٠٠ جنيه")
        r.contradiction == null && f.store.liveVersion("work.target_net_per_shift")?.valueNum == 1000.0
    }
    check("a question never writes a fact") {
        val f = Fx(day)
        f.say("البنزين بكام؟")
        f.store.versions("work.fuel_per_shift").size == 2
    }

    // ---------------------------------------------------------------- idempotency and deletion
    check("the same message uid never becomes two notes") {
        val f = Fx(day)
        f.say("أنا في المعادي النهاردة", "u9")
        val mid = f.store.segmentCount()
        f.say("أنا في المعادي النهاردة", "u9")
        mid == 1 && f.store.segmentCount() == mid
    }
    check("an edited message replaces its notes") {
        val f = Fx(day)
        f.say("أنا في المعادي النهاردة", "u9")
        f.say("أنا في المهندسين النهاردة", "u9")
        val texts = f.store.segmentsOfMessage("u9").map { it.text }
        f.store.segmentCount() == 1 && texts.any { it.contains("المهندسين") } && texts.none { it.contains("المعادي") }
    }
    check("deleting a message deletes its notes and the summaries that quoted them") {
        val f = Fx(day)
        f.say("البنزين بقى ٣٢٠", "u9")
        f.mem.handle(1, "إيه اللي حصل النهاردة")
        val before = f.store.summaries("day").size
        f.mem.onMessageDeleted("u9")
        f.store.segmentsOfMessage("u9").isEmpty() && before == 1 && f.store.summaries("day").isEmpty()
    }

    // ---------------------------------------------------------------- time pack
    check("the day summary answers from the notes") {
        val f = Fx(day)
        f.say("البنزين بقى ٣٢٠")
        val ans = f.mem.handle(1, "إيه اللي حصل النهاردة")
        ans != null && ans.pack == "time" && ans.text.contains("•")
    }
    check("the week summary answers from last week's notes") {
        val f = Fx(day)
        f.say("دفعت إيجار الشقة ٤٠٠٠ جنيه", at = ts(LocalDate.of(2026, 12, 23), 12))
        val ans = f.mem.handle(1, "إيه اللي حصل الأسبوع اللي فات")
        ans != null && ans.pack == "time" && ans.text.contains("إيجار الشقة")
    }
    check("a period with nothing in it says so instead of inventing") {
        val f = Fx(day)
        val ans = f.mem.handle(1, "إيه اللي حصل الشهر اللي فات")
        ans == null || ans.text.contains("مفيش حاجة متسجلة")
    }
    check("a question with no period is not answered by the time pack") {
        val f = Fx(day)
        f.mem.handle(1, "البنزين بكام؟")?.pack != "time"
    }

    // ---------------------------------------------------------------- history pack
    check("history answers a past-value question with dates") {
        val f = Fx(day)
        val ans = f.mem.handle(1, "البنزين كان كام قبل كده؟")
        ans != null && ans.pack == "history" && ans.text.contains("٢٥٠") && ans.text.contains("٣٠٠")
    }
    check("history is not used when the question is about now") {
        val f = Fx(day)
        f.mem.handle(1, "البنزين بكام؟")?.pack != "history"
    }

    // ---------------------------------------------------------------- relations
    check("two entities in the same segment make a relation with its evidence") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        f.say("رجعنا المعادي مع مراتي تاني")
        val rel = f.store.relations().firstOrNull()
        rel != null && rel.weight >= 2 && rel.evidenceSegmentId > 0
    }
    check("a single mention is recorded but not reported as a relation") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        val rel = f.store.relations().firstOrNull()
        rel != null && rel.weight < RelationsPack.STRONG
    }
    check("the relations pack answers with the segment that created the link") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        f.say("رجعنا المعادي مع مراتي تاني")
        val ans = f.mem.handle(1, "إيه علاقة المعادي بمراتي؟")
        ans != null && ans.pack == "relations" && ans.text.contains("المعادي") && ans.sources.isNotEmpty()
    }

    // ---------------------------------------------------------------- importance
    check("a pinned note never decays") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        val before = f.mem.handle(1, "ثبت ده")
        val seg = f.store.recentSegments(1).first()
        val weightLater = Importance.weight(seg, day.plusYears(2))
        before != null && seg.pinned && weightLater == 1.0
    }
    check("an unpinned passing note decays but is not deleted") {
        val f = Fx(day)
        f.say("الجو حر شوية النهاردة")
        val seg = f.store.recentSegments(1).first()
        Importance.weight(seg, day.plusDays(400)) < 0.2 && f.store.segment(seg.id) != null
    }

    // ---------------------------------------------------------------- entity page
    check("the entity page answers from what was said about the place") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        val ans = f.mem.handle(1, "إيه اللي فاكره عن المعادي؟")
        ans != null && ans.pack == "entity" && ans.text.contains("المعادي")
    }
    check("with no entity page it answers from the topic and says so") {
        val f = Fx(day)
        f.say("الشيفت النهاردة كان كويس والبنزين كفى")
        val ans = f.mem.handle(1, "إيه اللي فاكره عن البنزين؟")
        ans == null || (ans.text.contains("مفيش صفحة") && ans.text.contains("موضوع"))
    }

    // ---------------------------------------------------------------- summary pack
    check("the weekly roll-up is built from the day summaries") {
        val f = Fx(day)
        f.say("دفعت إيجار الشقة ٤٠٠٠ جنيه", at = ts(day, 12))
        f.mem.handle(1, "إيه اللي حصل النهاردة")
        val ans = f.mem.handle(1, "لخصلي")
        ans != null && ans.pack == "summary" && ans.text.contains("خلاصة الأسبوع")
    }

    // ---------------------------------------------------------------- privacy
    check("a deleted note is gone from the store and from what quoted it") {
        val f = Fx(day)
        f.say("البنزين بقى ٣٢٠", "u9")
        f.mem.handle(1, "إيه اللي حصل النهاردة")
        val id = f.store.recentSegments(1).first().id
        Privacy.deleteNote(f.store, id)
        f.store.segment(id) == null && f.store.summaries("day").isEmpty()
    }
    check("the wipe empties every table, not just the view") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        f.say("البنزين بقى ٣٢٠")
        f.mem.handle(1, "إيه اللي حصل النهاردة")
        val removed = Privacy.wipe(f.store)
        Privacy.isEmpty(f.store) && removed.values.sum() > 0 && f.store.factsLive().isEmpty()
    }
    check("deleting a fact takes its versions and its evidence with it") {
        val f = Fx(day)
        f.say("الغسيل بقى ٥٠ جنيه", "u5")
        val key = f.store.factsLive().first { it.key.contains("غسيل") }.key
        Privacy.deleteFact(f.store, key)
        f.store.fact(key) == null && f.store.versions(key).isEmpty()
    }

    // ---------------------------------------------------------------- transactions
    check("a capture that throws halfway leaves the store exactly as it was") {
        val f = Fx(day)
        val faulty = object : MemoryStore by f.store {
            override fun insertMention(m: Mention): Long = throw IllegalStateException("boom")
        }
        val c = Capture(faulty, { day }, { emptyList() })
        val threw = try { c.onUserMessage(1, 1, "u1", "أنا في المعادي مع مراتي", ts(day, 10)); false } catch (e: IllegalStateException) { true }
        threw && f.store.segmentCount() == 0 && f.store.entities().isEmpty() && f.store.tagsOf(1).isEmpty()
    }
    check("a wipe that throws leaves every table intact") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        val before = f.store.counts()
        val faulty = object : MemoryStore by f.store {
            override fun clearAll(): Map<String, Int> {
                val ids = f.store.recentSegments(100).map { it.id }
                f.store.deleteSegments(ids)
                throw IllegalStateException("boom")
            }
        }
        val threw = try { Privacy.wipe(faulty); false } catch (e: IllegalStateException) { true }
        threw && f.store.counts() == before && f.store.segmentCount() == 1
    }
    check("a contradiction write that throws leaves no open question behind") {
        val f = Fx(day)
        val faulty = object : MemoryStore by f.store {
            override fun insertContradiction(c: Contradiction): Long = throw IllegalStateException("boom")
        }
        val c = Capture(faulty, { day }, { emptyList() })
        val threw = try { c.onUserMessage(1, 1, "u1", "البنزين بقى ٣٢٠", ts(day, 10)); false } catch (e: IllegalStateException) { true }
        val versions = f.store.versions("work.fuel_per_shift").size
        threw && versions == 2 && f.store.liveVersion("work.fuel_per_shift")?.valueNum == 300.0
    }

    // ---------------------------------------------------------------- backup
    check("a backup round-trips without losing a note, a fact or a version") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        f.say("البنزين بقى ٣٢٠")
        f.mem.applyAnswer(1, "الجديد")
        val before = Backup.snapshot(f.store, "app-db-json")
        val text = Backup.export(f.store, "app-db-json")
        val target = InMemoryStore()
        val report = Backup.restore(target, text)
        val problems = Backup.verify(before, target)
        report.facts == before.facts.size && problems.isEmpty() && target.liveVersion("work.fuel_per_shift")?.valueNum == 320.0
    }
    check("a restore keeps the app's own snapshot for it to restore its tables") {
        val f = Fx(day)
        val text = Backup.export(f.store, "{\"chats\":3}")
        Backup.appPart(text) == "{\"chats\":3}"
    }
    check("a backup survives being restored over a store that already has data") {
        val f = Fx(day)
        f.say("الغسيل بقى ٥٠ جنيه")
        val text = Backup.export(f.store)
        f.say("دفعت إيجار الشقة ٤٠٠٠ جنيه")
        Backup.restore(f.store, text)
        f.store.factsLive().none { it.key.contains("ايجار_الشقه") } && f.store.factsLive().any { it.key.contains("غسيل") }
    }

    // ---------------------------------------------------------------- his answer on the floor
    check("the floor is recorded as net, from his own words, not as an assumption") {
        val f = Fx(day)
        val floor = f.mem.facts().fact("أقل سعر مقبول للكيلومتر")
        val basis = f.store.fact("work.price_floor_basis")
        floor != null && floor.numeric && floor.value.startsWith("10") &&
            basis != null && basis.kind == Fact.KIND_STATED && f.store.liveVersion("work.price_floor_basis")?.valueText?.contains("صافي") == true
    }
    check("the DiDi bonus is income, and the old per-trip fee is gone") {
        val f = Fx(day)
        val bonus = f.store.fact("work.didi_bonus")
        val oldFee = f.store.fact("work.didi_per_trip_fee")
        bonus != null && bonus.liveVersionId != null && oldFee == null
    }
    check("the old time-band assumption is gone now that he answered") {
        val f = Fx(day)
        f.mem.facts().assumption("البونص بيفرق مع الوقت؟") == null && f.store.fact("work.didi_bonus_bands") != null
    }

    // ---------------------------------------------------------------- long text
    check("chunks overlap, so a sentence at a cut is whole in one of them") {
        val f = Fx(day)
        val text = (1..9).joinToString(". ") { "الجملة رقم $it فيها كلام عن الشغل" } + "."
        val r = f.say(text)
        val (chunks, _) = f.mem.indexLongText(1, "doc1", r.segments)
        val ids = f.store.chunksOf("doc1").flatMap { it.ids() }
        chunks >= 2 && ids.groupBy { it }.any { it.value.size >= 2 }
    }
    check("a fact split across a chunk boundary is whole in at least one chunk") {
        val f = Fx(day)
        val r = f.say("البنزين بقى ٣٠٠ جنيه الشهر ده. بعد كده بقى ٣٢٠ جنيه في ديسمبر. وبعدها ٣٤٠ جنيه في يناير. والحساب اتظبط على ٣٤٠.")
        f.mem.indexLongText(1, "doc2", r.segments)
        val chunkTexts = f.store.chunksOf("doc2").map { c -> f.store.segmentsByIds(c.ids()).joinToString(" ") { it.text } }
        chunkTexts.any { it.contains("٣٢٠") && it.contains("٣٤٠") }
    }
    check("the hierarchy summarises chunks and then summaries, all pointing down") {
        val f = Fx(day)
        val r = f.say((1..12).joinToString(". ") { "بند رقم $it عن مصاريف الشهر" } + ".")
        f.mem.indexLongText(1, "doc3", r.segments)
        val levels = f.store.chunkSummaries("doc3").map { it.level }.distinct()
        levels.contains(0) && levels.size >= 2 && f.store.chunkSummaries("doc3").all { it.sourceIds.isNotEmpty() }
    }

    // ---------------------------------------------------------------- long context
    check("a fact stated early is still answerable 35 turns later, with its date") {
        val f = Fx(day)
        f.say("الغسيل بقى ٥٠ جنيه", "u3")
        for (i in 1..35) f.say("كلام عادي رقم $i عن الطريق والزحمة", "u${100 + i}")
        val ans = f.mem.handle(1, "فاكر الغسيل؟")
        ans != null && ans.text.contains("الغسيل") && ans.text.contains("ديسمبر")
    }
    check("a question that matches nothing in memory is left to the engine") {
        val f = Fx(day)
        f.say("الغسيل بقى ٥٠ جنيه")
        f.mem.handle(1, "إيه أفضل طريق للمهندسين؟")?.pack != "longcontext"
    }
    check("the rolling summary keeps the older turns when the window moves") {
        val f = Fx(day)
        for (i in 1..20) f.say("رسالة رقم $i فيها حاجة مهمة", "u${200 + i}")
        val s = f.mem.longContextPack.rollingSummary(f.store, 1, day, keepRecent = 8)
        s.text.isNotEmpty() && s.sources().isNotEmpty() && f.store.segmentCount() == 20
    }

    // ---------------------------------------------------------------- quality
    check("the quality report ranks what he had to re-ask") {
        val f = Fx(day)
        f.say("أنا في المعادي مع مراتي")
        f.mem.handle(1, "إيه اللي فاكره عن المعادي؟")
        val report = f.mem.qualityReport()
        report.isNotEmpty() && report.any { it.pack == "entity" && it.asked >= 1 }
    }

    // ---------------------------------------------------------------- a 3,000-word document
    check("a 3,000-word document is chunked, summarised and answerable, and here is what it cost") {
        val f = Fx(day)
        val topics = listOf("الشغل", "الفلوس", "البيت", "الصحة", "الأسرة", "المشاريع")
        val sb = StringBuilder()
        var words = 0
        var i = 0
        while (words < 3000) {
            val t = topics[i % topics.size]
            val sentence = "البند رقم $i بيتكلم عن $t بالتفصيل وده كلام طويل شوية عشان نوصل لعدد كلمات حقيقي في المستند"
            sb.append(sentence).append(". ")
            words += sentence.split(' ').size
            if (i == 40) sb.append("سعر البنزين في المستند ده ٣٢٠ جنيه للشيفت. ")
            i++
        }
        val doc = sb.toString()
        val t0 = System.nanoTime()
        val r = f.say(doc)
        val tSeg = (System.nanoTime() - t0) / 1_000_000
        val t1 = System.nanoTime()
        val (chunks, level0) = f.mem.indexLongText(1, "big", r.segments)
        val tIdx = (System.nanoTime() - t1) / 1_000_000
        val t2 = System.nanoTime()
        val ans = f.mem.longContextPack.answer("فاكر سعر البنزين في المستند؟", PackContext(f, day))
        val tRet = (System.nanoTime() - t2) / 1_000_000
        println("      words=${doc.split(' ').size} segments=${r.segments.size} chunks=$chunks level0=$level0 capture=${tSeg}ms index=${tIdx}ms retrieve=${tRet}ms")
        r.segments.size > 50 && chunks > 20 && level0 == chunks && ans != null && ans.text.contains("٣٢٠")
    }

    // ---------------------------------------------------------------- promos
    check("the Uber 100 per 10 is a bonus he may not earn, not a commission") {
        val f = Fx(day)
        val bonusFact = f.store.fact("work.uber_bonus")
        val oldFee = f.store.fact("work.uber_commission")
        bonusFact != null && bonusFact.kind == Fact.KIND_STATED && oldFee == null &&
            f.store.liveVersion("work.uber_bonus")?.valueText?.contains("100") == true
    }
    check("a promo counts up and says what is left and what it is worth") {
        val f = Fx(day)
        Promos.addTrip(f.store, "uber.100_10", 7)
        val b = f.store.bonus("uber.100_10")!!
        val s = Promos.standing(b, day)
        s.done == 7 && s.remaining == 3 && s.status == Bonus.STATUS_IN_PROGRESS && s.gainIfFinished.contains("١٠٠")
    }
    check("a finished promo is achieved, and an expired one is a miss, computed not stored") {
        val f = Fx(day)
        Promos.addTrip(f.store, "uber.100_10", 10)
        val done = Promos.standing(f.store.bonus("uber.100_10")!!, day)
        f.store.updateBonus(f.store.bonus("uber.100_10")!!.copy(progressCount = 4, expiresOn = "2026-12-28"))
        val missed = Promos.standing(f.store.bonus("uber.100_10")!!, day)
        done.status == Bonus.STATUS_ACHIEVED && missed.status == Bonus.STATUS_MISSED && missed.remaining == 6
    }
    check("the promos pack tells him where he stands") {
        val f = Fx(day)
        Promos.addTrip(f.store, "uber.100_10", 7)
        val ans = f.mem.handle(1, "أنا فين في العروض؟")
        ans != null && ans.pack == "promos" && ans.text.contains("٧") && ans.text.contains("٣")
    }

    // ---------------------------------------------------------------- promos by talking
    check("a promo he states becomes a typed row with his numbers, not ours") {
        val f = Fx(day)
        val r = f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه")
        val b = f.store.bonuses().firstOrNull { it.targetCount == 12 }
        b != null && b.valueNum == 95.0 && b.unitLabel.isNotEmpty() && r.said.isNotEmpty()
    }
    check("nothing in the model assumes 10 trips or 100 pounds") {
        val f = Fx(day)
        f.say("فيه عرض ١٥ مشوار بـ٤٠ جنيه")
        val b = f.store.bonuses().first { it.targetCount == 15 }
        val s = Promos.standing(b, day)
        s.target == 15 && s.gainIfFinished.contains("٤٠")
    }
    check("«خلصت ٧» moves the counter when only one promo is open") {
        val f = Fx(day)
        f.store.clearAll()
        f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه")
        f.say("خلصت ٧")
        f.store.bonuses().first { it.targetCount == 12 }.progressCount == 7
    }
    check("two open promos and no platform named is asked, not guessed") {
        val f = Fx(day)
        val r = f.say("خلصت ٧")
        r.asked.isNotEmpty() && r.asked.first().contains("أنهي واحد") && f.store.bonuses().all { it.progressCount == 0 }
    }
    check("naming the platform picks the right promo out of two") {
        val f = Fx(day)
        f.say("خلصت ٧ في أوبر")
        f.store.bonus("uber.100_10")!!.progressCount == 7 && f.store.bonus("didi.per_trip")!!.progressCount == 0
    }
    check("an expiry in his words becomes a time") {
        val f = Fx(day)
        f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه لحد ٦ المغرب")
        val b = f.store.bonuses().first { it.targetCount == 12 }
        val at = java.time.Instant.ofEpochMilli(b.expiresAt).atZone(zone)
        b.expiresAt > 0 && at.hour == 18
    }

    check("a vague mention of an offer stays a note, not a promo") {
        val f = Fx(day)
        val before = f.store.bonuses().size
        val r = f.say("في عرض جديد في أوبر بس مش عارف تفاصيله")
        f.store.bonuses().size == before && r.segments.isNotEmpty()
    }

    // ---------------------------------------------------------------- promo conditions
    check("his conditions are kept word for word beside what we could read") {
        val f = Fx(day)
        f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه بشرط المشوار يكون أكتر من ٥ كيلو")
        val b = f.store.bonuses().first { it.targetCount == 12 }
        b.conditionsText.contains("أكتر من") && b.conditions.contains("min_km:5") && b.unparsed.isEmpty()
    }
    check("a trip below his condition is skipped and the skip is written down") {
        val f = Fx(day)
        f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه بشرط المشوار يكون أكتر من ٥ كيلو")
        val b = f.store.bonuses().first { it.targetCount == 12 }
        val v = Promos.countTrip(f.store, b.key, Promos.Trip(km = 3.0, price = 95.0), ts(day, 10), day)
        !v.counted && v.reason.contains("مسافة") && f.store.promoTrips(b.key).single().counted == false &&
            f.store.bonus(b.key)!!.progressCount == 0
    }
    check("a trip that meets his condition counts, and the count is visible") {
        val f = Fx(day)
        f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه بشرط المشوار يكون أكتر من ٥ كيلو")
        val b = f.store.bonuses().first { it.targetCount == 12 }
        val v = Promos.countTrip(f.store, b.key, Promos.Trip(km = 8.0, price = 95.0), ts(day, 10), day)
        v.counted && f.store.bonus(b.key)!!.progressCount == 1 && f.store.promoTrips(b.key).single().counted
    }
    check("a condition it cannot read is asked about, not ignored") {
        val f = Fx(day)
        f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه بشرط مايكونش مشوار طويل")
        val b = f.store.bonuses().first { it.targetCount == 12 }
        val v = Promos.countTrip(f.store, b.key, Promos.Trip(km = 8.0), ts(day, 10), day)
        b.unparsed.isNotEmpty() && !v.counted && v.question != null && f.store.bonus(b.key)!!.progressCount == 0
    }

    check("an index that throws halfway leaves no chunks and no chunk summaries") {
        val f = Fx(day)
        val r = f.say((1..9).joinToString(". ") { "بند رقم $it عن مصاريف الشهر" } + ".")
        val faulty = object : MemoryStore by f.store {
            override fun insertChunk(c: Chunk): Long = if (f.store.chunksOf("docx").size >= 2) throw IllegalStateException("boom") else f.store.insertChunk(c)
        }
        val threw = try { f.mem.chunkingPack.index(faulty, "docx", r.segments); false } catch (e: IllegalStateException) { true }
        threw && f.store.chunksOf("docx").isEmpty() && f.store.chunkSummaries("docx").isEmpty() &&
            f.store.segmentsOfMessage(r.segments.first().messageUid).isNotEmpty()
    }
    check("the document is still capturable and indexable after a failed index") {
        val f = Fx(day)
        val r = f.say((1..9).joinToString(". ") { "بند رقم $it عن مصاريف الشهر" } + ".")
        val faulty = object : MemoryStore by f.store {
            override fun insertChunkSummary(s: ChunkSummary): Long = throw IllegalStateException("boom")
        }
        try { f.mem.chunkingPack.index(faulty, "docx", r.segments) } catch (e: IllegalStateException) { }
        val (chunks, level0) = f.mem.indexLongText(1, "docx", r.segments)
        chunks > 0 && level0 == chunks && f.store.chunksOf("docx").isNotEmpty()
    }

    check("a promo count that throws leaves the counter and the trip log untouched") {
        val f = Fx(day)
        val faulty = object : MemoryStore by f.store {
            override fun insertPromoTrip(t: PromoTrip): Long = throw IllegalStateException("boom")
        }
        val threw = try { Promos.countTrip(faulty, "uber.100_10", Promos.Trip(price = 20.0), ts(day, 10), day); false } catch (e: IllegalStateException) { true }
        threw && f.store.bonus("uber.100_10")!!.progressCount == 0 && f.store.promoTrips("uber.100_10").isEmpty()
    }
    check("no multi-write path in the package is outside a transaction") {
        val violations = TransactionAudit.scan(java.io.File("src"))
        if (violations.isNotEmpty()) violations.forEach { println("      violation: ${it.file} ${it.function} writes=${it.writes} loops=${it.loops}") }
        violations.isEmpty()
    }

    // ---------------------------------------------------------------- his rent answer
    check("rent is 500 a shift and 800 a full day, both stated today") {
        val f = Fx(day)
        val shift = f.mem.facts().fact("إيجار العربية في الشيفت")
        val full = f.mem.facts().fact("إيجار العربية لليوم كامل")
        shift != null && shift.numeric && shift.value.startsWith("500") && shift.dateVerified == "2026-12-30" &&
            full != null && full.numeric && full.value.startsWith("800")
    }
    check("the old 320 a day is kept as a superseded version, not deleted and not used") {
        val f = Fx(day)
        val h = f.mem.facts().history("إيجار العربية لليوم كامل")
        val live = f.mem.facts().fact("إيجار العربية لليوم كامل")
        h.any { it.value == "320" && it.dateTo != null } && live != null && live.value.startsWith("800")
    }
    check("the DiDi bonus is recorded as varying by the hour of the offer") {
        val f = Fx(day)
        val v = f.store.liveVersion("work.didi_bonus_bands")
        v != null && v.valueText.contains("ساعات اليوم") && f.store.fact("work.didi_bonus_windows") == null
    }
    check("a trip that crosses a band boundary is flagged instead of valued") {
        val f = Fx(day)
        val b = Bonus(key = "didi.bands", platform = "DiDi", targetCount = 0, valueMin = 8.0, valueMax = 16.0, unit = "EGP",
            bands = listOf("06:00-07:00=16", "07:00-10:00=12"))
        BonusBands.valueAt(b, 6) == "16" && BonusBands.valueAt(b, 8) == "12" && BonusBands.crossesBoundary(b, 6, 7)
    }

    // ---------------------------------------------------------------- per-account promos
    check("the Uber bonus scope is stated now: per account, per platform, never pooled") {
        val f = Fx(day)
        val v = f.store.liveVersion("work.uber_bonus_scope")
        val fact = f.store.fact("work.uber_bonus_scope")
        v != null && fact?.kind == Fact.KIND_STATED && v.valueText.contains("لكل حساب") && f.mem.facts().assumption("بونص Uber على إيه؟") == null
    }
    check("a trip from another platform never counts towards this promo") {
        val f = Fx(day)
        val v = Promos.countTrip(f.store, "uber.100_10", Promos.Trip(platform = "DiDi", price = 40.0), ts(day, 10), day)
        !v.counted && f.store.bonus("uber.100_10")!!.progressCount == 0 && f.store.promoTrips("uber.100_10").single().reason.contains("منصة")
    }
    check("two accounts on one platform keep separate counters") {
        val f = Fx(day)
        f.store.insertBonus(Bonus(key = "uber.a", platform = "Uber", account = "حساب أ", targetCount = 10, valueNum = 100.0))
        f.store.insertBonus(Bonus(key = "uber.b", platform = "Uber", account = "حساب ب", targetCount = 10, valueNum = 100.0))
        Promos.countTrip(f.store, "uber.a", Promos.Trip(platform = "Uber", price = 40.0), ts(day, 10), day)
        f.store.bonus("uber.a")!!.progressCount == 1 && f.store.bonus("uber.b")!!.progressCount == 0
    }
    check("a promo he did not put on a platform asks which account it belongs to") {
        val f = Fx(day)
        val r = f.say("فيه عرض ١٢ رحلة بـ٩٥ جنيه")
        r.asked.any { it.contains("أنهي حساب") }
    }
    check("the line names the account when the promo has one") {
        val f = Fx(day)
        val b = Bonus(key = "uber.a", platform = "Uber", account = "حساب أ", targetCount = 10, valueNum = 100.0, progressCount = 7)
        Promos.line(b, day).contains("حساب أ")
    }

    check("an earned bonus lands in the day total, once, and its counter stays scoped") {
        val f = Fx(day)
        f.store.insertBonus(Bonus(key = "u.a", platform = "Uber", account = "أ", targetCount = 2, valueNum = 100.0))
        f.store.insertBonus(Bonus(key = "u.b", platform = "Uber", account = "ب", targetCount = 2, valueNum = 100.0))
        repeat(2) { Promos.countTrip(f.store, "u.a", Promos.Trip(platform = "Uber", price = 30.0), ts(day, 10), day) }
        Promos.countTrip(f.store, "u.a", Promos.Trip(platform = "Uber", price = 30.0), ts(day, 11), day)
        val total = Promos.dayTotal(f.store, Days.iso(day))
        total == 100.0 && f.store.incomesOfDay(Days.iso(day)).size == 1 &&
            f.store.bonus("u.a")!!.progressCount == 3 && f.store.bonus("u.b")!!.progressCount == 0
    }
    check("two accounts' bonuses add up in the day total while their counters stay apart") {
        val f = Fx(day)
        f.store.insertBonus(Bonus(key = "u.a", platform = "Uber", account = "أ", targetCount = 1, valueNum = 100.0))
        f.store.insertBonus(Bonus(key = "d.a", platform = "DiDi", account = "أ", targetCount = 1, valueNum = 40.0))
        Promos.countTrip(f.store, "u.a", Promos.Trip(platform = "Uber", price = 30.0), ts(day, 10), day)
        Promos.countTrip(f.store, "d.a", Promos.Trip(platform = "DiDi", price = 30.0), ts(day, 11), day)
        Promos.dayTotal(f.store, Days.iso(day)) == 140.0 && f.store.bonus("u.a")!!.progressCount == 1 && f.store.bonus("d.a")!!.progressCount == 1
    }

    println()
    println("passed=$passed failed=$failed")
    if (failures.isNotEmpty()) {
        println("failed: " + failures.joinToString(", "))
        kotlin.system.exitProcess(1)
    }
}
