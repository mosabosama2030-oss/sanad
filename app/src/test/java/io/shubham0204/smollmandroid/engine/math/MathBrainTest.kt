package io.shubham0204.smollmandroid.engine.math

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The maths brain is judged on the awkward cases as much as the easy ones.
 *
 * One test per case, deliberately. A single loop reports "the set failed" and nothing else,
 * which is useless in CI where the log does not carry the assertion message; a case with its
 * own method reports its own name, so the failing case is the thing the run tells you.
 */
class MathBrainTest {

    private fun check(q: String, expect: String) {
        val answer = MathBrain.solve(q)
        assertNotNull("no answer for «$q»", answer)
        assertTrue("«$q» should contain «$expect», got «${answer!!.text.replace("\n", " | ")}»", answer.text.contains(expect))
    }

    @Test
    fun case00() {
        check("احسب 240*0.17", "40.8")
    }

    @Test
    fun case01() {
        check("2+3*4", "14")
    }

    @Test
    fun case02() {
        check("(2+3)*4", "20")
    }

    @Test
    fun case03() {
        check("10/4", "2.5")
    }

    @Test
    fun case04() {
        check("2^10", "1024")
    }

    @Test
    fun case05() {
        check("-5+3", "-2")
    }

    @Test
    fun case06() {
        check("100-30-20", "50")
    }

    @Test
    fun case07() {
        check("7*8+2", "58")
    }

    @Test
    fun case08() {
        check("1/3", "1/3")
    }

    @Test
    fun case09() {
        check("0.1+0.2", "3/10")
    }

    @Test
    fun case10() {
        check("(1+2)*(3+4)", "21")
    }

    @Test
    fun case11() {
        check("50/2/5", "5")
    }

    @Test
    fun case12() {
        check("احسب ٨ في ٣", "24")
    }

    @Test
    fun case13() {
        check("١٠٠ على ٤", "25")
    }

    @Test
    fun case14() {
        check("٥ زائد ٧", "12")
    }

    @Test
    fun case15() {
        check("٢٠ ناقص ٦", "14")
    }

    @Test
    fun case16() {
        check("٣ أس ٢", "9")
    }

    @Test
    fun case17() {
        check("احسب ١٢+٨", "20")
    }

    @Test
    fun case18() {
        check("١٠٪ من ٥٠٠", "50")
    }

    @Test
    fun case19() {
        check("10 في المية من 500", "50")
    }

    @Test
    fun case20() {
        check("٢٥٪ من ٨٠", "20")
    }

    @Test
    fun case21() {
        check("٤٥ من ١٢٠ كام في المية", "37.5")
    }

    @Test
    fun case22() {
        check("50 من 200 كام في المية", "25")
    }

    @Test
    fun case23() {
        check("معايا ١٢٠ جنيه وصرفت ٤٥ فاضل كام", "75")
    }

    @Test
    fun case24() {
        check("مشيت ٢٤٠ كم والبنزين بيعمل ١٢ كم للتر", "20")
    }

    @Test
    fun case25() {
        check("الشيفت ٨ ساعات وأنا مشيت ٦", "2")
    }

    @Test
    fun case26() {
        check("معايا 500 جنيه صرفت 125", "375")
    }

    @Test
    fun case27() {
        check("2x+3=11", "x = 4")
    }

    @Test
    fun case28() {
        check("5x-10=0", "x = 2")
    }

    @Test
    fun case29() {
        check("x^2-5x+6=0", "x₁")
    }

    @Test
    fun case30() {
        check("x^2+1=0", "مفيش حلول حقيقية")
    }

    @Test
    fun case31() {
        check("3x=12", "x = 4")
    }

    @Test
    fun case32() {
        check("12*12", "144")
    }

    @Test
    fun case33() {
        check("1000/8", "125")
    }

    @Test
    fun case34() {
        check("9-15", "-6")
    }

    @Test
    fun case35() {
        check("(10-2)/4", "2")
    }

    @Test
    fun case36() {
        check("3^3", "27")
    }

    @Test
    fun case37() {
        check("45+55", "100")
    }

    @Test
    fun case38() {
        check("6*7-12", "30")
    }

    @Test
    fun case39() {
        check("81/9", "9")
    }

    @Test
    fun case40() {
        check("2*3*4", "24")
    }

    @Test
    fun case41() {
        check("100-99", "1")
    }

    @Test
    fun case42() {
        check("17*3", "51")
    }

    @Test
    fun case43() {
        check("250*4", "1000")
    }

    @Test
    fun case44() {
        check("٥٠٪ من ٢٠٠", "100")
    }

    @Test
    fun case45() {
        check("15% من 300", "45")
    }

    @Test
    fun case46() {
        check("٢٠ من ٥٠ كام في المية", "40")
    }

    @Test
    fun case47() {
        check("معايا 300 وصرفت 120 فاضل كام", "180")
    }

    @Test
    fun case48() {
        check("مشيت 180 كم والبنزين 15 كم للتر", "12")
    }

    @Test
    fun case49() {
        check("4x+8=0", "x = -2")
    }

    @Test
    fun case50() {
        check("x^2-9=0", "x₁")
    }

    @Test
    fun case51() {
        check("متوسط 10 20 30", "20")
    }

    @Test
    fun case52() {
        check("مدى 1 100", "99")
    }

    @Test
    fun case53() {
        check("5 كم بكام متر", "5000")
    }

    @Test
    fun case54() {
        check("1 لتر بكام مليلتر", "1000")
    }

    @Test
    fun case55() {
        check("متوسط 3 5 7", "5")
    }

    @Test
    fun case56() {
        check("وسيط 3 5 7 9", "6")
    }

    @Test
    fun case57() {
        check("شيوع 1 2 2 3", "2")
    }

    @Test
    fun case58() {
        check("مدى 3 9 5", "6")
    }

    @Test
    fun case59() {
        check("انحراف 2 4 4 4 5 5 7 9", "2")
    }

    @Test
    fun case60() {
        check("10 كم بكام متر", "10000")
    }

    @Test
    fun case61() {
        check("2 لتر بكام مليلتر", "2000")
    }

    @Test
    fun case62() {
        check("3 كجم بكام جرام", "3000")
    }

    @Test
    fun case63() {
        check("2 ساعة بكام دقيقة", "120")
    }

    @Test
    fun case64() {
        check("10/0", "صفر")
    }

    @Test
    fun case65() {
        check("(2+3", "قواس")
    }

    @Test
    fun case66() {
        check("2+", "رقم")
    }

    @Test
    fun case67() {
        check("2x+3=11 و 3x=9", "x = 4")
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
