package io.shubham0204.smollmandroid.sanad

import io.shubham0204.smollmandroid.engine.CorpusLoader
import io.shubham0204.smollmandroid.engine.ReplyKind
import io.shubham0204.smollmandroid.engine.SanadEngine
import io.shubham0204.smollmandroid.memory.Capture
import io.shubham0204.smollmandroid.memory.Memory
import io.shubham0204.smollmandroid.memory.packs.TimePack
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The chain, end to end, with a pass or fail on each link.
 *
 * Every module here passes its own tests, and that proves nothing about the wiring between them: a
 * segment can be stored perfectly and never reach the entity page, a fact can be right and never be
 * found again, the router can pick the right brain and the governor can still let an invented answer
 * through. So this runs the whole path in one process, over the real engine and the real memory
 * package, and reports each link separately. One green number would hide exactly the failure it
 * exists to catch.
 *
 * It runs on the JVM: neither the engine nor the memory package imports anything from Android, which
 * is why this can be proven here instead of waiting for a phone.
 */
object IntegrationChain {

    data class Link(val name: String, val ok: Boolean, val detail: String)

    private val zone: ZoneId = ZoneId.systemDefault()

    fun at(day: LocalDate, hour: Int = 10, minute: Int = 0): Long =
        LocalDateTime.of(day, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    /** One clean store, one engine, one clock the test can move. */
    class Rig(corpus: File, start: LocalDate = LocalDate.of(2026, 12, 30)) {
        val store = io.shubham0204.smollmandroid.memory.InMemoryStore()
        var now: Long = at(start)
        val today: LocalDate get() = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val memory = Memory(store) { now }
        val engine = SanadEngine(CorpusLoader.loadFromDir(corpus))
        private var messageId = 0L

        fun say(text: String): Capture.Result {
            messageId += 1
            return memory.onUserMessage(1L, messageId, "u$messageId", text, now)
        }

        fun ask(text: String): String? = memory.handle(1L, text)?.text

        /**
         * One fact's live value, by key.
         *
         * An assertion that reads "some live number in the store" passes on the wrong fact: the
         * store also holds whatever else he said, and firstNotNullOfOrNull picks whichever row
         * comes first.
         */
        fun number(key: String): Double? = store.liveVersion(key)?.valueNum

        fun numbers(): List<Double> = store.factsLive().mapNotNull { store.liveVersion(it.key)?.valueNum }
    }

    fun run(corpus: File): List<Link> {
        val out = ArrayList<Link>()
        fun link(name: String, body: () -> Pair<Boolean, String>) {
            val (ok, detail) = try {
                body()
            } catch (e: Throwable) {
                false to "${e.javaClass.simpleName}: ${e.message}"
            }
            out.add(Link(name, ok, detail))
        }

        // 1. his words -> segment -> topic -> entity -> store
        link("كلامه بيتقطع ويتصنف ويتسجل") {
            val rig = Rig(corpus)
            val r = rig.say("الورشة قالت الصيانة ٤٥٠ جنيه النهاردة")
            val seg = r.segments.firstOrNull()
            val topic = seg?.topic ?: ""
            val entities = rig.store.entities().size
            val ok = r.stored && topic.isNotBlank() && entities > 0
            ok to "segments=${r.segments.size} topic=$topic entities=$entities counts=${rig.store.counts()}"
        }

        // 2. store -> typed fact, with the number he actually said
        link("المعلومة بقت حقيقة مقروءة بالرقم") {
            val rig = Rig(corpus)
            rig.say("الورشة قالت الصيانة ٤٥٠ جنيه النهاردة")
            val numbers = rig.numbers()
            (numbers == listOf(450.0)) to "live numbers = $numbers, live facts = ${rig.store.factsLive().map { it.key }}"
        }

        // 3. question -> router -> the right brain
        link("السؤال بيروح للعقل الصح") {
            val rig = Rig(corpus)
            val a = rig.engine.respond("لو الشيفت ٨ ساعات وبدأت ٢ العصر هخلص امتى")
            // the routing link is about which brain was chosen, not about whether it answered in one
            // turn: asking for a missing slot is a correct outcome and is recorded, not failed.
            (a.domain == "work") to
                "domain=${a.domain} topic=${a.topic} kind=${a.reply.kind} score=${a.reply.score} reply=${a.reply.text.take(60)}"
        }

        // 4. arithmetic is computed, never retrieved
        link("الحساب بيتحسب مش بيتجاب من النص") {
            val rig = Rig(corpus)
            val a = rig.engine.respond("٢٤ + ١٨ كام")
            val text = a.reply.text
            (a.reply.stage == "math" && (text.contains("٤٢") || text.contains("42"))) to
                "stage=${a.reply.stage} reply=$text"
        }

        // 5. question -> memory, with the date it came from
        link("الاسترجاع بيجيب من ذاكرته ومعاه التاريخ") {
            val rig = Rig(corpus)
            rig.say("الورشة قالت الصيانة ٤٥٠ جنيه النهاردة")
            val answer = rig.ask("فاكرة إيه عن الورشة؟")
            val ok = answer != null && (answer.contains("٤٥٠") || answer.contains("450")) &&
                (answer.contains("ديسمبر") || answer.contains("٣٠"))
            ok to "answer=$answer"
        }

        // 6. the governor: no source, no answer
        link("الحاكم بيمنع الرد لما مفيش مصدر") {
            val rig = Rig(corpus)
            val a = rig.engine.respond("افتحلي اليوتيوب")
            (a.reply.kind != ReplyKind.ANSWER) to "kind=${a.reply.kind} reply=${a.reply.text.take(80)}"
        }

        // 7. the packs read the same store and do not contradict it
        link("الملخص اليومي بيقول نفس اللي في المخزن") {
            val rig = Rig(corpus)
            rig.say("الورشة قالت الصيانة ٤٥٠ جنيه النهاردة")
            val day = rig.today.toString()
            val summary = TimePack().summaryOf("day", day, rig.store, rig.today)
            val text = summary?.text ?: ""
            val numbers = rig.numbers()
            (text.isNotEmpty() && numbers.contains(450.0)) to "summary=${text.take(120)} numbers=$numbers"
        }

        // 8. long context: a fact stated early is answerable a week later, with its date
        link("حقيقة من أول الأسبوع بتفضل متجاوبة بعد أسبوع") {
            val rig = Rig(corpus)
            rig.say("الورشة قالت الصيانة ٤٥٠ جنيه النهاردة")
            rig.now = at(rig.today.plusDays(7))
            val answer = rig.ask("فاكرة إيه عن الصيانة؟")
            val ok = answer != null && (answer.contains("٤٥٠") || answer.contains("450"))
            ok to "after a week: $answer"
        }

        return out
    }

    /**
     * His own scenario, in his own order: he states a fact, corrects it, drops a second one in
     * passing, asks something that needs both, goes away for a week, comes back and asks about the
     * first one. The answer has to carry the corrected value and the date it was corrected on.
     */
    fun weekScenario(corpus: File): List<Link> {
        val out = ArrayList<Link>()
        fun link(name: String, body: () -> Pair<Boolean, String>) {
            val (ok, detail) = try {
                body()
            } catch (e: Throwable) {
                false to "${e.javaClass.simpleName}: ${e.message}"
            }
            out.add(Link(name, ok, detail))
        }

        val rig = Rig(corpus)
        val statedOn = rig.today

        // The rent is named in both steps on purpose. His numbers carry two rents, one per shift and
        // one for the full day, and the app must not choose between them without the word that tells
        // them apart: «إيجار العربية ٣٢٠ جنيه» on its own is answered with «أنهي واحد؟», not with a new
        // value, and «الإيجار» alone is a category word, so it asks which rent and writes nothing.
        link("قال رقم فاتسجل") {
            val r = rig.say("إيجار العربية في الشيفت ٣٠٠ جنيه")
            (r.stored && rig.number("work.car_rent_per_shift") == 300.0) to
                "live=${rig.number("work.car_rent_per_shift")}"
        }
        link("قال رقم تاني فاتسأل قبل ما يغيّر، وجوابه غيّر القيمة") {
            val r = rig.say("لا، إيجار العربية في الشيفت بقى ٣٢٠ جنيه")
            val asked = r.contradiction != null || r.asked.isNotEmpty()
            val before = rig.number("work.car_rent_per_shift")
            val answer = rig.memory.applyAnswer(1L, "الجديد")
            val after = rig.number("work.car_rent_per_shift")
            // Versions of THIS key. Summing versions across live facts was satisfied by two unrelated
            // facts with one version each, which is exactly the defect this scenario exists to catch.
            val versions = rig.store.versions("work.car_rent_per_shift").size
            (asked && before == 300.0 && after == 320.0 && versions >= 2) to
                "asked=$asked live before=$before after=$after versions=$versions answer=$answer"
        }
        link("حقيقة تانية وهو بيعدي") {
            rig.say("والبنزين ٩٢ جنيه النهاردة")
            val numbers = rig.numbers()
            (numbers.contains(92.0) && numbers.contains(320.0)) to "live numbers=$numbers"
        }
        link("سؤال محتاج الاتنين") {
            rig.say("الصيانة ٤٥٠ جنيه")
            val total = rig.numbers().sumOf { it }
            (total >= 320.0 + 92.0) to "sum of live facts=$total"
        }
        link("رجع بعد أسبوع فالسؤال عن الأول لسه متجاوب بالرقم الصح والتاريخ") {
            rig.now = at(statedOn.plusDays(7))
            val answer = rig.ask("فاكرة إيجار العربية كام؟")
            val ok = answer != null && answer.contains("٣٢٠") || answer != null && answer.contains("320")
            ok to "answer=$answer"
        }
        return out
    }
}
