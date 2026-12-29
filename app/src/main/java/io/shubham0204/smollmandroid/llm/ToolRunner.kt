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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LOGTAG = "[ToolRunner]"
private val LOGD: (String) -> Unit = { Log.d(LOGTAG, it) }

/**
 * The small set of things a language model should never guess (L5): arithmetic, the current date
 * and time, and what the user said before. Each one is computed here, on the phone, and handed to
 * the model as a fact in the prompt.
 *
 * This is deliberately not a tool-calling protocol. A 4B model on a phone does not follow one
 * reliably, and a wrong tool call is worse than no tool at all. Recognising the intent in Kotlin
 * and computing the answer exactly costs nothing and cannot hallucinate a number.
 */
class ToolRunner(private val localSearch: LocalSearch) {

    /** Returns a short note describing the tool result, or an empty string when none applies. */
    fun run(query: String, skipRecentIds: Set<Long> = emptySet()): String {
        arithmetic(query)?.let { return it }
        dateTime(query)?.let { return it }
        return search(query, skipRecentIds)
    }

    /**
     * Evaluates an expression the user actually typed, e.g. "١٧٪ من ٢٤٠" is not attempted (that
     * needs language understanding), but "240 * 0.17" and "احسب 240*0.17" are.
     */
    private fun arithmetic(query: String): String? {
        val normalized = normalizeDigits(query).replace('×', '*').replace('÷', '/').replace('x', '*')
        val candidate = EXPRESSION.find(normalized)?.value?.trim() ?: return null
        if (candidate.count { it.isDigit() } == 0) {
            return null
        }
        if (candidate.none { it in "+-*/" }) {
            return null
        }
        val value = try {
            ExpressionParser(candidate).parse()
        } catch (e: Exception) {
            LOGD("Not an expression: ${e.message}")
            return null
        }
        if (value.isNaN() || value.isInfinite()) {
            return null
        }
        val shown =
            if (value == value.toLong().toDouble()) {
                value.toLong().toString()
            } else {
                String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
            }
        return "نتيجة الحساب (محسوبة في التطبيق، استخدم الرقم ده زي ما هو): $candidate = $shown"
    }

    /** The device clock, formatted the way it is written in Egypt. */
    private fun dateTime(query: String): String? {
        if (TIME_WORDS.none { query.contains(it) }) {
            return null
        }
        val now = Date()
        val date = SimpleDateFormat("EEEE d MMMM yyyy", Locale("ar", "EG")).format(now)
        val time = SimpleDateFormat("h:mm a", Locale("ar", "EG")).format(now)
        return "الوقت الحالي من ساعة الموبايل (متخمّنش غيره): $date، الساعة $time"
    }

    private fun search(query: String, skipRecentIds: Set<Long>): String {
        val matches = localSearch.search(query, skipRecentIds, 2)
        if (matches.isEmpty()) {
            return ""
        }
        val note = StringBuilder("حاجات قالها المستخدم قبل كده (من محادثاته المحفوظة):")
        for (message in matches) {
            note.append("\n- ")
            note.append(if (message.isUserMessage) "المستخدم: " else "سند: ")
            note.append(message.message.trim().replace("\n", " ").take(140))
        }
        return note.toString()
    }

    private fun normalizeDigits(text: String): String {
        val builder = StringBuilder(text.length)
        for (character in text) {
            val code = character.code
            when (code) {
                in 0x0660..0x0669 -> builder.append(code - 0x0660) // Arabic-Indic
                in 0x06F0..0x06F9 -> builder.append(code - 0x06F0) // extended Arabic-Indic
                else -> builder.append(character)
            }
        }
        return builder.toString()
    }

    private companion object {
        val EXPRESSION = Regex("[-+*/()0-9.,\\s]{3,}")
        val TIME_WORDS =
            listOf("الساعة", "الوقت", "التاريخ", "النهاردة", "النهارده", "امتى", "إمتى", "اليوم", "تاريخ")
    }
}

/**
 * A tiny recursive-descent evaluator for + - * / and parentheses. Written by hand rather than
 * using a scripting engine, because running arbitrary text as code on the user's phone is not
 * something this app should ever do.
 */
private class ExpressionParser(private val input: String) {
    private var position = 0

    fun parse(): Double {
        val value = parseSum()
        skipSpaces()
        if (position < input.length) {
            throw IllegalArgumentException("unexpected character at $position")
        }
        return value
    }

    private fun parseSum(): Double {
        var value = parseProduct()
        while (true) {
            skipSpaces()
            when {
                consume('+') -> value += parseProduct()
                consume('-') -> value -= parseProduct()
                else -> return value
            }
        }
    }

    private fun parseProduct(): Double {
        var value = parseAtom()
        while (true) {
            skipSpaces()
            when {
                consume('*') -> value *= parseAtom()
                consume('/') -> {
                    val divisor = parseAtom()
                    if (divisor == 0.0) {
                        throw ArithmeticException("division by zero")
                    }
                    value /= divisor
                }
                else -> return value
            }
        }
    }

    private fun parseAtom(): Double {
        skipSpaces()
        if (consume('(')) {
            val value = parseSum()
            skipSpaces()
            if (!consume(')')) {
                throw IllegalArgumentException("missing )")
            }
            return value
        }
        val start = position
        while (position < input.length && (input[position].isDigit() || input[position] == '.')) {
            position++
        }
        if (start == position) {
            throw IllegalArgumentException("expected a number at $position")
        }
        return input.substring(start, position).toDouble()
    }

    private fun consume(character: Char): Boolean {
        skipSpaces()
        if (position < input.length && input[position] == character) {
            position++
            return true
        }
        return false
    }

    private fun skipSpaces() {
        while (position < input.length && input[position].isWhitespace()) {
            position++
        }
    }
}
