package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.messaging.core.MessageType
import org.axonframework.messaging.eventhandling.GenericEventMessage
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Review probe for PR 5387: prints what the core resolver (unchanged by the PR, so the same as on main) and the Kotlin
 * resolver of the branch under test give for tags on companion object members and for a value class without toString.
 */
class ReviewProbe5387Test {

    @JvmInline
    value class PlainId(val uuid: UUID)

    class FieldNoAnn { companion object { @field:EventTag val tag = "c1" } }
    class GetterNoStatic { companion object { @get:EventTag val tag = "c2" } }
    class GetterJvmStatic { companion object { @JvmStatic @get:EventTag val tag = "c3" } }
    class JvmFieldProp { companion object { @JvmField @field:EventTag val tag = "c4" } }
    class ConstVal { companion object { @field:EventTag const val TAG = "c5" } }
    class FunNoStatic { companion object { @EventTag fun tag() = "c6" } }
    class FunJvmStatic { companion object { @JvmStatic @EventTag fun tag() = "c7" } }

    class FieldNoAnnVc(@field:EventTag val id: PlainId) { companion object { @field:EventTag val tag = "c1" } }
    class GetterNoStaticVc(@field:EventTag val id: PlainId) { companion object { @get:EventTag val tag = "c2" } }
    class GetterJvmStaticVc(@field:EventTag val id: PlainId) { companion object { @JvmStatic @get:EventTag val tag = "c3" } }
    class JvmFieldPropVc(@field:EventTag val id: PlainId) { companion object { @JvmField @field:EventTag val tag = "c4" } }
    class ConstValVc(@field:EventTag val id: PlainId) { companion object { @field:EventTag const val TAG = "c5" } }
    class FunNoStaticVc(@field:EventTag val id: PlainId) { companion object { @EventTag fun tag() = "c6" } }
    class FunJvmStaticVc(@field:EventTag val id: PlainId) { companion object { @JvmStatic @EventTag fun tag() = "c7" } }

    enum class TaggedEntry { @EventTag ENTRY }

    data class Enrolled(@field:EventTag(key = "course") val courseId: PlainId)

    class DashedNames(private val id: PlainId) {
        @get:EventTag val `course-id`: PlainId get() = id
        @EventTag fun `main-course`(): PlainId = id
    }

    data class DataId(val uuid: UUID)
    data class EnrolledByDataClass(@field:EventTag(key = "course") val courseId: DataId)

    private val core = AnnotationBasedTagResolver()
    private val kotlin = AnnotationBasedKotlinTagResolver()

    private fun show(resolver: Any, payload: Any): String = try {
        val event = GenericEventMessage(MessageType(payload.javaClass), payload)
        val tags = if (resolver === core) core.resolve(event) else kotlin.resolve(event)
        tags.map { "${it.key()}=${it.value()}" }.sorted().toString()
    } catch (e: Exception) {
        "THROWS ${e.javaClass.simpleName}"
    }

    @Test
    fun table() {
        val id = PlainId(UUID.fromString("00000000-0000-0000-0000-000000000001"))
        val rows = listOf(
            "companion val, @field:EventTag" to listOf(FieldNoAnn(), FieldNoAnnVc(id)),
            "companion val, @get:EventTag (no @JvmStatic)" to listOf(GetterNoStatic(), GetterNoStaticVc(id)),
            "companion val, @JvmStatic @get:EventTag" to listOf(GetterJvmStatic(), GetterJvmStaticVc(id)),
            "companion @JvmField val" to listOf(JvmFieldProp(), JvmFieldPropVc(id)),
            "companion const val" to listOf(ConstVal(), ConstValVc(id)),
            "companion fun (no @JvmStatic)" to listOf(FunNoStatic(), FunNoStaticVc(id)),
            "companion @JvmStatic fun" to listOf(FunJvmStatic(), FunJvmStaticVc(id)),
        )
        println("PROBE| case | payload | core (= main) | Kotlin resolver on this branch")
        for ((name, payloads) in rows) {
            for (p in payloads) {
                val kind = if (p.javaClass.simpleName.endsWith("Vc")) "with value class property" else "alone"
                println("PROBE| $name | $kind | ${show(core, p)} | ${show(kotlin, p)}")
            }
        }
        println("PROBE| enum entry tagged | alone | ${show(core, TaggedEntry.ENTRY)} | ${show(kotlin, TaggedEntry.ENTRY)}")
        println("PROBE| value class without toString | Enrolled | ${show(core, Enrolled(id))} | ${show(kotlin, Enrolled(id))}")
        println("PROBE| backticked names with a dash | DashedNames | ${show(core, DashedNames(id))} | ${show(kotlin, DashedNames(id))}")
        val dataId = DataId(id.uuid)
        println("PROBE| data class id (not a value class) | EnrolledByDataClass | ${show(core, EnrolledByDataClass(dataId))} | ${show(kotlin, EnrolledByDataClass(dataId))}")
        println("PROBE| id.toString() = $id ; id.uuid.toString() = ${id.uuid}")
    }
}
