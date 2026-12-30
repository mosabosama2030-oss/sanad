package io.shubham0204.smollmandroid.sanad

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gate. A corpus that cannot come up inside the budget is a corpus that does not ship, and the
 * build has to say so rather than publish an APK that takes four seconds to open a chat.
 *
 * The ceilings are set for the JVM the tests run on. They are a regression guard, not a claim about
 * the phone: the phone number comes from a device run, and this file does not pretend to be it.
 */
class LoadBudgetTest {

    @Test
    fun `ten thousand intents load inside the budget`() {
        val n = LoadMeasure.run(SyntheticCorpus.Spec())
        println("---- sanad load budget ----")
        println(n.report())
        println("----------------------------")

        assertTrue("corpus did not load: ${n.intents} intents", n.intents == 10_000)
        assertTrue("load took ${n.loadMs}ms, budget ${LOAD_BUDGET_MS}ms", n.loadMs <= LOAD_BUDGET_MS)
        assertTrue("question p95 ${n.queryP95Ms}ms, budget ${QUERY_P95_BUDGET_MS}ms", n.queryP95Ms <= QUERY_P95_BUDGET_MS)
        assertTrue("retained heap ${n.heapAfterMb}MB, budget ${HEAP_BUDGET_MB}MB", n.heapAfterMb - n.heapBeforeMb <= HEAP_BUDGET_MB)
        // A corpus that loads fast and answers nothing is worse than a slow one.
        assertTrue("only ${n.answered}/${n.asked} questions got an answer", n.answered >= n.asked / 2)
    }

    private companion object {
        const val LOAD_BUDGET_MS = 1500L
        const val QUERY_P95_BUDGET_MS = 25.0
        const val HEAP_BUDGET_MB = 96.0
    }
}
