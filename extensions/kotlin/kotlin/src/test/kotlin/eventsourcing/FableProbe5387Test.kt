package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.eventsourcing.eventstore.TagResolver
import org.axonframework.messaging.core.MessageType
import org.axonframework.messaging.eventhandling.GenericEventMessage
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FableProbe5387Test {

    @JvmInline value class Pid(val v: String)                       // no own toString
    @JvmInline value class Oid(val v: String) { override fun toString() = v }
    @JvmInline value class Ids(val l: List<String>)                 // wraps a List, not Iterable

    data class Plain(@get:EventTag val URL: String, @get:EventTag val Name: String)
    data class Caps(@get:EventTag val URL: Oid, @get:EventTag val Name: Oid, @get:EventTag val plainURL: String)
    class Backtick(@get:EventTag val `course-id`: Oid)
    class BacktickFun { @EventTag fun `course-id`(): Oid = Oid("x") }
    class Internal(@get:EventTag internal val courseId: Oid)
    class TrPlain(@get:EventTag val id: String)
    class TrVc(@get:EventTag val id: Oid, @get:EventTag val isbn: String)
    class NoToString(@field:EventTag val id: Pid)
    class ListWrap(@field:EventTag(key = "id") val ids: Ids)
    class Std(@field:EventTag val d: Duration, @field:EventTag val n: UInt)
    class FailingPlain { @get:EventTag val a: String get() = error("boom") }
    class FailingMixed(@field:EventTag val id: Oid) { @get:EventTag val a: String get() = error("boom") }
    interface HasId { @get:EventTag val id: Oid }
    class Delegated(h: HasId) : HasId by h
    class Impl(override val id: Oid) : HasId
    open class Parent(@field:EventTag private val secret: Oid)
    class Child(s: Oid, @get:EventTag val other: Oid) : Parent(s)
    class Generic<T : Any>(@get:EventTag val id: T)
    @OptIn(ExperimentalStdlibApi::class)
    class Exposed(@get:JvmExposeBoxed @get:EventTag val id: Oid)
    class Renamed(@get:JvmName("courseKey") @get:EventTag val courseId: Oid)
    @JvmInline value class VcPayload(@get:EventTag val id: Oid)
    enum class TaggedEntry { @EventTag ENTRY }
    class Bench(@field:EventTag(key = "course") val c: Oid, @field:EventTag val s: String)
    class BenchPlain(@field:EventTag(key = "course") val c: String, @field:EventTag val s: String)

    private val core = AnnotationBasedTagResolver()
    private val kotlin: TagResolver = AnnotationBasedKotlinTagResolver()

    private fun ev(p: Any) = GenericEventMessage(MessageType(p.javaClass), p)
    private fun show(r: TagResolver, p: Any): String = try {
        r.resolve(ev(p)).map { "${it.key()}=${it.value()}" }.sorted().toString()
    } catch (e: Throwable) {
        "THROWS ${e.javaClass.simpleName}: ${e.message?.take(110)}"
    }
    private fun row(name: String, p: Any) = println("FPROBE| $name | core: ${show(core, p)} | kotlin: ${show(kotlin, p)}")

    @Test
    fun table() {
        row("capitalised getters, String", Plain("u", "n"))
        row("capitalised getters, value class", Caps(Oid("u"), Oid("n"), "p"))
        row("backticked property course-id", Backtick(Oid("x")))
        row("backticked function course-id", BacktickFun())
        row("internal value class property", Internal(Oid("x")))
        row("value class without toString", NoToString(Pid("x")))
        row("value class wrapping List", ListWrap(Ids(listOf("a", "b"))))
        row("Duration and UInt", Std(2.seconds, 4000000000u))
        row("failing getter, no value class", FailingPlain())
        row("failing getter, with value class", FailingMixed(Oid("x")))
        row("interface delegation by", Delegated(Impl(Oid("x"))))
        row("private field in Kotlin parent", Child(Oid("s"), Oid("o")))
        row("generic T holding value class", Generic(Oid("x")))
        row("enum entry", TaggedEntry.ENTRY)
        row("@JvmExposeBoxed getter", Exposed(Oid("x")))
        row("@get:JvmName getter", Renamed(Oid("x")))
        row("value class as payload", VcPayload(Oid("x")))
        val old = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            row("Turkish locale, String id", TrPlain("x"))
            row("Turkish locale, value class id + String isbn", TrVc(Oid("x"), "y"))
        } finally {
            Locale.setDefault(old)
        }
    }

    @Test
    fun concurrentFirstUse() {
        val r: TagResolver = AnnotationBasedKotlinTagResolver()
        val pool = Executors.newFixedThreadPool(16)
        try {
            val results = pool.invokeAll((1..64).map { Callable { show(r, Caps(Oid("u"), Oid("n"), "p")) } }).map { it.get() }.toSet()
            println("FPROBE| 64 concurrent first resolves, distinct results: $results")
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun cost() {
        fun time(r: TagResolver, p: Any): Long {
            val e = ev(p)
            repeat(300_000) { r.resolve(e) }
            val t = System.nanoTime()
            repeat(1_000_000) { r.resolve(e) }
            return (System.nanoTime() - t) / 1_000_000
        }
        val t0 = System.nanoTime(); kotlin.resolve(ev(Bench(Oid("a"), "b"))); val first = (System.nanoTime() - t0) / 1_000_000
        val c0 = System.nanoTime(); core.resolve(ev(Bench(Oid("a"), "b"))); val cfirst = (System.nanoTime() - c0) / 1_000_000
        println("FPROBE| first resolve of a new payload type: core ${cfirst} ms, kotlin ${first} ms")
        println("FPROBE| ns per resolve (1M, 2 tags), value class payload: core ${time(core, Bench(Oid("a"), "b"))}, kotlin ${time(kotlin, Bench(Oid("a"), "b"))}")
        println("FPROBE| ns per resolve (1M, 2 tags), no value class: core ${time(core, BenchPlain("a", "b"))}, kotlin ${time(kotlin, BenchPlain("a", "b"))}")
    }
}
