package org.axonframework.extension.kotlin.eventsourcing

import org.axonframework.common.configuration.Configuration
import org.axonframework.eventsourcing.annotation.EventSourcedEntity
import org.axonframework.eventsourcing.annotation.EventSourcingHandler
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver
import org.axonframework.eventsourcing.eventstore.EventStore
import org.axonframework.eventsourcing.eventstore.SourcingCondition
import org.axonframework.eventsourcing.eventstore.TagResolver
import org.axonframework.extension.kotlin.eventsourcing.EventSourcedEntityModuleExt.autodetected
import org.axonframework.messaging.commandhandling.annotation.CommandHandler
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule
import org.axonframework.messaging.commandhandling.gateway.CommandGateway
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils.aUnitOfWork
import org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage
import org.axonframework.messaging.eventhandling.gateway.EventAppender
import org.axonframework.messaging.eventstreaming.EventCriteria
import org.axonframework.messaging.eventstreaming.Tag
import org.axonframework.modelling.annotation.InjectEntity
import org.axonframework.modelling.annotation.TargetEntityId
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Throwaway probes for the independent opinion on PR 5387. Every probe prints, none asserts. */
internal class EntityIdProbe5387Test {

    private val uuid = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val kotlinResolver = AnnotationBasedKotlinTagResolver()
    private val coreResolver = AnnotationBasedTagResolver()

    private fun show(label: String, block: () -> Any?) {
        val result = try {
            block()
        } catch (e: Throwable) {
            "THROWS ${e.javaClass.simpleName}: ${e.message}"
        }
        println("PROBE | $label | $result")
    }

    @Test
    fun valueClassWithoutOwnToString() {
        val event = asEventMessage(PlainTagged(PlainId(uuid)))
        show("A no-toString value class, core") { coreResolver.resolve(event) }
        show("A no-toString value class, kotlin") { kotlinResolver.resolve(event) }
    }

    @Test
    fun staticAndCompanionMembers() {
        show("B companion const only, core") { coreResolver.resolve(asEventMessage(ConstOnly("x"))) }
        show("B companion const only, kotlin") { kotlinResolver.resolve(asEventMessage(ConstOnly("x"))) }
        show("B companion const + value class, core") { coreResolver.resolve(asEventMessage(ConstAndValue(CourseId(uuid)))) }
        show("B companion const + value class, kotlin") { kotlinResolver.resolve(asEventMessage(ConstAndValue(CourseId(uuid)))) }
        show("B companion non-const val, core") { coreResolver.resolve(asEventMessage(CompanionVal("x"))) }
        show("B companion non-const val, kotlin") { kotlinResolver.resolve(asEventMessage(CompanionVal("x"))) }
    }

    @Test
    fun entityFlowIdPropertyDefaultResolver() = entityFlow("C idProperty, core resolver", null, byProperty = true)

    @Test
    fun entityFlowIdPropertyKotlinResolver() = entityFlow("C idProperty, kotlin resolver", kotlinResolver, byProperty = true)

    @Test
    fun entityFlowTargetEntityIdDefaultResolver() = entityFlow("C @TargetEntityId + entity id type UUID, core resolver", null, byProperty = false)

    @Test
    fun entityFlowTargetEntityIdKotlinResolver() = entityFlow("C @TargetEntityId + entity id type UUID, kotlin resolver", kotlinResolver, byProperty = false)

    /** Sends the same create command twice; a correct flow sources the first event and appends only one. */
    private fun entityFlow(label: String, resolver: TagResolver?, byProperty: Boolean) {
        var configurer = EventSourcingConfigurer.create()
            .registerEntity(if (byProperty) autodetected<CourseId, ProbeCourse>() else autodetected<UUID, ProbeCourse>())
            .registerCommandHandlingModule(
                CommandHandlingModule.named("probe").commandHandlers()
                    .autodetectedCommandHandlingComponent { if (byProperty) ByPropertyHandler() else ByAnnotationHandler() }
            )
        if (resolver != null) {
            configurer = configurer.registerTagResolver { resolver }
        }
        val configuration = configurer.start()
        try {
            val gateway = configuration.getComponent(CommandGateway::class.java)
            val id = CourseId(uuid)
            repeat(2) {
                show("$label, send ${it + 1}") {
                    val command: Any = if (byProperty) CreateByProperty(id) else CreateByAnnotation(id)
                    gateway.send(command).resultMessage.orTimeout(10, TimeUnit.SECONDS).join()
                    "ok"
                }
            }
            show("$label, events tagged course=${id.uuid}") { count(configuration, id.uuid.toString()) }
            show("$label, events tagged course=$id") { count(configuration, id.toString()) }
        } finally {
            configuration.shutdown()
        }
    }

    private fun count(configuration: Configuration, value: String): Int {
        val eventStore = configuration.getComponent(EventStore::class.java)
        return aUnitOfWork().executeWithResult<List<String>> { context ->
            eventStore.transaction(context)
                .source(SourcingCondition.conditionFor(EventCriteria.havingTags(Tag.of("course", value))))
                .reduce(emptyList<String>()) { ids, entry -> ids.orEmpty() + entry.message().identifier() }
                .thenApply { it.orEmpty() }
        }.orTimeout(10, TimeUnit.SECONDS).join().size
    }
}

@JvmInline
value class PlainId(val uuid: UUID)

data class PlainTagged(@field:EventTag(key = "course") val courseId: PlainId)

data class ConstOnly(@field:EventTag val name: String) {
    companion object {
        @EventTag(key = "kind")
        const val KIND = "const-kind"
    }
}

data class ConstAndValue(@field:EventTag(key = "course") val courseId: CourseId) {
    companion object {
        @EventTag(key = "kind")
        const val KIND = "const-kind"
    }
}

data class CompanionVal(@field:EventTag val name: String) {
    companion object {
        @field:EventTag(key = "kind")
        val KIND = "val-kind"
    }
}

data class ProbeCourseCreated(@field:EventTag(key = "course") val courseId: CourseId)

data class CreateByProperty(val courseId: CourseId)

data class CreateByAnnotation(@field:TargetEntityId val courseId: CourseId)

@EventSourcedEntity(tagKey = "course")
class ProbeCourse @EntityCreator constructor() {

    var created = false

    @EventSourcingHandler
    fun on(event: ProbeCourseCreated) {
        created = true
    }
}

class ByPropertyHandler {
    @CommandHandler
    fun handle(command: CreateByProperty, @InjectEntity(idProperty = "courseId") state: ProbeCourse?, appender: EventAppender) {
        if (state?.created != true) appender.append(ProbeCourseCreated(command.courseId))
    }
}

class ByAnnotationHandler {
    @CommandHandler
    fun handle(command: CreateByAnnotation, @InjectEntity state: ProbeCourse?, appender: EventAppender) {
        if (state?.created != true) appender.append(ProbeCourseCreated(command.courseId))
    }
}

data class PlainCourseCreated(@field:EventTag(key = "course") val courseId: PlainId)

data class CreatePlain(val courseId: PlainId)

@EventSourcedEntity(tagKey = "course")
class PlainCourse @EntityCreator constructor() {

    var created = false

    @EventSourcingHandler
    fun on(event: PlainCourseCreated) {
        created = true
    }
}

class PlainHandler {
    @CommandHandler
    fun handle(command: CreatePlain, @InjectEntity(idProperty = "courseId") state: PlainCourse?, appender: EventAppender) {
        if (state?.created != true) appender.append(PlainCourseCreated(command.courseId))
    }
}

internal class Pr5387PlainProbeTest {

    @Test
    fun core() = run("D no-toString id, idProperty, core resolver", null)

    @Test
    fun kotlin() = run("D no-toString id, idProperty, kotlin resolver", AnnotationBasedKotlinTagResolver())

    private fun run(label: String, resolver: TagResolver?) {
        var configurer = EventSourcingConfigurer.create()
            .registerEntity(autodetected<PlainId, PlainCourse>())
            .registerCommandHandlingModule(
                CommandHandlingModule.named("probe").commandHandlers()
                    .autodetectedCommandHandlingComponent { PlainHandler() }
            )
        if (resolver != null) configurer = configurer.registerTagResolver { resolver }
        val configuration = configurer.start()
        try {
            val gateway = configuration.getComponent(CommandGateway::class.java)
            val id = PlainId(UUID.fromString("00000000-0000-0000-0000-0000000000bb"))
            repeat(2) { gateway.send(CreatePlain(id)).resultMessage.orTimeout(10, TimeUnit.SECONDS).join() }
            val eventStore = configuration.getComponent(EventStore::class.java)
            for (value in listOf(id.uuid.toString(), id.toString())) {
                val n = aUnitOfWork().executeWithResult<List<String>> { context ->
                    eventStore.transaction(context)
                        .source(SourcingCondition.conditionFor(EventCriteria.havingTags(Tag.of("course", value))))
                        .reduce(emptyList<String>()) { ids, entry -> ids.orEmpty() + entry.message().identifier() }
                        .thenApply { it.orEmpty() }
                }.orTimeout(10, TimeUnit.SECONDS).join().size
                println("PROBE | $label, events after 2 creates tagged course=$value | $n")
            }
        } finally {
            configuration.shutdown()
        }
    }
}
