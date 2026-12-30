package io.shubham0204.smollmandroid.engine.math

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The maths brain is judged on the awkward cases as much as the easy ones, so the set below is
 * deliberately full of them. Every case states what the answer must contain.
 */
class MathBrainTest {

    private data class Case(val q: String, val expect: String)

    private val cases =
        listOf(
            // --- plain expressions
            Case("احسب 240*0.17", "40.8"),
            Case("2+3*4", "14"),
            Case("(2+3)*4", "20"),
            Case("10/4", "2.5"),
            Case("2^10", "1024"),
            Case("-5+3", "-2"),
            Case("100-30-20", "50"),
            Case("7*8+2", "58"),
            Case("1/3", "1/3"),
            Case("0.1+0.2", "3/10"),
            Case("(1+2)*(3+4)", "21"),
            Case("50/2/5", "5"),
            // --- Arabic operators and digits
            Case("احسب ٨ في ٣", "24"),
            Case("١٠٠ على ٤", "25"),
            Case("٥ زائد ٧", "12"),
            Case("٢٠ ناقص ٦", "14"),
            Case("٣ أس ٢", "9"),
            Case("احسب ١٢+٨", "20"),
            // --- percentages
            Case("١٠٪ من ٥٠٠", "50"),
            Case("10 في المية من 500", "50"),
            Case("٢٥٪ من ٨٠", "20"),
            Case("٤٥ من ١٢٠ كام في المية", "37.5"),
            Case("50 من 200 كام في المية", "25"),
            // --- word problems
            Case("معايا ١٢٠ جنيه وصرفت ٤٥ فاضل كام", "75"),
            Case("مشيت ٢٤٠ كم والبنزين بيعمل ١٢ كم للتر", "20"),
            Case("الشيفت ٨ ساعات وأنا مشيت ٦", "2"),
            Case("معايا 500 جنيه صرفت 125", "375"),
            // --- equations
            Case("2x+3=11", "x = 4"),
            Case("5x-10=0", "x = 2"),
            Case("x^2-5x+6=0", "x₁"),
            Case("x^2+1=0", "مفيش حلول حقيقية"),
            Case("3x=12", "x = 4"),
            // --- more expressions
            Case("12*12", "144"),
            Case("1000/8", "125"),
            Case("9-15", "-6"),
            Case("(10-2)/4", "2"),
            Case("3^3", "27"),
            Case("45+55", "100"),
            Case("6*7-12", "30"),
            Case("81/9", "9"),
            Case("2*3*4", "24"),
            Case("100-99", "1"),
            Case("17*3", "51"),
            Case("250*4", "1000"),
            // --- more percentages
            Case("٥٠٪ من ٢٠٠", "100"),
            Case("15% من 300", "45"),
            Case("٢٠ من ٥٠ كام في المية", "40"),
            // --- more word problems
            Case("معايا 300 وصرفت 120 فاضل كام", "180"),
            Case("مشيت 180 كم والبنزين 15 كم للتر", "12"),
            // --- more equations
            Case("4x+8=0", "x = -2"),
            Case("x^2-9=0", "x₁"),
            // --- more stats
            Case("متوسط 10 20 30", "20"),
            Case("مدى 1 100", "99"),
            // --- more units
            Case("5 كم بكام متر", "5000"),
            Case("1 لتر بكام مليلتر", "1000"),
            // --- statistics
            Case("متوسط 3 5 7", "5"),
            Case("وسيط 3 5 7 9", "6"),
            Case("شيوع 1 2 2 3", "2"),
            Case("مدى 3 9 5", "6"),
            Case("انحراف 2 4 4 4 5 5 7 9", "2"),
            // --- units
            Case("10 كم بكام متر", "10000"),
            Case("2 لتر بكام مليلتر", "2000"),
            Case("3 كجم بكام جرام", "3000"),
            Case("2 ساعة بكام دقيقة", "120"),
            // --- awkward: must not answer with a number
            Case("10/0", "صفر"),
            Case("(2+3", "قواس"),
            Case("2+", "رقم"),
            Case("2x+3=11 و 3x=9", "x = 4"),
        )

    @Test
    fun solvesTheProblemSet() {
        val failures = ArrayList<String>()
        var passed = 0
        for (c in cases) {
            val answer = MathBrain.solve(c.q)
            if (answer == null) {
                failures.add("NO_ANSWER  ${c.q}")
                continue
            }
            if (answer.text.contains(c.expect)) {
                passed++
            } else {
                failures.add("WRONG  ${c.q}  expected to contain '${c.expect}' got '${answer.text.replace("\n", " | ")}'")
            }
        }
        println("MATH total=${cases.size} passed=$passed failed=${failures.size}")
        failures.forEach { println(it) }
        assertTrue("failures: $failures", failures.isEmpty())
    }

    @Test
    fun divisionByZeroIsRefusedNotInvented() {
        val a = MathBrain.solve("10/0")
        assertNotNull(a)
        assertTrue(a!!.text.contains("صفر"))
    }

    @Test
    fun showsWorkingNotJustTheAnswer() {
        val a = MathBrain.solve("١٠٪ من ٥٠٠")!!
        assertTrue("should show the multiplication", a.text.contains("×"))
        val e = MathBrain.solve("2x+3=11")!!
        assertTrue("should show the step", e.text.contains("÷") || e.text.contains("x ="))
    }

    @Test
    fun arabicNumberWordsParse() {
        assertTrue(ArabicNumberWords.parse("مية وخمسين") == 150L)
        assertTrue(ArabicNumberWords.parse("تلات تلاف") == 3000L)
        assertTrue(ArabicNumberWords.parse("عشرين") == 20L)
    }

    @Test
    fun statisticsMatchTheDaughterApp() {
        val xs = listOf(1.0, 2.0, 3.0, 4.0)
        assertTrue(Stats.mean(xs) == 2.5)
        assertTrue(Stats.median(xs) == 2.5)
        assertTrue(Stats.range(xs) == 3.0)
        assertTrue(kotlin.math.abs(Stats.correlation(xs, listOf(2.0, 4.0, 6.0, 8.0)) - 1.0) < 1e-9)
    }
}
