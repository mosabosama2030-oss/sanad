# واجهة العقول في سند

العقد اللي بيشتغل عليه كل واحد فينا. لو حاجة هنا اتغيّرت، تتغيّر هنا الأول.

## 1. إزاي بيتسأل عقل

```kotlin
val engine = SanadEngine(context)                 // يقرا assets/corpus
val state  = DialogueState()                      // حالة المحادثة، واحدة لكل شات
val answer: Answer = engine.respond(text, state, now = LocalDateTime.now())
```

`respond` بترجع دايمًا `Answer`، ومابترميش استثناء ولا بترجع null.

```kotlin
data class Answer(
    val reply: Reply,
    val domain: String?,      // work | time | general | smalltalk | math | null
    val topic: String?,       // اسم ملف الموضوع اللي جاوب، أو null
    val trace: List<TraceStep> // كل خطوة: normalise, domain, topic, match, slots, compose, governor
)
```

## 2. شكل الرد

```kotlin
data class Reply(
    val text: String,            // النص اللي بيتعرض
    val intentId: String?,       // null في الرد العام
    val kind: ReplyKind,         // ANSWER | CLARIFY | FALLBACK | ASK_SLOT
    val score: Double,           // ثقة المطابقة 0..1
    val stage: String,           // exact | filler | contains | context | keyword | fuzzy | math | route
    val followups: List<String>  // اقتراحات أسئلة تالية
)
```

`kind` هو اللي بيتحكم في العرض: `ASK_SLOT` و`CLARIFY` أسئلة، مش إجابات. أي واجهة بتعرض رد لازم تفرّق بينهم، لأن الحاكم بيرجّع `CLARIFY` لما يمنع إجابة.

## 3. حالة المحادثة

```kotlin
data class DialogueState(
    var lastIntentId: String?,
    var lastTopic: String?,
    var pendingSlot: String?,
    val slots: MutableMap<String, SlotValue>,   // SlotValue(value: Any, source: input|state|computed)
    var lastReplyText: String?,
    val lastRender: MutableMap<String, String>
)
```

- `pendingSlot` هو اللي بيخلي «وكمان؟» و«امتى؟» يشتغلوا.
- `slots` بتحتفظ بمصدر كل قيمة، والحاكم بيرفض أي إجابة فيها slot مصدره مش معروف.
- الحالة بتتحفظ لكل شات في طبقة الذاكرة، مش جوه المحرك.

## 4. مكان المكتبة وشكلها

```
app/src/main/assets/corpus/<domain>/<topic>.json
```

- الدومين = مجلد: `work`, `time`, `general`, `smalltalk`.
- الموضوع = ملف: `shifts.json`, `money.json`, `greetings.json` ...
- كل ملف: `{ "brain": "<domain>", "version": 1, "intents": [...] }`.
- كل intent: `id, brain, category, forms[{text,dialect}], keywords{word:weight}, not_forms[], slots[{name,type,ask}], replies[], followups[], priority, compute`.

قواعد إلزامية:
- `id` فريد على مستوى كل العقول.
- صيغتين على الأقل لكل intent.
- رد واحد على الأقل.
- مفيش صيغة مشتركة بين intent-ين (`CorpusLoader.duplicateForms` بيفشل البناء لو حصل).
- الموضوع اللي أقل من `MIN_TOPIC_INTENTS = 6` ماينفعش يجاوب لوحده؛ دومينه بيجاوب بدل منه.

## 5. الحاكم

`verifyAndGovern` بتشتغل بعد التركيب وقبل ما الرد يخرج. بتقدر تعمل تلاتة حاجات بس: تسمح، أو تمنع، أو تنزّل الرد لسؤال توضيحي.

بتمنع لما:
- الـintent مش موجود في المكتبة.
- placeholder في القالب من غير قيمة.
- slot من غير مصدر (input / state / computed).
- رقم في الرد مش موجود في كلام المستخدم ولا في الحالة ولا محسوب بقاعدة.

الرياضيات بتعدي باسمها (`math_brain`) لأن أرقامها محسوبة، مش متذكّرة.

## 6. عقل الرياضيات

```kotlin
val m: MathAnswer? = MathBrain.solve(text)   // null يعني مش مسألة رياضيات
// MathAnswer(text: String /* بالخطوات */, kind: String /* expression|percent_of|what_percent|equation|stats|units|word_problem|error|ask */)
```

بيتسأل قبل الراوتر. لو رجّع `null`، السؤال بيكمل للمكتبة عادي.

## 7. عقد الحقائق (مع وكيل الذاكرة)

```kotlin
interface FactSource {
    fun fact(subject: String): Fact?          // مايرجّعش قيمة superseded أبدًا
    fun history(subject: String): List<Fact>  // كل النسخ بتاريخ القول وبتاريخ الاستبدال
    fun assumption(subject: String): String?  // السؤال اللي يتسأل بدل ما نأكّد
}
data class Fact(
    val subject: String, val value: String, val unit: String,
    val kind: String,          // stated | derived | assumption
    val dateVerified: String,  // ISO
    val reviewDays: Int,
    val isStale: Boolean,
    val isSuperseded: Boolean
)
```

- القيمة القديمة ماتظهرش في إجابة إلا لو السؤال نفسه عن «كان كام قبل كده».
- الافتراض بيتسأل، مايتأكّدش.
- القيمة المتأخرة بتتصدّر بتاريخها.

## 8. سجل الأسئلة اللي فشلت

`MissLog` بيكتب سطر JSON لكل سؤال مش لاقي رد: `q, norm, score, kind, domain, topic, best_intent, at`. ده اللي حلقة التعلّم بتقراه، ووكيل الذاكرة بيبني عليه الاقتراحات.

## 9. اللي ممنوع يتغيّر من غير قرار

- ترتيب المراحل، وحدود المطابقة (`ANSWER_MIN 0.75`, `CLARIFY_MIN 0.55`, `MARGIN 0.08`, `BRAIN_MARGIN 0.05`).
- قاعدة الحاكم.
- `MIN_TOPIC_INTENTS`.
- إن الرياضيات بتتسأل قبل الراوتر.

أي تغيير في دول بيتم بكود مقصود واختبار بيغطيه، مش من جوه حلقة التعلّم.
