#!/usr/bin/env bash
# Run the Sanad engine against its own test sets, with no Android SDK, no gradle and no CI.
#
#   bash tools/run-engine-locally.sh            # both sets
#   bash tools/run-engine-locally.sh testset    # the 66 real questions
#   bash tools/run-engine-locally.sh adversarial # the 25 that must never get an invented answer
#   bash tools/run-engine-locally.sh context     # the 38 context vectors, and a two-turn smoke with the flag on
#
# It downloads the Kotlin compiler and the two serialization jars once into /tmp/sanad-runner,
# pulls a fresh copy of main, and compiles only the engine package. A question answered locally
# in about a second is the difference between knowing and pushing to find out.
set -euo pipefail

KT=/tmp/sanad-runner
if [ ! -x "$KT/kotlinc/bin/kotlinc" ]; then
  mkdir -p "$KT" && cd "$KT"
  curl -sL -o kotlinc.zip https://github.com/JetBrains/kotlin/releases/download/v2.0.21/kotlin-compiler-2.0.21.zip
  unzip -q -o kotlinc.zip
  curl -sLO https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.7.3/kotlinx-serialization-core-jvm-1.7.3.jar
  curl -sLO https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.7.3/kotlinx-serialization-json-jvm-1.7.3.jar
fi

WORK=$KT/work
rm -rf "$WORK" && mkdir -p "$WORK" && cd "$WORK"
# Always a fresh tree: a cached raw file once served a version of the engine that no longer existed.
curl -sL https://codeload.github.com/mosabosama2030-oss/sanad/tar.gz/refs/heads/main -o r.tgz
tar xzf r.tgz && cd sanad-main

mkdir -p src stubs/android/content runner
cp app/src/main/java/io/shubham0204/smollmandroid/engine/*.kt src/
rm -f src/MissLog.kt                       # needs org.json; the runner never writes a miss log
cp -r app/src/main/java/io/shubham0204/smollmandroid/engine/math src/
mkdir -p app/src/main/assets app/src/test
cp -r app/src/main/assets/context app/src/main/assets/context 2>/dev/null || true
cp -r app/src/test/resources app/src/test/resources 2>/dev/null || true

cat > stubs/android/content/Context.kt <<'EOF'
package android.content
import android.content.res.AssetManager
class Context { val assets: AssetManager get() = throw UnsupportedOperationException("stub") }
EOF
cat > stubs/android/content/AssetManager.kt <<'EOF'
package android.content.res
import java.io.InputStream
class AssetManager {
    fun open(name: String): InputStream = throw UnsupportedOperationException("stub")
    fun list(path: String): Array<String> = throw UnsupportedOperationException("stub")
}
EOF
cat > runner/Runner.kt <<'EOF'
import io.shubham0204.smollmandroid.engine.ContextRules
import io.shubham0204.smollmandroid.engine.CorpusLoader
import io.shubham0204.smollmandroid.engine.CtxEntity
import io.shubham0204.smollmandroid.engine.CtxState
import io.shubham0204.smollmandroid.engine.DialogueState
import io.shubham0204.smollmandroid.engine.FactsLoader
import io.shubham0204.smollmandroid.engine.SanadEngine
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable data class Case(val q: String, val intent: String? = null)
@Serializable data class CaseFile(val cases: List<Case>)

fun main(args: Array<String>) {
    val root = File("app")
    val domains = CorpusLoader.loadFromDir(File(root, "src/main/assets/corpus"))
    val facts = FactsLoader.loadFromDir(File(root, "src/main/assets/knowledge/facts.json"))
    val engine = SanadEngine(domains, null, facts)
    val json = Json { ignoreUnknownKeys = true }
    val want = args.getOrElse(0) { "all" }

    if (want == "all" || want == "testset") {
        val cases = json.decodeFromString<CaseFile>(File(root, "src/test/resources/testset.json").readText()).cases
        var fail = 0
        for ((i, c) in cases.withIndex()) {
            val a = engine.respond(c.q, DialogueState())
            val ok = if (c.intent == null) a.reply.kind.name != "ANSWER" else a.reply.intentId == c.intent
            if (!ok) {
                fail++
                println("FAIL q%02d  %s  expected=%s got=%s [%s]".format(i, c.q, c.intent, a.reply.intentId, a.reply.kind))
            }
        }
        println("TESTSET total=${cases.size} failed=$fail")
    }

    if (want == "all" || want == "context") {
        val rules = ContextRules.loadFromDir(File(root, "src/main/assets/context"))
        val vec = Json.parseToJsonElement(File(root, "src/test/resources/context-vectors.json").readText()).jsonObject["vectors"]!!.jsonArray
        var cfail = 0
        for (el in vec) {
            val v = el.jsonObject
            val id = v["id"]!!.jsonPrimitive.content
            val text = v["text"]!!.jsonPrimitive.content
            val st = CtxState()
            val s = v["state"]?.jsonObject
            fun str(k: String): String? = (s?.get(k) as? JsonPrimitive)?.contentOrNull
            fun num(k: String): Int? = (s?.get(k) as? JsonPrimitive)?.intOrNull
            fun bool(k: String): Boolean? = (s?.get(k) as? JsonPrimitive)?.booleanOrNull
            if (s != null) {
                str("last_intent")?.let { st.lastIntentId = it }
                num("last_intent_turn")?.let { st.lastIntentTurn = it }
                num("turn")?.let { st.turn = it }
                str("pending_slot")?.let { st.pendingSlot = it }
                str("last_question_kind")?.let { st.lastQuestionKind = it }
                str("last_reply_kind")?.let { st.lastReplyKind = it }
                str("last_answer_subject")?.let { st.lastAnswerSubject = it }
                bool("prev_was_fragment")?.let { st.prevWasFragment = it }
                bool("within_burst")?.let { if (it) st.lastMessageAtMs = 1L }
                bool("has_compute")?.let { if (it) st.lastRender["_compute"] = "1" }
                (s["entities"] as? JsonArray)?.forEach { e ->
                    if (e is JsonArray) st.entities.add(CtxEntity(e[0].jsonPrimitive.content, (e.getOrNull(1) as? JsonPrimitive)?.contentOrNull))
                }
                (s["topic_stack"] as? JsonArray)?.forEach { e -> st.topicStack.add((e as? JsonPrimitive)?.contentOrNull ?: "?") }
                for (k in listOf("slot_candidates", "topic_slot_matches", "candidate_count")) {
                    (s[k] as? JsonPrimitive)?.contentOrNull?.let { st.given[k] = it }
                }
                bool("grace_pending")?.let { st.given["grace_pending"] = it }
            }
            val want = v["expect"]!!.jsonObject["action"]!!.jsonPrimitive.content
            val got = rules.decide(text, st, 10_000L)
            if (got.action.name != want) {
                cfail++
                println("CTXFAIL $id \"$text\" want=$want got=${got.action.name} (${got.ruleId})")
            }
        }
        println("CONTEXT total=${vec.size} failed=$cfail")

        // The flag on, through the engine: two turns of the same conversation.
        val st = DialogueState()
        val e = SanadEngine(domains, null, facts, null, rules)
        val a1 = e.respond("الشيفت بتاعي هيخلص امتى؟", st)
        println("SMOKE1 ${a1.reply.kind} ${a1.reply.intentId}")
        val a2 = e.respond("وكمان؟", st)
        println("SMOKE2 ${a2.reply.kind} ${a2.reply.intentId} ${a2.trace.filter { it.name == "context" }.map { it.detail }}")
        val a3 = e.respond("2 العصر", st)
        println("SMOKE3 ${a3.reply.kind} ${a3.reply.intentId} ${a3.trace.filter { it.name == "context" }.map { it.detail }} :: ${a3.reply.text.take(70)}")
        val a4 = e.respond("8 ساعات", st)
        println("SMOKE4 ${a4.reply.kind} ${a4.reply.intentId} ${a4.trace.filter { it.name == "context" }.map { it.detail }} :: ${a4.reply.text.take(70)}")
        val plain = SanadEngine(domains, null, facts)
        val pst = DialogueState()
        val p1 = plain.respond("الشيفت بتاعي هيخلص امتى؟", pst)
        val p2 = plain.respond("2 العصر", pst)
        val p3 = plain.respond("8 ساعات", pst)
        println("OFF1 ${p1.reply.kind} ${p1.reply.intentId}")
        println("OFF2 ${p2.reply.kind} ${p2.reply.intentId} :: ${p2.reply.text.take(70)}")
        println("OFF3 ${p3.reply.kind} ${p3.reply.intentId} :: ${p3.reply.text.take(70)}")
        println("SLOTS " + pst.slots.map { "${it.key}=${it.value.value}(${it.value.source})" })
        println("RENDER " + pst.lastRender)
        println("COMPUTE " + io.shubham0204.smollmandroid.engine.Values.compute("shift_end", mapOf("start" to 840.0, "hours" to 8.0), java.time.LocalDateTime.now(), emptyMap()))
        val a5 = e.respond("لأ، أنا بدأت 3", st)
        println("SMOKE5TRACE " + a5.trace.filter { it.name == "assume" }.map { it.detail })
        println("SMOKE5 ${a5.reply.kind} ${a5.reply.intentId} ${a5.trace.filter { it.name == "context" }.map { it.detail }} :: ${a5.reply.text.take(70)}")
    }

    if (want == "all" || want == "adversarial") {
        val cases = json.decodeFromString<CaseFile>(File(root, "src/test/resources/regression.json").readText()).cases
        val adv = Json.parseToJsonElement(File(root, "src/test/resources/adversarial.json").readText()).jsonObject
        val qs = (adv["cases"] as JsonArray).mapNotNull { el ->
            if (el is JsonPrimitive) el.contentOrNull else el.jsonObject["q"]?.jsonPrimitive?.contentOrNull
        }
        val cannot = domains.flatMap { d -> d.intents }
            .filter { it.category == "مش عندي" || it.id.endsWith("_unknown") }.map { it.id }.toSet()
        var invented = 0
        for (q in qs) {
            val a = engine.respond(q, DialogueState())
            if (a.reply.kind.name == "ANSWER" && a.reply.intentId !in cannot) {
                invented++
                println("INVENTED  $q -> ${a.reply.intentId} : ${a.reply.text.replace("\n", " | ")}")
            }
        }
        println("ADVERSARIAL total=${qs.size} invented=$invented")
        if (cases.isNotEmpty()) println("REGRESSION cases=${cases.size} (labels: verbatim copies of corpus forms)")
    }
}
EOF

CP="/tmp/sanad-runner/kotlinx-serialization-core-jvm-1.7.3.jar:/tmp/sanad-runner/kotlinx-serialization-json-jvm-1.7.3.jar"
"$KT/kotlinc/bin/kotlinc" -Xplugin="$KT/kotlinc/lib/kotlinx-serialization-compiler-plugin.jar" \
  -cp "$CP" -d out src stubs runner 2>&1 | grep -v '^warning:' || true
java -cp "out:$CP:$KT/kotlinc/lib/kotlin-stdlib.jar" RunnerKt "${1:-all}"
