/*
 * Copyright (c) 2010-2026. Axon Framework
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.axonframework.extension.kotlin.modelling

import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.axonframework.common.configuration.AxonConfiguration
import org.axonframework.eventsourcing.annotation.EventSourcedEntity
import org.axonframework.eventsourcing.annotation.EventSourcingHandler
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.messaging.eventhandling.annotation.EventHandler
import org.axonframework.messaging.eventhandling.gateway.EventGateway
import org.axonframework.messaging.eventhandling.processing.errorhandling.ErrorHandler
import org.axonframework.messaging.eventhandling.processing.errorhandling.PropagatingErrorHandler
import org.axonframework.messaging.queryhandling.annotation.QueryHandler
import org.axonframework.messaging.queryhandling.configuration.QueryHandlingModule
import org.axonframework.messaging.queryhandling.gateway.QueryGateway
import org.axonframework.modelling.annotation.InjectEntity
import org.axonframework.modelling.annotation.TargetEntityId
import org.axonframework.modelling.repository.EntityNotFoundException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException

/**
 * Validates that the Kotlin type of an [InjectEntity] parameter decides what an event handler and a query handler
 * outside the entity observe when the entity has no events: a non-null type fails the handler with an
 * [EntityNotFoundException], a nullable type receives `null`.
 *
 * @author Mateusz Nowak
 */
class MissingInjectedEntityTest {

    private val handled = CopyOnWriteArrayList<String>()
    private val errors = CopyOnWriteArrayList<Throwable>()
    private lateinit var configuration: AxonConfiguration

    @AfterEach
    fun tearDown() {
        configuration.shutdown()
    }

    private fun startSubscribing(eventHandler: Any) = start(
        EventSourcingConfigurer.create().messaging { m ->
            m.eventProcessing { ep ->
                ep.subscribing { subscribing ->
                    subscribing.processor("kotlin-missing-entity-events") { phase ->
                        phase.eventHandlingComponents { c -> c.autodetected("handler") { eventHandler } }
                            .notCustomized()
                    }
                }
            }
        }
    )

    /** Records errors and then propagates them, as the default error handler does. */
    private fun startPooledStreaming(eventHandler: Any) = start(
        EventSourcingConfigurer.create().messaging { m ->
            m.eventProcessing { ep ->
                ep.pooledStreaming { pooled ->
                    pooled.processor("kotlin-missing-entity-events") { phase ->
                        phase.eventHandlingComponents { c -> c.autodetected("handler") { eventHandler } }
                            .customized { _, processor ->
                                // the default token claim interval waits 5 s per retry
                                processor.initialSegmentCount(1).tokenClaimInterval(100)
                                    .errorHandler(ErrorHandler { errorContext ->
                                        errors.add(errorContext.error())
                                        PropagatingErrorHandler.instance().handleError(errorContext)
                                    })
                            }
                    }
                }
            }
        }
    )

    private fun start(configurer: EventSourcingConfigurer) {
        configuration = configurer
            .registerQueryHandlingModule(
                QueryHandlingModule.named("kotlin-missing-entity-queries")
                    .queryHandlers()
                    .autodetectedQueryHandlingComponent { Queries() }
            )
            .registerEntity(EventSourcedEntityModule.autodetected(String::class.java, Card::class.java))
            .start()
    }

    private fun publish(vararg events: Any): CompletableFuture<Void> =
        configuration.getComponent(EventGateway::class.java).publish(null, *events)

    private fun query(query: Any): CompletableFuture<String> =
        configuration.getComponent(QueryGateway::class.java).query(query, String::class.java, null)

    @Test
    fun `non-null entity fails the publish call of a subscribing processor`() {
        // given
        startSubscribing(NonNullEvents())

        // when
        val result = publish(CardNoticed("card-1"))

        // then
        assertThat(result).failsWithin(TIMEOUT)
            .withThrowableOfType(ExecutionException::class.java)
            .withRootCauseInstanceOf(EntityNotFoundException::class.java)
        assertThat(handled).isEmpty()
    }

    @Test
    fun `nullable entity is null in a subscribing processor`() {
        // given
        startSubscribing(NullableEvents())

        // when
        val result = publish(CardNoticed("card-1"))

        // then
        assertThat(result).succeedsWithin(TIMEOUT)
        assertThat(handled).containsExactly("card-1: null")
    }

    @Test
    fun `non-null entity is retried by a pooled streaming processor until the entity has events`() {
        // given
        startPooledStreaming(NonNullEvents())

        // when
        val published = publish(CardNoticed("card-1"))

        // then the publisher does not see the failure, the processor keeps retrying the event
        assertThat(published).succeedsWithin(TIMEOUT)
        await().atMost(RETRY_TIMEOUT).untilAsserted { assertThat(errors).hasSizeGreaterThanOrEqualTo(2) }
        assertThat(errors).hasOnlyElementsOfType(EntityNotFoundException::class.java)
        assertThat(handled).isEmpty()

        // when the entity gets its first event
        assertThat(publish(CardIssued("card-1"))).succeedsWithin(TIMEOUT)

        // then
        await().atMost(RETRY_TIMEOUT).untilAsserted { assertThat(handled).containsExactly("card-1: Card") }
    }

    @Test
    fun `nullable entity is null in a pooled streaming processor`() {
        // given
        startPooledStreaming(NullableEvents())

        // when
        assertThat(publish(CardNoticed("card-1"))).succeedsWithin(TIMEOUT)

        // then
        await().atMost(TIMEOUT).untilAsserted { assertThat(handled).containsExactly("card-1: null") }
        assertThat(errors).isEmpty()
    }

    @Test
    fun `non-null entity fails the query and nullable entity is null in the query handler`() {
        // given
        startSubscribing(NullableEvents())

        // when
        val nonNull = query(FindCard("card-1"))
        val nullable = query(FindCardIfPresent("card-1"))

        // then
        assertThat(nonNull).failsWithin(TIMEOUT)
            .withThrowableOfType(ExecutionException::class.java)
            .withRootCauseInstanceOf(EntityNotFoundException::class.java)
        assertThat(nullable).succeedsWithin(TIMEOUT).isEqualTo("card=null")
    }

    data class CardIssued(@EventTag(key = "kotlinMissingEntityCard") val cardId: String)

    data class CardNoticed(@TargetEntityId val cardId: String)

    data class FindCard(@TargetEntityId val cardId: String)

    data class FindCardIfPresent(@TargetEntityId val cardId: String)

    @EventSourcedEntity(tagKey = "kotlinMissingEntityCard")
    class Card @EntityCreator constructor() {

        @EventSourcingHandler
        fun on(event: CardIssued) {
        }

        override fun toString() = "Card"
    }

    class Queries {

        @QueryHandler
        fun handle(query: FindCard, @InjectEntity card: Card): String = "card=$card"

        @QueryHandler
        fun handle(query: FindCardIfPresent, @InjectEntity card: Card?): String = "card=$card"
    }

    inner class NonNullEvents {

        @EventHandler
        fun on(event: CardNoticed, @InjectEntity card: Card) {
            handled.add("${event.cardId}: $card")
        }
    }

    inner class NullableEvents {

        @EventHandler
        fun on(event: CardNoticed, @InjectEntity card: Card?) {
            handled.add("${event.cardId}: $card")
        }
    }

    private companion object {

        val TIMEOUT: Duration = Duration.ofSeconds(5)
        val RETRY_TIMEOUT: Duration = Duration.ofSeconds(20)
    }
}
