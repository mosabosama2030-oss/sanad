package io.shubham0204.smollmandroid.engine

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * The growth loop: every question Sanad could not answer is kept, so the corpus grows from his own
 * words instead of from guesses.
 *
 * A miss records the normalised text, the best score, and the domain/topic that came closest. The
 * report groups them so it is obvious which topic needs intents and which topic does not exist yet.
 */
class MissLog(private val file: File) {

    constructor(context: Context) : this(File(context.filesDir, "sanad-misses.jsonl"))

    fun record(text: String, answer: Answer) {
        val json =
            JSONObject()
                .put("q", text)
                .put("norm", ArabicText.normalise(text))
                .put("score", answer.reply.score)
                .put("kind", answer.reply.kind.name)
                .put("domain", answer.domain ?: "")
                .put("topic", answer.topic ?: "")
                .put("best_intent", answer.reply.intentId ?: "")
                .put("at", System.currentTimeMillis())
        runCatching { file.appendText(json.toString() + "\n") }
    }

    fun misses(): List<JSONObject> =
        runCatching {
                file.readLines()
                    .filter { it.isNotBlank() }
                    .map { JSONObject(it) }
            }
            .getOrDefault(emptyList())

    /** Misses grouped by the domain/topic that came closest, worst first. */
    fun report(): List<Pair<String, Int>> {
        val counts = HashMap<String, Int>()
        for (m in misses()) {
            val domain = m.optString("domain").ifEmpty { "?" }
            val topic = m.optString("topic").ifEmpty { "-" }
            val key = "$domain/$topic"
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    fun clear() {
        runCatching { file.delete() }
    }
}
