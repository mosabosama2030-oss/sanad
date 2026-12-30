package io.shubham0204.smollmandroid.memory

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
