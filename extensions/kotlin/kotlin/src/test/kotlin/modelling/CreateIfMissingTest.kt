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
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.axonframework.common.AxonConfigurationException
import org.axonframework.common.configuration.AxonConfiguration
import org.axonframework.eventsourcing.annotation.EventSourcedEntity
import org.axonframework.eventsourcing.annotation.EventSourcingHandler
import org.axonframework.eventsourcing.annotation.EventTag
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer
import org.axonframework.messaging.commandhandling.annotation.CommandHandler
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule
import org.axonframework.messaging.commandhandling.gateway.CommandGateway
import org.axonframework.messaging.eventhandling.gateway.EventAppender
import org.axonframework.modelling.annotation.CreateIfMissing
import org.axonframework.modelling.annotation.InjectEntity
import org.axonframework.modelling.annotation.TargetEntityId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * Validates the ways a Kotlin entity is created when a command finds it missing: a [CreateIfMissing] instance command
 * handler inside the entity, a [CreateIfMissing] command handler outside the entity that injects the entity as a
 * non-null type, and a command handler outside the entity that injects the entity as a nullable type and starts from a
 * default state.
 *
 * @author Mateusz Nowak
 */
class CreateIfMissingTest {

    private lateinit var configuration: AxonConfiguration

    @BeforeEach
    fun setUp() {
        configuration = EventSourcingConfigurer.create()
            .registerCommandHandlingModule(
                CommandHandlingModule.named("kotlin-create-if-missing-outside")
                    .commandHandlers()
                    .autodetectedCommandHandlingComponent { TopUpHandler() }
            )
            .registerCommandHandlingModule(
                CommandHandlingModule.named("kotlin-create-if-missing-outside-marked")
                    .commandHandlers()
                    .autodetectedCommandHandlingComponent { BuildDwellingHandler() }
            )
            .registerEntity(EventSourcedEntityModule.autodetected(String::class.java, Card::class.java))
            .registerEntity(EventSourcedEntityModule.autodetected(String::class.java, DwellingState::class.java))
            .start()
    }

    @AfterEach
    fun tearDown() {
        configuration.shutdown()
    }

    private fun send(command: Any): Any? =
        configuration.getComponent(CommandGateway::class.java)
            .send(command, Any::class.java)
            .orTimeout(2, TimeUnit.SECONDS)
            .join()

    @Test
    fun `marked handler inside the entity creates the entity when it has no events`() {
        // when
        val first = send(LoadCard("card-1", 100))
        val second = send(LoadCard("card-1", 50))

        // then
        assertThat(first).isEqualTo("issued 100")
        assertThat(second).isEqualTo("topped up 50 on balance 100")
    }

    @Test
    fun `handler outside the entity starts from a default state when the nullable entity is missing`() {
        // when
        val first = send(TopUp("card-2", 100))
        val second = send(TopUp("card-2", 50))

        // then
        assertThat(first).isEqualTo("issued 100")
        assertThat(second).isEqualTo("topped up 50 on balance 100")
    }

    @Test
    fun `marked handler outside the entity creates the non-null injected entity when it has no events`() {
        // when
        val first = send(BuildDwelling("dwelling-1"))
        val second = send(BuildDwelling("dwelling-1"))

        // then
        assertThat(first).isEqualTo("built")
        assertThat(second).isEqualTo("already built")
    }

    @Test
    fun `marked handler outside the entity with a nullable injected entity fails at startup`() {
        assertThatThrownBy {
            EventSourcingConfigurer.create()
                .registerCommandHandlingModule(
                    CommandHandlingModule.named("kotlin-create-if-missing-nullable-marked")
                        .commandHandlers()
                        .autodetectedCommandHandlingComponent { NullableMarkedHandler() }
                )
                .registerEntity(EventSourcedEntityModule.autodetected(String::class.java, DwellingState::class.java))
                .start()
        }
            .hasRootCauseInstanceOf(AxonConfigurationException::class.java)
            .rootCause()
            .hasMessageContaining("must not be @Nullable or Optional")
    }

    data class LoadCard(@TargetEntityId val cardId: String, val amount: Int)

    data class TopUp(@TargetEntityId val cardId: String, val amount: Int)

    data class BuildDwelling(@TargetEntityId val dwellingId: String)

    data class DwellingBuilt(@EventTag(key = "kotlinCreateIfMissingDwelling") val dwellingId: String)

    data class CardIssued(@EventTag(key = "kotlinCreateIfMissingCard") val cardId: String, val amount: Int)

    data class CardToppedUp(@EventTag(key = "kotlinCreateIfMissingCard") val cardId: String, val amount: Int)

    @EventSourcedEntity(tagKey = "kotlinCreateIfMissingCard")
    class Card @EntityCreator constructor() {

        var issued = false
        var balance = 0

        @CommandHandler
        @CreateIfMissing
        fun handle(command: LoadCard, appender: EventAppender): String = load(command.cardId, command.amount, appender)

        fun load(cardId: String, amount: Int, appender: EventAppender): String {
            if (!issued) {
                appender.append(CardIssued(cardId, amount))
                return "issued $amount"
            }
            val result = "topped up $amount on balance $balance"
            appender.append(CardToppedUp(cardId, amount))
            return result
        }

        @EventSourcingHandler
        fun on(event: CardIssued) {
            issued = true
            balance = event.amount
        }

        @EventSourcingHandler
        fun on(event: CardToppedUp) {
            balance += event.amount
        }
    }

    class TopUpHandler {

        @CommandHandler
        fun handle(command: TopUp, @InjectEntity card: Card?, appender: EventAppender): String =
            (card ?: Card()).load(command.cardId, command.amount, appender)
    }

    @EventSourcedEntity(tagKey = "kotlinCreateIfMissingDwelling")
    class DwellingState private constructor(val isBuilt: Boolean) {

        @EntityCreator
        constructor() : this(false)

        @EventSourcingHandler
        fun evolve(event: DwellingBuilt) = DwellingState(true)
    }

    class BuildDwellingHandler {

        @CommandHandler
        @CreateIfMissing
        fun handle(command: BuildDwelling, @InjectEntity state: DwellingState, appender: EventAppender): String {
            if (state.isBuilt) {
                return "already built"
            }
            appender.append(DwellingBuilt(command.dwellingId))
            return "built"
        }
    }

    class NullableMarkedHandler {

        @CommandHandler
        @CreateIfMissing
        fun handle(command: BuildDwelling, @InjectEntity state: DwellingState?): String = "state=$state"
    }
}
