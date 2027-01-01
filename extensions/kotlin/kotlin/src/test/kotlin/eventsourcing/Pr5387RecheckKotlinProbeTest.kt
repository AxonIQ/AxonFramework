package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage
import org.junit.jupiter.api.Test
import java.lang.ref.WeakReference
import java.util.UUID

/**
 * Probes for the recheck of PR 5387: Kotlin resolver at b87991de24 against 88e376f211. Prints "PROBE ..." lines to
 * diff between the sides. The same file runs unchanged on both.
 */
@JvmInline
value class P5387Id(val uuid: UUID) {
    override fun toString() = "id_$uuid"
}

@JvmInline
value class P5387Seat(val number: Int) {
    override fun toString() = "seat_$number"
}

class P5387Mangled(@get:EventTag val courseId: P5387Id)
class P5387Field(@field:EventTag val courseId: P5387Id)
class P5387NullablePrimitive(@get:EventTag val seat: P5387Seat?, @field:EventTag val other: P5387Seat?)
class P5387Delegated(seat: P5387Seat) {
    @get:EventTag
    val reserved: P5387Seat by lazy { seat }
}
class P5387Internal(@get:EventTag internal val courseId: P5387Id)
class P5387Function(private val id: P5387Id) {
    @EventTag
    fun course(): P5387Id = id
}
class P5387StaticCompanion {
    companion object {
        @get:EventTag
        @JvmStatic
        val fixed = P5387Seat(3)
    }
}
@OptIn(ExperimentalStdlibApi::class)
class P5387Exposed(@get:EventTag @get:JvmExposeBoxed val courseId: P5387Id)
class P5387Plain(@get:EventTag val name: String, @get:EventTag val count: Int)

/** The instance getter getSize()I collides with the JvmName of a companion property of a value class type. */
class P5387Waitlist(@get:EventTag val size: Int) {
    companion object {
        @get:JvmName("getSize")
        val limit = P5387Seat(10)
    }
}

class P5387Boxless(@field:EventTag val value: org.axonframework.extension.kotlin.common.fixture.WithoutBoxMethod)

/** Loaded again by a throwaway class loader in the unloading probe. */
class P5387Unload {
    @get:EventTag
    val courseId: P5387Id = P5387Id(UUID(0, 1))
}

class Pr5387RecheckKotlinProbeTest {

    private val id = P5387Id(UUID(0, 7))

    @Test
    fun `stored tags`() {
        val payloads = sortedMapOf<String, Any>(
            "mangled getter" to P5387Mangled(id),
            "field" to P5387Field(id),
            "nullable value class over primitive" to P5387NullablePrimitive(P5387Seat(1), P5387Seat(2)),
            "delegated" to P5387Delegated(P5387Seat(4)),
            "internal" to P5387Internal(id),
            "function" to P5387Function(id),
            "companion JvmStatic getter" to P5387StaticCompanion(),
            "JvmExposeBoxed" to P5387Exposed(id),
            "plain" to P5387Plain("n", 5),
            "instance getter named like a companion getter" to P5387Waitlist(5),
        )
        listOf("kotlin" to AnnotationBasedKotlinTagResolver(), "core" to AnnotationBasedTagResolver()).forEach { (name, resolver) ->
            payloads.forEach { (case, payload) ->
                val result = runCatching { resolver.resolve(asEventMessage(payload)); resolver.resolve(asEventMessage(payload)) }
                println("PROBE tags $name / $case -> " + result.fold(
                    { tags -> tags.map { "${it.key}=${it.value}" }.sorted() },
                    { "${it.javaClass.simpleName}: ${it.message}" }))
            }
        }
    }

    @Test
    fun `value class without box method`() {
        val resolver = AnnotationBasedKotlinTagResolver()
        repeat(2) { i ->
            val payload = P5387Boxless(org.axonframework.extension.kotlin.common.fixture.WithoutBoxMethod())
            val result = runCatching { resolver.resolve(asEventMessage(payload)) }
            println("PROBE boxless event ${i + 1} -> " + result.fold({ "tags $it" }, { "${it.javaClass.simpleName}: ${it.message}" }))
        }
    }

    @Test
    fun `payload class of a throwaway loader unloads with the kotlin resolver`() {
        val resolver = AnnotationBasedKotlinTagResolver()
        val loader = loadAndResolve(resolver)
        println("PROBE unload kotlin payload + value class in throwaway loader, resolver in use -> unloaded=${cleared(loader)}")
    }

    private fun loadAndResolve(resolver: AnnotationBasedTagResolver): WeakReference<ClassLoader> {
        val loader = ChildFirst(P5387Unload::class.java.name, P5387Id::class.java.name)
        val type = loader.loadClass(P5387Unload::class.java.name)
        check(type.classLoader === loader)
        val tags = resolver.resolve(asEventMessage(type.getConstructor().newInstance()))
        println("PROBE unload tags -> " + tags.map { "${it.key}=${it.value}" })
        return WeakReference(loader)
    }

    @Test
    fun `short lived kotlin resolvers are collected`() {
        val references = (1..1000).map {
            val resolver = AnnotationBasedKotlinTagResolver()
            resolver.resolve(asEventMessage(P5387Mangled(id)))
            WeakReference(resolver)
        }
        cleared(references.last())
        println("PROBE many kotlin resolvers: 1000 created, dropped -> still reachable: ${references.count { it.get() != null }}")
    }

    private fun cleared(reference: WeakReference<*>): Boolean {
        repeat(50) {
            if (reference.get() == null) return true
            System.gc()
            List(64) { ByteArray(1024 * 1024) }
            Thread.sleep(20)
        }
        return reference.get() == null
    }

    private class ChildFirst(vararg names: String) : ClassLoader(Pr5387RecheckKotlinProbeTest::class.java.classLoader) {
        private val names = names.toSet()
        override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(getClassLoadingLock(name)) {
            if (name !in names) return super.loadClass(name, resolve)
            findLoadedClass(name) ?: parent.getResourceAsStream(name.replace('.', '/') + ".class")!!
                .use { it.readAllBytes() }.let { defineClass(name, it, 0, it.size) }
        }
    }
}
