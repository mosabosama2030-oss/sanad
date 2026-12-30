/*
 * Copyright (C) 2025 Shubham Panchal
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.shubham0204.smollmandroid.llm

import android.util.Log
import io.shubham0204.smollmandroid.data.AppDB
import io.shubham0204.smollmandroid.data.ChatMessage
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ln

private const val LOGTAG = "[LocalSearch]"
private const val PAGE_SIZE = 2000
/** Newest messages are the ones a question is about; older ones stay searchable only up to this. */
private const val MAX_INDEXED_MESSAGES = 200_000
private val LOGD: (String) -> Unit = { Log.d(LOGTAG, it) }

/**
 * Local search over everything the user has already written in the app (L4).
 *
 * It runs entirely on the phone and needs no second model: the index is built in memory from the
 * stored messages and scored with BM25, which is the standard keyword ranking used by search
 * engines. That is enough for the questions people actually ask a chat assistant ("what did we say
 * about the flat", "the number I saved last week"), and it costs nothing in RAM compared with
 * loading an embedding model next to a 4B one.
 *
 * Arabic is normalised before indexing, because the same word is written several ways: alef with
 * and without hamza, ya with and without dots, ta marbuta and ha, and the harakat that most people
 * do not type.
 */
class LocalSearch(private val appDB: AppDB) {
    private class Doc(val message: ChatMessage, val termCounts: Map<String, Int>, val length: Int)

    @Volatile private var docs: List<Doc> = emptyList()
    @Volatile private var documentFrequency: Map<String, Int> = emptyMap()
    @Volatile private var averageLength: Double = 0.0
    @Volatile private var indexedMessages = -1L
    private val indexing = AtomicBoolean(false)

    /** Builds the index once, and again whenever new messages have been stored since last time. */
    fun ensureIndexed() {
        if (!indexing.compareAndSet(false, true)) {
            return
        }
        try {
            // Paged on purpose: at 200k messages the whole table is 4.9 MB and 137 ms in one call,
            // and it only grows. The index still covers everything; it is read in pages.
            val total = appDB.countMessages()
            if (total == indexedMessages) {
                return
            }
            val built = ArrayList<Doc>(total.coerceAtMost(MAX_INDEXED_MESSAGES.toLong()).toInt())
            val df = HashMap<String, Int>()
            var totalLength = 0
            var offset = 0
            while (offset < total && built.size < MAX_INDEXED_MESSAGES) {
                val page = appDB.getMessagesPage(PAGE_SIZE, offset)
                if (page.isEmpty()) {
                    break
                }
                for (message in page) {
                    val terms = tokenize(message.message)
                    if (terms.isEmpty()) {
                        continue
                    }
                    val counts = HashMap<String, Int>()
                    for (term in terms) {
                        counts[term] = (counts[term] ?: 0) + 1
                    }
                    for (term in counts.keys) {
                        df[term] = (df[term] ?: 0) + 1
                    }
                    built.add(Doc(message, counts, terms.size))
                    totalLength += terms.size
                }
                offset += PAGE_SIZE
            }
            docs = built
            documentFrequency = df
            averageLength = if (built.isEmpty()) 0.0 else totalLength.toDouble() / built.size
            indexedMessages = total
            LOGD("Indexed ${built.size} messages")
        } catch (e: Exception) {
            LOGD("Could not build the index: ${e.message}")
        } finally {
            indexing.set(false)
        }
    }

    /**
     * The best matches for a question, newest first among equals. Messages that are already part
     * of the context (`skipRecentIds`) are left out so the same lines are not sent twice.
     */
    fun search(query: String, skipRecentIds: Set<Long> = emptySet(), limit: Int = 2): List<ChatMessage> {
        val queryTerms = tokenize(query).distinct()
        if (queryTerms.isEmpty() || docs.isEmpty() || averageLength <= 0.0) {
            return emptyList()
        }
        val total = docs.size.toDouble()
        val scored = ArrayList<Pair<ChatMessage, Double>>()
        for (doc in docs) {
            if (doc.message.id in skipRecentIds) {
                continue
            }
            var score = 0.0
            for (term in queryTerms) {
                val frequency = doc.termCounts[term] ?: continue
                val df = documentFrequency[term] ?: continue
                val idf = ln(1.0 + (total - df + 0.5) / (df + 0.5))
                val denominator =
                    frequency + BM25_K1 * (1.0 - BM25_B + BM25_B * doc.length / averageLength)
                score += idf * (frequency * (BM25_K1 + 1.0)) / denominator
            }
            if (score > 0.0) {
                scored.add(doc.message to score)
            }
        }
        return scored.sortedByDescending { it.second }.take(limit).map { it.first }
    }

    /**
     * A short note for the system prompt listing what was said before about this question, or an
     * empty string when nothing relevant was found. It quotes the user's own words, so the model
     * has facts rather than a guess.
     */
    fun recallNote(query: String, skipRecentIds: Set<Long> = emptySet()): String {
        val matches = search(query, skipRecentIds, RECALL_MATCHES)
        if (matches.isEmpty()) {
            return ""
        }
        val lines = StringBuilder()
        lines.append("حاجات قالها المستخدم قبل كده وليها علاقة بسؤاله (من محادثاته المحفوظة):")
        for (message in matches) {
            val text = message.message.trim().replace("\n", " ").take(RECALL_CHARS)
            lines.append("\n- ")
            lines.append(if (message.isUserMessage) "المستخدم: " else "سند: ")
            lines.append(text)
        }
        lines.append("\nاستخدمها لو مفيدة، ومتقولش إنك بتفتكر كل حاجة.")
        return lines.toString()
    }

    /** Arabic-aware tokenizer: drops diacritics, unifies letter shapes, removes stop words. */
    private fun tokenize(text: String): List<String> {
        if (text.isBlank()) {
            return emptyList()
        }
        val normalized =
            text.lowercase()
                .replace(DIACRITICS, "")
                .replace('أ', 'ا')
                .replace('إ', 'ا')
                .replace('آ', 'ا')
                .replace('ى', 'ي')
                .replace('ة', 'ه')
                .replace('ؤ', 'و')
                .replace('ئ', 'ي')
                .replace(NON_WORD, " ")
        return normalized.split(' ').filter { it.length > 1 && it !in STOP_WORDS }
    }

    private companion object {
        const val BM25_K1 = 1.2
        const val BM25_B = 0.75
        const val RECALL_MATCHES = 2
        const val RECALL_CHARS = 140
        val DIACRITICS = Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]")
        val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

        // Words that carry no meaning for search on their own.
        val STOP_WORDS =
            setOf(
                "من", "في", "علي", "على", "عن", "الي", "اللي", "ايه", "إيه", "هو", "هي",
                "انا", "أنا", "انت", "أنت", "احنا", "كان", "كانت", "ده", "دي", "كده",
                "ولا", "او", "أو", "و", "لو", "مع", "بس", "زي", "بعد", "قبل", "كل",
                "the", "a", "an", "is", "are", "was", "were", "to", "of", "and", "in", "on",
                "for", "what", "did", "we", "i", "you", "it", "that", "this",
            )
    }
}
