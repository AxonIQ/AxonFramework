package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.common.configuration.AxonConfiguration
import org.axonframework.eventsourcing.annotation.EventSourcedEntity
import org.axonframework.eventsourcing.annotation.EventSourcingHandler
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.eventsourcing.eventstore.EventStore
import org.axonframework.eventsourcing.eventstore.SourcingCondition
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine
import org.axonframework.extension.kotlin.eventsourcing.EventSourcedEntityModuleExt.autodetected
import org.axonframework.extension.kotlin.eventsourcing.fixture.JavaDwellingId
import org.axonframework.messaging.commandhandling.annotation.CommandHandler
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule
import org.axonframework.messaging.commandhandling.gateway.CommandGateway
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils.aUnitOfWork
import org.axonframework.messaging.eventhandling.gateway.EventAppender
import org.axonframework.messaging.eventstreaming.EventCriteria
import org.axonframework.messaging.eventstreaming.Tag
import org.axonframework.modelling.annotation.InjectEntity
import org.axonframework.modelling.annotation.TargetEntityId
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * Review probe for PR 5387, "raw on both sides": the core tag resolver stays, and entity criteria unbox a value class
 * id (local probe change in AnnotationBasedEventCriteriaResolver, toggled by -Dprobe5387.unwrap). Phase 1 is today's
 * lookup (id.toString()), phase 2 restarts on the same store with the unboxed lookup. Prints RAW| lines.
 */
internal class RawBothSidesProbe5387Test {

    @Test
    fun a_defaultToString_idTypeValueClass_idProperty() = run(
        "A default toString, idType DwellingId, idProperty", { autodetected<DwellingId, Dwelling>() }, { DwellingHandler() },
        { BuildDwelling(DwellingId(it)) }, { listOf(it, DwellingId(it).toString()) }
    )

    @Test
    fun b_defaultToString_idTypeString_stringCommand() = run(
        "B default toString, idType String, String command", { autodetected<String, Dwelling>() }, { DwellingHandler() },
        { BuildDwellingByString(it) }, { listOf(it, DwellingId(it).toString()) }
    )

    @Test
    fun c_targetEntityId_idTypeString() = run(
        "C @get:TargetEntityId DwellingId, idType String", { autodetected<String, Dwelling>() }, { TargetDwellingHandler() },
        { BuildDwellingByTarget(DwellingId(it)) }, { listOf(it, DwellingId(it).toString()) }
    )

    @Test
    fun d_targetEntityId_idTypeValueClass() = run(
        "D @get:TargetEntityId DwellingId, idType DwellingId", { autodetected<DwellingId, Dwelling>() }, { TargetDwellingHandler() },
        { BuildDwellingByTarget(DwellingId(it)) }, { listOf(it, DwellingId(it).toString()) }
    )

    @Test
    fun e_javaRecordId() = run(
        "E Java record id, idType JavaDwellingId", { autodetected<JavaDwellingId, JavaDwelling>() }, { JavaDwellingHandler() },
        { BuildJavaDwelling(JavaDwellingId(it)) }, { listOf(it, JavaDwellingId(it).toString()) }
    )

    @Test
    fun f_prefixedToString_stringEventTag() = run(
        "F toString=dwelling-raw, String event tag = id.toString()", { autodetected<PrefixedDwellingId, PrefixedDwelling>() },
        { PrefixedDwellingHandler() }, { BuildPrefixedDwelling(PrefixedDwellingId(it)) },
        { listOf(it, PrefixedDwellingId(it).toString()) }
    )

    @Test
    fun g_rawToString_idTypeValueClass() = run(
        "G toString=raw, idType RawDwellingId (control)", { autodetected<RawDwellingId, RawDwelling>() }, { RawDwellingHandler() },
        { BuildRawDwelling(RawDwellingId(it)) }, { listOf(it) }
    )

    private fun run(
        label: String,
        entity: () -> EventSourcedEntityModule<*, *>,
        handler: () -> Any,
        command: (String) -> Any,
        tagValues: (String) -> List<String>,
    ) {
        val engine = InMemoryEventStorageEngine()
        try {
            for ((phase, unwrap) in listOf("before toString lookup" to false, "after unboxed lookup" to true)) {
                System.setProperty("probe5387.unwrap", unwrap.toString())
                val configuration = EventSourcingConfigurer.create()
                    .registerEventStorageEngine { engine }
                    .registerEntity(entity())
                    .registerCommandHandlingModule(
                        CommandHandlingModule.named("dwelling").commandHandlers()
                            .autodetectedCommandHandlingComponent { handler() }
                    )
                    .start()
                try {
                    val gateway = configuration.getComponent(CommandGateway::class.java)
                    val sends = if (unwrap) listOf("abc", "abc", "xyz", "xyz") else listOf("abc", "abc")
                    for (raw in sends) {
                        val result = try {
                            gateway.send(command(raw)).resultMessage.orTimeout(10, TimeUnit.SECONDS).join()
                            "ACCEPTED"
                        } catch (e: Exception) {
                            "REJECTED (${(e.cause ?: e).javaClass.simpleName}: ${(e.cause ?: e).message})"
                        }
                        println("RAW| $label | $phase | build($raw) | $result")
                    }
                    for (raw in sends.distinct()) {
                        val counts = tagValues(raw).distinct().joinToString { "dwelling=$it: ${count(configuration, it)}" }
                        println("RAW| $label | $phase | stored events by tag | $counts")
                    }
                } finally {
                    configuration.shutdown()
                }
            }
        } finally {
            System.clearProperty("probe5387.unwrap")
        }
    }

    private fun count(configuration: AxonConfiguration, value: String): Int =
        aUnitOfWork().executeWithResult<List<String>> { context ->
            configuration.getComponent(EventStore::class.java).transaction(context)
                .source(SourcingCondition.conditionFor(EventCriteria.havingTags(Tag.of("dwelling", value))))
                .reduce(emptyList<String>()) { ids, entry -> ids.orEmpty() + entry.message().identifier() }
                .thenApply { it.orEmpty() }
        }.orTimeout(10, TimeUnit.SECONDS).join().size
}

data class BuildDwellingByTarget(@get:TargetEntityId val dwellingId: DwellingId)

class TargetDwellingHandler {
    @CommandHandler
    fun handle(command: BuildDwellingByTarget, @InjectEntity state: Dwelling?, appender: EventAppender) {
        check(state?.built != true) { "already built" }
        appender.append(DwellingBuilt(command.dwellingId))
    }
}

data class JavaDwellingBuilt(@field:EventTag(key = "dwelling") val dwellingId: JavaDwellingId)
data class BuildJavaDwelling(val dwellingId: JavaDwellingId)

@EventSourcedEntity(tagKey = "dwelling")
class JavaDwelling @EntityCreator constructor() {
    var built = false

    @EventSourcingHandler
    fun on(event: JavaDwellingBuilt) {
        built = true
    }
}

class JavaDwellingHandler {
    @CommandHandler
    fun handle(command: BuildJavaDwelling, @InjectEntity(idProperty = "dwellingId") state: JavaDwelling?, appender: EventAppender) {
        check(state?.built != true) { "already built" }
        appender.append(JavaDwellingBuilt(command.dwellingId))
    }
}

@JvmInline
value class PrefixedDwellingId(val raw: String) {
    override fun toString() = "dwelling-$raw"
}

data class PrefixedDwellingBuilt(@field:EventTag(key = "dwelling") val dwellingTag: String)
data class BuildPrefixedDwelling(val dwellingId: PrefixedDwellingId)

@EventSourcedEntity(tagKey = "dwelling")
class PrefixedDwelling @EntityCreator constructor() {
    var built = false

    @EventSourcingHandler
    fun on(event: PrefixedDwellingBuilt) {
        built = true
    }
}

class PrefixedDwellingHandler {
    @CommandHandler
    fun handle(command: BuildPrefixedDwelling, @InjectEntity(idProperty = "dwellingId") state: PrefixedDwelling?, appender: EventAppender) {
        check(state?.built != true) { "already built" }
        appender.append(PrefixedDwellingBuilt(command.dwellingId.toString()))
    }
}
