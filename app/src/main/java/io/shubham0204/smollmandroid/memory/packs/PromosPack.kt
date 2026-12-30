package io.shubham0204.smollmandroid.memory.packs

import io.shubham0204.smollmandroid.memory.Bonus
import io.shubham0204.smollmandroid.memory.MemoryAnswer
import io.shubham0204.smollmandroid.memory.Promos
import io.shubham0204.smollmandroid.memory.Text

/** «العروض» — where he stands on each promo, what he gains, and what is about to go. */
class PromosPack : Pack {

    override val name: String = "promos"

    private val WORDS = listOf("العروض", "عروض", "البونص", "بونص", "العرض", "انا فين", "أنا فين", "فاضل كام", "باقي كام")

    override fun answer(question: String, ctx: Pack.Context): MemoryAnswer? {
        val q = Text.normalise(question)
        if (WORDS.none { q.contains(it) }) return null
        val all = ctx.store.bonuses()
        if (all.isEmpty()) return null
        val wanted = all.filter { b -> q.contains(Text.normalise(b.platform)) }
        val chosen = if (wanted.isNotEmpty()) wanted else all
        val sb = StringBuilder()
        for (b in chosen) sb.append("• ").append(Promos.line(b, ctx.today)).append('\n')
        return MemoryAnswer(sb.toString().trimEnd(), name)
    }
}
