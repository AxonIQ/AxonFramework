package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.common.configuration.AxonConfiguration
import org.axonframework.eventsourcing.annotation.EventSourcedEntity
import org.axonframework.eventsourcing.annotation.EventSourcingHandler
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.eventsourcing.eventstore.EventStorageEngine
import org.axonframework.eventsourcing.eventstore.EventStore
import org.axonframework.eventsourcing.eventstore.SourcingCondition
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine
import org.axonframework.extension.kotlin.eventsourcing.EventSourcedEntityModuleExt.autodetected
import org.axonframework.messaging.commandhandling.annotation.CommandHandler
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule
import org.axonframework.messaging.commandhandling.gateway.CommandGateway
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils.aUnitOfWork
import org.axonframework.messaging.eventhandling.gateway.EventAppender
import org.axonframework.messaging.eventstreaming.EventCriteria
import org.axonframework.messaging.eventstreaming.Tag
import org.axonframework.modelling.annotation.InjectEntity
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * Review probe for PR 5387: an app stores DwellingBuilt with the core resolver, restarts on the same store with
 * AnnotationBasedKotlinTagResolver, and sends BuildDwelling again. Prints SWITCH| lines, asserts nothing.
 */
internal class SwitchProbe5387Test {

    @Test
    fun case1DefaultToStringIdTypeString() = run("1 default toString, idType String", true, String::class.java)

    @Test
    fun case2DefaultToStringIdTypeValueClass() = run("2 default toString, idType DwellingId", true, DwellingId::class.java)

    @Test
    fun case3RawToStringIdTypeString() = run("3 toString=raw, idType String", false, String::class.java)

    @Test
    fun case3RawToStringIdTypeValueClass() = run("3 toString=raw, idType RawDwellingId", false, RawDwellingId::class.java)

    /** Phase 1 runs the core resolver, phase 2 restarts with the Kotlin resolver on the same engine. Keeps the toString lookup of main (probe5387.unwrap=false). */
    private fun run(label: String, defaultToString: Boolean, idType: Class<*>) {
        System.setProperty("probe5387.unwrap", "false")
        val engine = InMemoryEventStorageEngine()
        for ((phase, kotlin) in listOf("phase1 core" to false, "phase2 kotlin" to true)) {
            val configuration = start(engine, kotlin, defaultToString, idType)
            try {
                val gateway = configuration.getComponent(CommandGateway::class.java)
                val sends = if (kotlin) listOf("abc", "abc", "xyz", "xyz") else listOf("abc", "abc")
                for (raw in sends) {
                    val byString = idType == String::class.java
                    val command: Any = when {
                        defaultToString && byString -> BuildDwellingByString(raw)
                        defaultToString -> BuildDwelling(DwellingId(raw))
                        byString -> BuildRawDwellingByString(raw)
                        else -> BuildRawDwelling(RawDwellingId(raw))
                    }
                    val result = try {
                        gateway.send(command).resultMessage.orTimeout(10, TimeUnit.SECONDS).join()
                        "ACCEPTED"
                    } catch (e: Exception) {
                        "REJECTED (${(e.cause ?: e).message})"
                    }
                    println("SWITCH| $label | $phase | BuildDwelling($raw) | $result")
                }
                for (raw in sends.distinct()) {
                    val values = listOf(raw, if (defaultToString) DwellingId(raw).toString() else RawDwellingId(raw).toString()).distinct()
                    val counts = values.joinToString { "dwelling=$it: ${count(configuration, it)}" }
                    println("SWITCH| $label | $phase | stored events by tag | $counts")
                }
            } finally {
                configuration.shutdown()
            }
        }
    }

    private fun start(engine: EventStorageEngine, kotlin: Boolean, defaultToString: Boolean, idType: Class<*>): AxonConfiguration {
        val entity = when {
            defaultToString && idType == String::class.java -> autodetected<String, Dwelling>()
            defaultToString -> autodetected<DwellingId, Dwelling>()
            idType == String::class.java -> autodetected<String, RawDwelling>()
            else -> autodetected<RawDwellingId, RawDwelling>()
        }
        var configurer = EventSourcingConfigurer.create()
            .registerEventStorageEngine { engine }
            .registerEntity(entity)
            .registerCommandHandlingModule(
                CommandHandlingModule.named("dwelling").commandHandlers()
                    .autodetectedCommandHandlingComponent { if (defaultToString) DwellingHandler() else RawDwellingHandler() }
            )
        if (kotlin) configurer = configurer.registerTagResolver { AnnotationBasedKotlinTagResolver() }
        return configurer.start()
    }

    private fun count(configuration: AxonConfiguration, value: String): Int =
        aUnitOfWork().executeWithResult<List<String>> { context ->
            configuration.getComponent(EventStore::class.java).transaction(context)
                .source(SourcingCondition.conditionFor(EventCriteria.havingTags(Tag.of("dwelling", value))))
                .reduce(emptyList<String>()) { ids, entry -> ids.orEmpty() + entry.message().identifier() }
                .thenApply { it.orEmpty() }
        }.orTimeout(10, TimeUnit.SECONDS).join().size
}

@JvmInline
value class DwellingId(val raw: String)

@JvmInline
value class RawDwellingId(val raw: String) {
    override fun toString() = raw
}

data class DwellingBuilt(@get:EventTag(key = "dwelling") val dwellingId: DwellingId)
data class BuildDwelling(val dwellingId: DwellingId)
data class BuildDwellingByString(val dwellingId: String)

data class RawDwellingBuilt(@get:EventTag(key = "dwelling") val dwellingId: RawDwellingId)
data class BuildRawDwelling(val dwellingId: RawDwellingId)
data class BuildRawDwellingByString(val dwellingId: String)

@EventSourcedEntity(tagKey = "dwelling")
class Dwelling @EntityCreator constructor() {
    var built = false

    @EventSourcingHandler
    fun on(event: DwellingBuilt) {
        built = true
    }
}

@EventSourcedEntity(tagKey = "dwelling")
class RawDwelling @EntityCreator constructor() {
    var built = false

    @EventSourcingHandler
    fun on(event: RawDwellingBuilt) {
        built = true
    }
}

class DwellingHandler {
    @CommandHandler
    fun handle(command: BuildDwellingByString, @InjectEntity(idProperty = "dwellingId") state: Dwelling?, appender: EventAppender) {
        check(state?.built != true) { "already built" }
        appender.append(DwellingBuilt(DwellingId(command.dwellingId)))
    }

    @CommandHandler
    fun handle(command: BuildDwelling, @InjectEntity(idProperty = "dwellingId") state: Dwelling?, appender: EventAppender) {
        check(state?.built != true) { "already built" }
        appender.append(DwellingBuilt(command.dwellingId))
    }
}

class RawDwellingHandler {
    @CommandHandler
    fun handle(command: BuildRawDwellingByString, @InjectEntity(idProperty = "dwellingId") state: RawDwelling?, appender: EventAppender) {
        check(state?.built != true) { "already built" }
        appender.append(RawDwellingBuilt(RawDwellingId(command.dwellingId)))
    }

    @CommandHandler
    fun handle(command: BuildRawDwelling, @InjectEntity(idProperty = "dwellingId") state: RawDwelling?, appender: EventAppender) {
        check(state?.built != true) { "already built" }
        appender.append(RawDwellingBuilt(command.dwellingId))
    }
}
