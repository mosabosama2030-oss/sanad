package io.shubham0204.smollmandroid.memory.harness

import io.shubham0204.smollmandroid.memory.*
import java.time.LocalDate

fun debug() {
    val day = LocalDate.of(2026, 12, 30)
    val f = Fx(day)
    println("live facts with البنزين: " + f.store.factsLive().filter { it.subject.contains("البنزين") }.map { it.key + " / " + it.subject })
    println("versions fuel: " + f.store.versions("work.fuel_per_shift").map { "${it.valueText} ${it.dateFrom}->${it.dateTo}" })
    println("all keys: " + f.store.factsAll().map { it.key })
    val r = f.say("البنزين بقى ٣٢٠")
    println("asked=" + r.asked + " contradiction=" + r.contradiction?.id)
    val q = f.mem.pendingQuestion(1)
    println("pendingQuestion=$q")
    val reply = f.mem.applyAnswer(1, "الجديد")
    println("applyAnswer=$reply")
    val view = f.mem.facts().fact("البنزين في الشيفت")
    println("view=$view")
    println("liveVersion=" + f.store.liveVersion("work.fuel_per_shift"))
    println("history=" + f.mem.facts().history("البنزين في الشيفت"))
}
