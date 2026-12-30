package io.shubham0204.smollmandroid.sanad

import java.io.File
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
