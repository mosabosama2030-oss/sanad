package io.shubham0204.smollmandroid.memory.harness

import java.io.File

/**
 * The transaction rule, as a check instead of a habit.
 *
 * Every multi-write path in the memory package must open a transaction. This walks the package and
 * reports any function that writes to the store twice (or writes inside a loop) without one, so the
 * next occurrence is caught by a test rather than by a reviewer noticing it.
 */
object TransactionAudit {

    private val WRITE = Regex("store\\.(insert|update|delete|upsert|setPack|clearAll|closeVersion)\\w*\\s*\\(")

    data class Violation(val file: String, val function: String, val writes: Int, val loops: Boolean)

    fun scan(root: File): List<Violation> {
        val out = ArrayList<Violation>()
        val files = root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
        for (f in files) {
            val text = f.readText()
            for ((name, body) in functions(text)) {
                if (body.contains("store.transaction")) continue
                if (inherited(text, at = text.indexOf("fun " + name + "("))) continue
                val writes = WRITE.findAll(body).count()
                val loops = body.contains("for (") || body.contains("while (")
                if (writes >= 2 || (writes >= 1 && loops)) {
                    out.add(Violation(f.relativeTo(root).path, name, writes, loops))
                }
            }
        }
        return out
    }

    /** A function may say so when its caller holds the transaction: `// tx-inherited`. */
    private fun inherited(text: String, at: Int): Boolean {
        if (at < 0) return false
        val from = maxOf(0, at - 160)
        return text.substring(from, at).contains("tx-inherited")
    }

    /** A crude but honest function splitter: from `fun name(` to the matching closing brace. */
    private fun functions(text: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var i = 0
        while (true) {
            val at = text.indexOf("fun ", i)
            if (at < 0) break
            val nameEnd = text.indexOf('(', at)
            if (nameEnd < 0) break
            val name = text.substring(at + 4, nameEnd).trim()
            // An expression body (`fun f() = ...`) ends at the end of its line, not at the next brace.
            val lineEnd = text.indexOf('\n', nameEnd).let { if (it < 0) text.length else it }
            val head = text.substring(nameEnd, lineEnd)
            if (head.contains("=") && !head.contains("{")) {
                out.add(name to head)
                i = lineEnd
                continue
            }
            var depth = 0
            var started = false
            var j = nameEnd
            var end = -1
            while (j < text.length) {
                when (text[j]) {
                    '{' -> { depth++; started = true }
                    '}' -> { depth--; if (started && depth == 0) { end = j; break } }
                }
                j++
            }
            if (end > 0) {
                out.add(name to text.substring(nameEnd, end))
                i = end
            } else {
                i = nameEnd
            }
        }
        return out
    }
}
