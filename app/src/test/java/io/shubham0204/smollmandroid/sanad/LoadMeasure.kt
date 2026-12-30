package io.shubham0204.smollmandroid.sanad

import io.shubham0204.smollmandroid.engine.CorpusLoader
import io.shubham0204.smollmandroid.engine.Domain
import io.shubham0204.smollmandroid.engine.ReplyKind
import io.shubham0204.smollmandroid.engine.SanadEngine
import java.io.File

/**
 * The load question, answered with numbers instead of adjectives: how long does it take to bring a
 * 10,000-intent corpus up, how much memory does it hold afterwards, and what does one question cost
 * once it is up.
 *
 * Every number here is measured on the JVM the tests run on, which is a desktop-class CPU. A phone is
 * slower; the multiplier is not guessed here, it is measured on a device separately.
 */
object LoadMeasure {

    data class Numbers(
        val intents: Int,
        val files: Int,
        val bytesOnDisk: Long,
        val generateMs: Long,
        val loadMs: Long,
        val heapBeforeMb: Double,
        val heapAfterMb: Double,
        val queryAvgMs: Double,
        val queryP95Ms: Double,
        val answered: Int,
        val asked: Int,
    ) {
        fun report(): String = buildString {
            appendLine("intents=${intents} files=${files} onDisk=${bytesOnDisk / 1024}KB")
            appendLine("generate=${generateMs}ms load=${loadMs}ms")
            appendLine("heap before=${"%.1f".format(heapBeforeMb)}MB after=${"%.1f".format(heapAfterMb)}MB delta=${"%.1f".format(heapAfterMb - heapBeforeMb)}MB")
            appendLine("query avg=${"%.2f".format(queryAvgMs)}ms p95=${"%.2f".format(queryP95Ms)}ms answered=$answered/$asked")
        }
    }

    fun run(spec: SyntheticCorpus.Spec = SyntheticCorpus.Spec(), root: File? = null): Numbers {
        val dir = root ?: File(System.getProperty("java.io.tmpdir"), "sanad-load-${System.nanoTime()}")
        val genStart = System.nanoTime()
        SyntheticCorpus.write(dir, spec)
        val generateMs = (System.nanoTime() - genStart) / 1_000_000
        val files = dir.walkTopDown().count { it.isFile }
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

        val heapBefore = heapMb()
        val loadStart = System.nanoTime()
        val domains: List<Domain> = CorpusLoader.loadFromDir(dir)
        val loadMs = (System.nanoTime() - loadStart) / 1_000_000
        val heapAfter = heapMb()

        val engine = SanadEngine(domains)
        val questions = sampleQuestions(spec)
        // one warm-up pass so class loading and JIT are not billed to the first question
        questions.take(5).forEach { engine.respond(it) }
        val times = LongArray(questions.size)
        var answered = 0
        for ((i, q) in questions.withIndex()) {
            val t0 = System.nanoTime()
            val answer = engine.respond(q)
            times[i] = System.nanoTime() - t0
            if (answer.reply.kind == ReplyKind.ANSWER || answer.reply.kind == ReplyKind.CLARIFY) answered++
        }
        times.sort()
        val avg = times.average() / 1_000_000.0
        val p95 = times[(times.size * 95 / 100).coerceAtMost(times.size - 1)] / 1_000_000.0

        if (root == null) dir.deleteRecursively()
        return Numbers(
            intents = spec.intents,
            files = files,
            bytesOnDisk = bytes,
            generateMs = generateMs,
            loadMs = loadMs,
            heapBeforeMb = heapBefore,
            heapAfterMb = heapAfter,
            queryAvgMs = avg,
            queryP95Ms = p95,
            answered = answered,
            asked = questions.size,
        )
    }

    /** Questions taken from the corpus itself, so routing has a real target to find. */
    private fun sampleQuestions(spec: SyntheticCorpus.Spec, n: Int = 60): List<String> {
        val out = ArrayList<String>(n)
        for (i in 0 until n) {
            val subject = listOf("الشيفت", "الحساب", "المشوار", "الفاتورة", "الإيجار")[i % 5]
            val verb = listOf("عايز", "فاكر", "قولي", "احسب", "سجل")[(i / 5) % 5]
            out.add("$verb $subject النهاردة")
        }
        return out
    }

    fun heapMb(): Double {
        val rt = Runtime.getRuntime()
        repeat(3) {
            System.gc()
            Thread.sleep(30)
        }
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
    }
}
