package io.shubham0204.smollmandroid.memory

import io.shubham0204.smollmandroid.memory.packs.Privacy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The memory core, on a plain JVM: no Android, no database, no model file.
 *
 * This is the CI copy of the harness checks — the harness is the exhaustive runner, this is the set
 * that has to stay green on every push. The store here is the in-memory one; the Room store is
 * checked separately, because a store that only passes its own tests is how the last gap happened.
 */
class MemoryCoreTest {

    private val day: LocalDate = LocalDate.of(2026, 12, 30)
    private val zone: ZoneId = ZoneId.systemDefault()

    private fun ts(d: LocalDate, hour: Int = 10, minute: Int = 0): Long =
        LocalDateTime.of(d, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private class Fx(day: LocalDate, ts: (LocalDate, Int, Int) -> Long) {
        val store = InMemoryStore()
        val mem: Memory
        var now: Long

        init {
            now = ts(day, 10, 0)
            mem = Memory(store) { now }
            MemorySeed.import(store)
        }
    }

    private fun fixture(): Fx = Fx(day) { d, h, m -> ts(d, h, m) }

    // ---- segmentation ---------------------------------------------------------------------
    @Test
    fun `a decimal and a time are never split`() {
        val s = Segmenter.split("البنزين بقى ١٢٫٥ جنيه والموعد ٨:٣٠ الصبح")
        assertTrue(s.all { it.text.contains("١٢٫٥") || it.text.contains("٨:٣٠") })
        assertTrue(s.none { it.text.trim() == "٥" })
    }

    @Test
    fun `segment offsets point back at the original text`() {
        val raw = "أنا رايح المعادي الساعة ٨:٣٠. الشيفت النهاردة كويس، وبعدين هرجع البيت."
        assertTrue(Segmenter.split(raw).all { raw.substring(it.start, it.end) == it.text })
    }

    // ---- notes and facts ------------------------------------------------------------------
    @Test
    fun `importing the seed twice adds nothing the second time`() {
        val s = InMemoryStore()
        MemorySeed.import(s)
        val one = s.factsAll().sumOf { s.versions(it.key).size }
        MemorySeed.import(s)
        val two = s.factsAll().sumOf { s.versions(it.key).size }
        assertEquals(24, one)
        assertEquals(24, two)
    }

    @Test
    fun `a stored fact answers the plain question about it`() {
        val f = fixture()
        val a = f.mem.handle(1, "البنزين كام؟")
        assertNotNull(a)
        assertEquals("facts", a!!.pack)
        assertTrue(a.text.contains("٣٠٠"))
    }

    @Test
    fun `two facts that fit equally are both named`() {
        val f = fixture()
        val a = f.mem.handle(1, "إيجار العربية كام؟")
        assertNotNull(a)
        assertEquals("facts", a!!.pack)
        assertTrue(a.text.contains("٥٠٠"))
        assertTrue(a.text.contains("٨٠٠"))
    }

    @Test
    fun `the past form still goes to history`() {
        val f = fixture()
        val a = f.mem.handle(1, "البنزين كان كام؟")
        assertNotNull(a)
        assertEquals("history", a!!.pack)
    }

    @Test
    fun `a value question with no fact behind it stays unanswered`() {
        val f = fixture()
        assertNull(f.mem.handle(1, "الدنيا كام؟"))
        assertNull(f.mem.handle(1, "الشيفت كام ساعة؟"))
    }

    @Test
    fun `a note with a future date is found by asking when it happens`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "w1", "أنا مسافر يوم ٥ يناير", ts(day, 10))
        val a = f.mem.handle(1, "امتى هسافر؟")
        assertNotNull(a)
        assertEquals("longcontext", a!!.pack)
        assertTrue(a.text.contains("يناير"))
    }

    @Test
    fun `the same note is found in the recall form`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "w1", "أنا مسافر يوم ٥ يناير", ts(day, 10))
        val a = f.mem.handle(1, "فاكرة إيه عن السفر؟")
        assertNotNull(a)
        assertTrue(a!!.text.contains("يناير"))
    }

    @Test
    fun `a note that contains a question word does not answer another topic`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "w1", "مش فاكر امتى سافرت", ts(day, 9))
        f.mem.onUserMessage(1, 2, "w2", "الشغل النهاردة خلص الساعة ٦", ts(day, 10))
        val work = f.mem.handle(1, "امتى الشغل؟")
        assertNotNull(work)
        assertTrue(work!!.text.contains("الشغل"))
        assertFalse(work.text.contains("سافرت"))
        val sameTopic = f.mem.handle(1, "امتى سافرت؟")
        assertNotNull(sameTopic)
        assertTrue(sameTopic!!.text.contains("سافرت"))
    }

    @Test
    fun `the loose key meets two forms of one word and keeps unrelated words apart`() {
        val forms = listOf("هسافر", "مسافر", "السفر", "سفر", "مسافرة").map { Text.loose(it) }.toSet()
        assertEquals(1, forms.size)
        assertEquals(Text.loose("البنزين"), Text.loose("بنزين"))
        assertFalse(Text.loose("البنزين") == Text.loose("الشغل"))
    }

    @Test
    fun `the screen gets the id of the note it shows and can delete it`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "n1", "الغسيل بقى ٥٠ جنيه", ts(day, 10))
        f.mem.onUserMessage(1, 2, "n2", "مراتي قالت إنها تعبانة", ts(day, 11))
        val rows = Privacy.notes(f.store)
        assertEquals(rows.map { it.line }, Privacy.inventory(f.store))
        val row = rows.firstOrNull { it.text.contains("تعبانة") }
        assertNotNull(row)
        assertTrue(Privacy.deleteNote(f.store, row!!.segmentId))
        assertNull(f.store.segment(row.segmentId))
        assertTrue(f.store.recentSegments(50).any { it.text.contains("الغسيل") })
    }

    @Test
    fun `the people list is people and deleting by the name removes what it showed`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "p0", "أنا في المعادي النهاردة", ts(day, 9))
        f.mem.onUserMessage(1, 2, "p1", "مراتي قالت إنها تعبانة", ts(day, 10))
        f.mem.onUserMessage(1, 3, "p2", "مراتي عايزة تروح الشغل بدري", ts(day, 11))
        val names = Privacy.people(f.store).map { it.name }
        assertTrue(names.contains("مراتي"))
        assertTrue(names.none { it.contains("المعادي") })
        assertTrue(Privacy.deleteEverythingAbout(f.store, "مراتي") >= 1)
        assertEquals(0, f.store.mentionsOf("person:مراتي").size)
        assertTrue(f.store.recentSegments(50).none { it.text.contains("تعبانة") })
        assertTrue(f.store.recentSegments(50).any { it.text.contains("المعادي") })
    }

    @Test
    fun `a name that matches nobody deletes nothing`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "q1", "مراتي قالت إنها تعبانة", ts(day, 10))
        val before = f.store.counts()
        assertEquals(0, Privacy.deleteEverythingAbout(f.store, "حد مش موجود"))
        assertEquals(before, f.store.counts())
    }

    @Test
    fun `a category word never becomes a fact of its own`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "الإيجار ٣٢٠ جنيه", ts(day))
        assertTrue(r.facts.isEmpty())
        assertTrue(r.asked.isNotEmpty())
        assertTrue(f.store.factsLive().none { it.key.contains("ايجار") })
        assertEquals(500.0, f.store.liveVersion("work.car_rent_per_shift")?.valueNum)
        assertEquals(800.0, f.store.liveVersion("work.car_rent_per_day")?.valueNum)
    }

    @Test
    fun `two rents and no word to tell them apart is a question, not a guess`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "إيجار العربية ٦٠٠ جنيه", ts(day))
        assertTrue(r.facts.isEmpty())
        assertNull(r.contradiction)
        assertTrue(r.asked.first().contains("الشيفت") && r.asked.first().contains("كامل"))
        assertEquals(500.0, f.store.liveVersion("work.car_rent_per_shift")?.valueNum)
        assertEquals(800.0, f.store.liveVersion("work.car_rent_per_day")?.valueNum)
    }

    @Test
    fun `the word that tells two rents apart decides which one he means`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "إيجار العربية ٨٥٠ جنيه لليوم كامل", ts(day))
        assertEquals("work.car_rent_per_day", r.contradiction?.factKey)
        assertNotNull(f.mem.applyAnswer(1, "الجديد"))
        assertEquals(850.0, f.store.liveVersion("work.car_rent_per_day")?.valueNum)
        assertEquals(500.0, f.store.liveVersion("work.car_rent_per_shift")?.valueNum)
    }

    @Test
    fun `the question names the subject it saw and ayes binds that note`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "الورشة الكبيرة قالت الصيانة ٤٥٠ جنيه النهاردة", ts(day))
        assertTrue(r.facts.isEmpty())
        val asked = r.asked.first()
        assertTrue(asked.contains("الصيانه"))
        assertTrue(asked.contains("أيوه"))
        val answer = f.mem.onUserMessage(1, 2, "m2", "أيوه", ts(day, 11))
        assertTrue(answer.facts.isNotEmpty())
        val fact = f.store.factsLive().firstOrNull { it.key.endsWith(".الصيانه") }
        assertNotNull(fact)
        assertEquals(450.0, f.store.liveVersion(fact!!.key)?.valueNum)
    }

    @Test
    fun `ayes after something else binds nothing`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "m1", "الورشة الكبيرة قالت الصيانة ٤٥٠ جنيه النهاردة", ts(day))
        f.mem.onUserMessage(1, 2, "m2", "الغسيل بقى ٥٠ جنيه", ts(day, 11))
        val r = f.mem.onUserMessage(1, 3, "m3", "أيوه", ts(day, 12))
        assertTrue(r.facts.isEmpty())
        assertTrue(f.store.factsLive().none { it.key.endsWith(".الصيانه") })
    }

    @Test
    fun `ayes twice does not write the fact twice`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "m1", "الورشة الكبيرة قالت الصيانة ٤٥٠ جنيه النهاردة", ts(day))
        f.mem.onUserMessage(1, 2, "m2", "أيوه", ts(day, 11))
        val key = f.store.factsLive().firstOrNull { it.key.endsWith(".الصيانه") }?.key
        assertNotNull(key)
        assertEquals(1, f.store.versions(key!!).size)
        f.mem.onUserMessage(1, 3, "m3", "أيوه", ts(day, 12))
        assertEquals(1, f.store.versions(key).size)
    }

    @Test
    fun `a number with no subject is a note and a question, not a fact`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "بقى ٤٥٠", ts(day))
        assertTrue(r.facts.isEmpty())
        assertTrue(r.asked.isNotEmpty())
        assertEquals(1, f.store.segmentCount())
    }

    @Test
    fun `a clause with a number asks instead of inventing a subject`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "إيجار الشقة الجديدة ٤٠٠٠ جنيه", ts(day))
        assertTrue(r.facts.isEmpty())
        assertTrue(r.asked.isNotEmpty())
        assertNull(f.store.fact("work.car_rent_per_shift")?.let { f.store.liveVersion(it.key) }?.takeIf { v -> v.valueNum == 4000.0 })
    }

    @Test
    fun `a known subject is found inside a longer phrase`() {
        val ex = FactExtractor(SeedFacts.subjects(), HashMap(SeedFacts.units()))
        val seg = Segment(chatId = 1, messageUid = "x", text = "البنزين النهارده في المشوار بقى ٣٢٠ جنيه", day = Days.iso(day), ts = ts(day), topic = TOPIC_WORK)
        val typed = ex.extract(seg).filterIsInstance<Extraction.Typed>().firstOrNull()
        assertEquals("work.fuel_per_shift", typed?.key)
    }

    @Test
    fun `the same value again is a confirmation, not a contradiction`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "هدف الشيفت ١٠٠٠ جنيه", ts(day))
        assertNull(r.contradiction)
        assertEquals(1000.0, f.store.liveVersion("work.target_net_per_shift")?.valueNum)
    }

    // ---- contradiction --------------------------------------------------------------------
    @Test
    fun `a contradiction is asked, and the old value stays live until he answers`() {
        val f = fixture()
        val r = f.mem.onUserMessage(1, 1, "m1", "البنزين بقى ٣٢٠", ts(day))
        assertNotNull(r.contradiction)
        assertTrue(r.asked.first().contains("٣٠٠") && r.asked.first().contains("٣٢٠"))
        assertEquals(300.0, f.store.liveVersion("work.fuel_per_shift")?.valueNum)
    }

    @Test
    fun `answering the new value switches it and keeps the old as history`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "m1", "البنزين بقى ٣٢٠", ts(day))
        f.mem.applyAnswer(1, "الجديد")
        assertEquals("320", f.mem.facts().fact("البنزين في الشيفت")?.value?.substringBefore(' '))
        assertTrue(f.mem.facts().history("البنزين في الشيفت").any { it.value == "250" && it.dateTo != null })
    }

    // ---- idempotency ----------------------------------------------------------------------
    @Test
    fun `the same message uid never becomes two notes`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "m1", "أنا في المعادي النهاردة", ts(day))
        f.mem.onUserMessage(1, 2, "m1", "أنا في المعادي النهاردة", ts(day))
        assertEquals(1, f.store.segmentCount())
    }

    // ---- restore safety -------------------------------------------------------------------
    @Test
    fun `an empty backup file never empties the store`() {
        val f = fixture()
        val before = f.store.factsAll().size
        val report = Backup.restore(f.store, "{}")
        assertTrue(report.refused)
        assertEquals(before, f.store.factsAll().size)
        assertTrue(report.question!!.contains(before.toString()))
    }

    @Test
    fun `junk text is refused and nothing changes`() {
        val f = fixture()
        val before = f.store.segmentCount()
        assertTrue(Backup.restore(f.store, "definitely not json").refused)
        assertEquals(before, f.store.segmentCount())
    }

    @Test
    fun `deleting a chat leaves nothing from it in the store`() {
        val f = fixture()
        f.mem.onUserMessage(7, 1, "c7-1", "أنا في المعادي مع مراتي", ts(day))
        f.mem.onUserMessage(8, 2, "c8-1", "كلام في محادثة تانية", ts(day))
        assertTrue(f.mem.onChatDeleted(7) > 0)
        assertTrue(f.store.segmentsOfChat(7).isEmpty())
        assertTrue(f.store.segmentsOfChat(8).isNotEmpty())
    }

    @Test
    fun `deleting a chat of more rows than one page leaves nothing behind`() {
        val f = fixture()
        for (i in 1..25) f.mem.onUserMessage(9, i.toLong(), "p-$i", "رسالة رقم $i في المحادثة", ts(day, 10, i))
        assertEquals(25, f.store.segmentsOfChat(9).size)
        assertEquals(25, f.mem.onChatDeleted(9, pageStep = 4))
        assertTrue(f.store.segmentsOfChat(9).isEmpty())
    }

    @Test
    fun `deleting a topic of more rows than one page leaves nothing behind`() {
        val f = fixture()
        for (i in 1..25) f.mem.onUserMessage(1, i.toLong(), "t-$i", "البنزين والشيفت رقم $i", ts(day, 10, i))
        val topic = f.store.segmentsOfChat(1).first().topic
        assertEquals(25, Deletion.removeTopic(f.store, topic, pageStep = 4))
        assertTrue(f.store.segmentsOfChat(1).isEmpty())
    }

    @Test
    fun `the read that feeds a delete has no cap`() {
        val f = fixture()
        for (i in 1..30) f.mem.onUserMessage(5, i.toLong(), "r-$i", "كلام رقم $i", ts(day, 10, i))
        assertEquals(30, f.store.segmentsOfChat(5).size)
    }

    @Test
    fun `a backup round-trips with its promos and income`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "m1", "أنا في المعادي مع مراتي", ts(day))
        repeat(10) { Promos.countTrip(f.store, "uber.100_10", Promos.Trip(platform = "Uber", price = 40.0), ts(day), day) }
        val text = Backup.export(f.store, "app")
        val target = InMemoryStore()
        val report = Backup.restore(target, text)
        assertFalse(report.refused)
        assertEquals(10, target.bonus("uber.100_10")?.progressCount)
        assertTrue(target.allIncomes().isNotEmpty())
    }

    // ---- packs ----------------------------------------------------------------------------
    @Test
    fun `the day summary answers from the notes`() {
        val f = fixture()
        f.mem.onUserMessage(1, 1, "m1", "البنزين بقى ٣٢٠", ts(day))
        val answer = f.mem.handle(1, "إيه اللي حصل النهاردة")
        assertEquals("time", answer?.pack)
        assertTrue(answer!!.text.contains("•"))
    }

    @Test
    fun `history answers a past value with both dates`() {
        val f = fixture()
        val answer = f.mem.handle(1, "البنزين كان كام قبل كده؟")
        assertEquals("history", answer?.pack)
        assertTrue(answer!!.text.contains("٢٥٠") && answer.text.contains("٣٠٠"))
    }

    @Test
    fun `a question memory cannot answer is left to the engine`() {
        val f = fixture()
        assertNull(f.mem.handle(1, "إيه أفضل طريق للمهندسين؟"))
    }
}
