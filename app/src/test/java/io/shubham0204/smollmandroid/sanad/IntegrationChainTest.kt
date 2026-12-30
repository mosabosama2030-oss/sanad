package io.shubham0204.smollmandroid.sanad

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chain as a gate: every link has its own assertion, so a break names the link that broke.
 *
 * A single test with a single boolean would go red without saying where the chain came apart, and the
 * whole point of this file is that the wiring is checked link by link rather than averaged.
 */
class IntegrationChainTest {

    /** Unit tests run with the module directory as the working directory. */
    private fun corpus(): File {
        val candidates =
            listOf(
                File("src/main/assets/corpus"),
                File("app/src/main/assets/corpus"),
            )
        return candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError(
                "corpus not found from ${File(".").absolutePath}; looked in " +
                    candidates.joinToString { it.path },
            )
    }

    @Test
    fun `every link in the chain holds`() {
        val links = IntegrationChain.run(corpus())
        println("---- chain ----")
        links.forEach { println((if (it.ok) "PASS  " else "FAIL  ") + it.name + "\n        " + it.detail) }
        val broken = links.filterNot { it.ok }
        assertTrue(
            "broken links: " + broken.joinToString { "${it.name} (${it.detail})" },
            broken.isEmpty(),
        )
    }

    /**
     * The assertion that was satisfied by the defect it was written to catch.
     *
     * The week scenario used to assert "at least two versions" by summing versions across every live
     * fact. Two unrelated facts with one version each satisfied it while the fact under test had not
     * changed at all. A correction is two versions of ONE key, and the old shape has to fail here so
     * the next defect of that shape cannot pass.
     */
    @Test
    fun `two live facts with one version each are not a correction`() {
        val store = io.shubham0204.smollmandroid.memory.InMemoryStore()
        val day = "2026-12-30"
        for ((key, value) in listOf("work.car_rent_per_shift" to 300.0, "general.الايجار" to 320.0)) {
            liveFact(store, key, value, day)
        }
        val acrossFacts = store.factsLive().sumOf { store.versions(it.key).size }
        val oneKey = store.versions("work.car_rent_per_shift").size
        assertTrue("the old shape is satisfied by two unrelated facts", acrossFacts >= 2)
        assertFalse("a correction is two versions of one key", oneKey >= 2)
    }

    /**
     * One live fact with one version, written the way production writes it: inside a transaction.
     *
     * The transaction audit covers the test tree too, and it should. An exception carved out for
     * tests is the kind of exception that later covers a helper which ships, so the rule stays
     * uniform and this helper is where the write path lives.
     */
    private fun liveFact(
        store: io.shubham0204.smollmandroid.memory.MemoryStore,
        key: String,
        value: Double,
        day: String,
    ) {
        store.transaction {
            store.insertFact(io.shubham0204.smollmandroid.memory.Fact(key = key, subject = key, dateVerified = day))
            val vid =
                store.insertVersion(
                    io.shubham0204.smollmandroid.memory.FactVersion(
                        factKey = key,
                        valueText = value.toLong().toString(),
                        valueNum = value,
                        dateFrom = day,
                    ),
                )
            store.updateFact(store.fact(key)!!.copy(liveVersionId = vid))
        }
    }

    @Test
    fun `his week, from stating a fact to asking about it seven days later`() {
        val links = IntegrationChain.weekScenario(corpus())
        println("---- scenario ----")
        links.forEach { println((if (it.ok) "PASS  " else "FAIL  ") + it.name + "\n        " + it.detail) }
        val broken = links.filterNot { it.ok }
        assertTrue(
            "broken steps: " + broken.joinToString { "${it.name} (${it.detail})" },
            broken.isEmpty(),
        )
    }
}
