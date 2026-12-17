package org.axonframework.extension.kotlin.common

import org.axonframework.conversion.PassThroughConverter
import org.axonframework.messaging.core.MessageType
import org.axonframework.messaging.core.sequencing.PropertySequencingPolicy
import org.axonframework.messaging.core.unitofwork.StubProcessingContext
import org.axonframework.messaging.eventhandling.GenericEventMessage
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter
import org.axonframework.messaging.eventhandling.conversion.EventConverter
import org.axonframework.modelling.PropertyBasedEntityIdResolver
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Review probe for the two null bugs listed on PR 4995, run on main: a Kotlin property holding null, and a nullable
 * value class property holding null, read through the public PropertySequencingPolicy and PropertyBasedEntityIdResolver
 * with axon-kotlin on the classpath (so KotlinReflectPropertyAccessStrategy, priority 1000, is used).
 */
class ReviewProbe4995NullsTest {

    @JvmInline
    value class OrderId(val uuid: UUID)

    data class OrderPlaced(val customerId: String?)
    data class OrderShipped(val orderId: OrderId?)

    private fun run(label: String, block: () -> Any?) {
        val result = try {
            "returns " + block().toString()
        } catch (e: Throwable) {
            "THROWS ${e.javaClass.simpleName}: ${e.message}"
        }
        println("PROBE| $label | $result")
    }

    @Test
    fun table() {
        for (payload in listOf<Any>(OrderPlaced(null), OrderShipped(null), OrderPlaced("c-1"),
                                     OrderShipped(OrderId(UUID.fromString("00000000-0000-0000-0000-000000000001"))))) {
            val event = GenericEventMessage(MessageType(payload.javaClass), payload)
            val context = StubProcessingContext
                .withComponent(EventConverter::class.java, DelegatingEventConverter(PassThroughConverter.INSTANCE))
                .withMessage(event)
            val property = if (payload is OrderPlaced) "customerId" else "orderId"
            run("PropertySequencingPolicy ${payload}") {
                PropertySequencingPolicy<Any, Any>(payload.javaClass as Class<Any>, property)
                    .sequenceIdentifierFor(event, context)
            }
            run("PropertyBasedEntityIdResolver ${payload}") {
                PropertyBasedEntityIdResolver(property).resolve(event, context)
            }
        }
    }
}
