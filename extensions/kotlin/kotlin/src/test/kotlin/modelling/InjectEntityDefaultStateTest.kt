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
import org.axonframework.modelling.annotation.DefaultState
import org.axonframework.modelling.annotation.InjectEntity
import org.axonframework.modelling.annotation.TargetEntityId
import org.axonframework.modelling.repository.EntityNotFoundException
import org.axonframework.modelling.repository.ManagedEntity
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * Validates that the Kotlin type of an [InjectEntity] parameter decides whether the application-wide [DefaultState]
 * applies to it, and that [InjectEntity.defaultState] applies to every type.
 *
 * @author Mateusz Nowak
 */
class InjectEntityDefaultStateTest {

    private lateinit var configuration: AxonConfiguration

    @AfterEach
    fun tearDown() {
        configuration.shutdown()
    }

    private fun start(applicationWide: DefaultState) {
        configuration = EventSourcingConfigurer.create()
            .componentRegistry { cr -> cr.registerComponent(DefaultState::class.java) { applicationWide } }
            .registerCommandHandlingModule(
                CommandHandlingModule.named("kotlin-default-state")
                    .commandHandlers()
                    .autodetectedCommandHandlingComponent { Commands() }
            )
            .registerEntity(EventSourcedEntityModule.autodetected(String::class.java, Dwelling::class.java))
            .start()
    }

    private fun send(command: Any): CompletableFuture<String> =
        configuration.getComponent(CommandGateway::class.java).send(command, String::class.java)

    @Test
    fun `application-wide enabled injects the default state into a non-null parameter`() {
        // given
        start(DefaultState.ENABLED)

        // when
        val result = send(Plain("dwelling-1"))

        // then
        assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("built=false")
    }

    @ParameterizedTest
    @MethodSource("commandsExpressingAMissingEntity")
    fun `application-wide enabled leaves nullable, Optional and ManagedEntity parameters alone`(command: Any) {
        // given
        start(DefaultState.ENABLED)

        // when
        val result = send(command)

        // then
        assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("missing")
    }

    @ParameterizedTest
    @MethodSource("commandsAskingForTheDefaultState")
    fun `enabled on the parameter injects the default state whatever its type`(command: Any) {
        // given
        start(DefaultState.DISABLED)

        // when
        val result = send(command)

        // then
        assertThat(result).succeedsWithin(TIMEOUT).isEqualTo("built=false")
    }

    @Test
    fun `disabled on the parameter fails for a missing entity`() {
        // given
        start(DefaultState.ENABLED)

        // when
        val result = send(Disabled("dwelling-1"))

        // then
        assertThat(result).failsWithin(TIMEOUT)
            .withThrowableOfType(ExecutionException::class.java)
            .withRootCauseInstanceOf(EntityNotFoundException::class.java)
    }

    @Test
    fun `a decision on the default state is followed by one on the sourced state`() {
        // given
        start(DefaultState.DISABLED)

        // when
        val first = send(Build("dwelling-1"))
        val second = send(Build("dwelling-1"))

        // then
        assertThat(first).succeedsWithin(TIMEOUT).isEqualTo("built now")
        assertThat(second).succeedsWithin(TIMEOUT).isEqualTo("built before")
    }

    data class DwellingBuilt(@EventTag(key = DWELLING_TAG) val dwellingId: String)

    data class Plain(@TargetEntityId val dwellingId: String)
    data class PlainNullable(@TargetEntityId val dwellingId: String)
    data class PlainOptional(@TargetEntityId val dwellingId: String)
    data class PlainManaged(@TargetEntityId val dwellingId: String)
    data class Enabled(@TargetEntityId val dwellingId: String)
    data class EnabledNullable(@TargetEntityId val dwellingId: String)
    data class EnabledOptional(@TargetEntityId val dwellingId: String)
    data class Disabled(@TargetEntityId val dwellingId: String)
    data class Build(@TargetEntityId val dwellingId: String)

    @EventSourcedEntity(tagKey = DWELLING_TAG)
    data class Dwelling(val built: Boolean) {

        @EntityCreator
        constructor() : this(false)

        @EventSourcingHandler
        fun on(event: DwellingBuilt) = copy(built = true)
    }

    class Commands {

        private fun describe(dwelling: Dwelling?) = if (dwelling == null) "missing" else "built=${dwelling.built}"

        @CommandHandler
        fun handle(command: Plain, @InjectEntity dwelling: Dwelling) = describe(dwelling)

        @CommandHandler
        fun handle(command: PlainNullable, @InjectEntity dwelling: Dwelling?) = describe(dwelling)

        @CommandHandler
        fun handle(command: PlainOptional, @InjectEntity dwelling: Optional<Dwelling>) =
            describe(dwelling.orElse(null))

        @CommandHandler
        fun handle(command: PlainManaged, @InjectEntity dwelling: ManagedEntity<String, Dwelling>) =
            describe(dwelling.entity())

        @CommandHandler
        fun handle(command: Enabled, @InjectEntity(defaultState = DefaultState.ENABLED) dwelling: Dwelling) =
            describe(dwelling)

        @CommandHandler
        fun handle(command: EnabledNullable, @InjectEntity(defaultState = DefaultState.ENABLED) dwelling: Dwelling?) =
            describe(dwelling)

        @CommandHandler
        fun handle(
            command: EnabledOptional,
            @InjectEntity(defaultState = DefaultState.ENABLED) dwelling: Optional<Dwelling>
        ) = describe(dwelling.orElse(null))

        @CommandHandler
        fun handle(command: Disabled, @InjectEntity(defaultState = DefaultState.DISABLED) dwelling: Dwelling) =
            describe(dwelling)

        @CommandHandler
        fun handle(
            command: Build,
            @InjectEntity(defaultState = DefaultState.ENABLED) dwelling: Dwelling,
            appender: EventAppender
        ): String {
            if (dwelling.built) {
                return "built before"
            }
            appender.append(DwellingBuilt(command.dwellingId))
            return "built now"
        }
    }

    companion object {

        private const val DWELLING_TAG = "kotlinDefaultStateDwelling"
        private val TIMEOUT = Duration.ofSeconds(5)

        @JvmStatic
        fun commandsExpressingAMissingEntity() =
            listOf(PlainNullable("dwelling-1"), PlainOptional("dwelling-1"), PlainManaged("dwelling-1"))

        @JvmStatic
        fun commandsAskingForTheDefaultState() =
            listOf(Enabled("dwelling-1"), EnabledNullable("dwelling-1"), EnabledOptional("dwelling-1"))
    }
}
