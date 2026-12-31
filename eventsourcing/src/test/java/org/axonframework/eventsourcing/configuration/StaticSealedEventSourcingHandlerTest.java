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

package org.axonframework.eventsourcing.configuration;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.eventsourcing.EventSourcedEntityFactory;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.annotation.AnnotationMessageTypeResolver;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.Event;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.Tag;
import org.axonframework.modelling.SealedTypeEntityEvolvingComponent;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.annotation.AnnotationBasedEntityEvolvingComponent;
import org.axonframework.modelling.repository.ManagedEntity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating that one {@code static} {@link EventSourcingHandler @EventSourcingHandler} with a sealed
 * parameter both creates an entity and evolves it, for every concrete subtype.
 *
 * @author Mateusz Nowak
 */
class StaticSealedEventSourcingHandlerTest {

    private static final String ID = "portal-of-glory";

    @Nested
    class GivenAnAnnotatedEntity {

        private final EventSourcedEntityModule<String, Dwelling> module =
                EventSourcedEntityModule.autodetected(String.class, Dwelling.class);

        @Test
        void createsAndEvolvesTheEntityFromStoredEventsOfEverySubtype() {
            // when
            var dwelling = publishThenLoad(module,
                                           new DwellingBuilt(ID, "angel"),
                                           new AvailableCreaturesChanged(ID, 5),
                                           new CreatureRecruited(ID, 2));

            // then
            assertThat(dwelling).isEqualTo(new Dwelling(ID, "angel", 3));
        }

        @Test
        void createsTheEntityFromALaterEventWhenTheHandlerReturnsNullForTheFirst() {
            // when
            var dwelling = publishThenLoad(module,
                                           new AvailableCreaturesChanged(ID, 5),
                                           new DwellingBuilt(ID, "angel"),
                                           new AvailableCreaturesChanged(ID, 3));

            // then
            assertThat(dwelling).isEqualTo(new Dwelling(ID, "angel", 3));
        }

        @Test
        void createsAndEvolvesTheEntityFromEventsAppendedAfterLoadingIt() {
            // when
            var dwelling = loadThenAppend(module,
                                          new DwellingBuilt(ID, "angel"),
                                          new AvailableCreaturesChanged(ID, 5),
                                          new CreatureRecruited(ID, 2));

            // then
            assertThat(dwelling).isEqualTo(new Dwelling(ID, "angel", 3));
        }

        @Test
        void createsAndEvolvesTheEntityFromJsonPayloads() {
            // given
            var testSubject = new AnnotationBasedEntityEvolvingComponent<>(
                    Dwelling.class,
                    new DelegatingEventConverter(new JacksonConverter()),
                    new AnnotationMessageTypeResolver(),
                    ClasspathParameterResolverFactory.forClass(Dwelling.class),
                    ClasspathHandlerDefinition.forClass(Dwelling.class)
            );
            var built = json(DwellingBuilt.class, Map.of("dwellingId", ID, "creatureId", "angel"));
            var changed = json(AvailableCreaturesChanged.class, Map.of("dwellingId", ID, "changedTo", 5));
            var recruited = json(CreatureRecruited.class, Map.of("dwellingId", ID, "quantity", 2));

            // when
            var dwelling = testSubject.evolve(null, built, StubProcessingContext.forMessage(built));
            dwelling = testSubject.evolve(dwelling, changed, StubProcessingContext.forMessage(changed));
            dwelling = testSubject.evolve(dwelling, recruited, StubProcessingContext.forMessage(recruited));

            // then
            assertThat(dwelling).isEqualTo(new Dwelling(ID, "angel", 3));
        }

        private static EventMessage json(Class<?> eventType, Map<String, Object> payload) {
            return asEventMessage(new GenericMessage(
                    new AnnotationMessageTypeResolver().resolveOrThrow(eventType), payload
            ));
        }
    }

    @Nested
    class GivenADeclarativeEntityWithoutAnInitialState {

        @Test
        void createsAndEvolvesTheEntityThroughOneFunction() {
            // given
            var module = EventSourcedEntityModule
                    .declarative(String.class, Dwelling.class)
                    .messagingModel((configuration, model) -> model
                            .entityEvolver(new SealedTypeEntityEvolvingComponent<Dwelling, DwellingEvent>(
                                    DwellingEvent.class,
                                    (state, event) -> Dwelling.evolve(event, state),
                                    configuration.getComponent(MessageTypeResolver.class),
                                    configuration.getComponent(EventConverter.class)
                            ))
                            .build())
                    .entityFactory(configuration -> noEntityYet())
                    .criteriaResolver(configuration -> (id, context) -> EventCriteria.havingTags(
                            Tag.of("dwellingId", id)
                    ))
                    .build();

            // when
            var dwelling = publishThenLoad(module,
                                           new DwellingBuilt(ID, "angel"),
                                           new AvailableCreaturesChanged(ID, 5),
                                           new CreatureRecruited(ID, 2));

            // then
            assertThat(dwelling).isEqualTo(new Dwelling(ID, "angel", 3));
        }

        private static EventSourcedEntityFactory<String, Dwelling> noEntityYet() {
            return (id, firstEvent, context) -> null;
        }
    }

    private static Dwelling publishThenLoad(EventSourcedEntityModule<String, Dwelling> module, Object... events) {
        return withStarted(module, configuration -> {
            configuration.getComponent(EventGateway.class).publish(null, events).orTimeout(10, TimeUnit.SECONDS).join();
            return configuration.getComponent(UnitOfWorkFactory.class).create().executeWithResult(
                    context -> configuration.getComponent(StateManager.class)
                                            .repository(Dwelling.class, String.class)
                                            .load(ID, context)
                                            .thenApply(ManagedEntity::entity)
            );
        });
    }

    private static Dwelling loadThenAppend(EventSourcedEntityModule<String, Dwelling> module, Object... events) {
        return withStarted(module, configuration -> configuration
                .getComponent(UnitOfWorkFactory.class).create().executeWithResult(
                        context -> configuration.getComponent(StateManager.class)
                                                .repository(Dwelling.class, String.class)
                                                .load(ID, context)
                                                .thenApply(managed -> {
                                                    assertThat(managed.entity()).isNull();
                                                    EventAppender.forContext(context).append(events);
                                                    return managed.entity();
                                                })
                ));
    }

    private static Dwelling withStarted(EventSourcedEntityModule<String, Dwelling> module,
                                        Function<AxonConfiguration, CompletableFuture<Dwelling>> action) {
        var configuration = EventSourcingConfigurer.create().registerEntity(module).start();
        try {
            return action.apply(configuration).orTimeout(10, TimeUnit.SECONDS).join();
        } finally {
            configuration.shutdown();
        }
    }

    sealed interface DwellingEvent permits DwellingBuilt, AvailableCreaturesChanged, CreatureRecruited {

    }

    @Event(namespace = "heroes")
    record DwellingBuilt(@EventTag String dwellingId, String creatureId) implements DwellingEvent {

    }

    @Event(namespace = "heroes")
    record AvailableCreaturesChanged(@EventTag String dwellingId, int changedTo) implements DwellingEvent {

    }

    record CreatureRecruited(@EventTag String dwellingId, int quantity) implements DwellingEvent {

    }

    @EventSourcedEntity(tagKey = "dwellingId")
    record Dwelling(String dwellingId, String creatureId, int availableCreatures) {

        @Nullable
        @EventSourcingHandler
        static Dwelling evolve(DwellingEvent event, @Nullable Dwelling state) {
            return switch (event) {
                case DwellingBuilt built -> new Dwelling(built.dwellingId(), built.creatureId(), 0);
                case AvailableCreaturesChanged changed -> state == null
                        ? null
                        : state.withAvailable(changed.changedTo());
                case CreatureRecruited recruited -> state == null
                        ? null
                        : state.withAvailable(state.availableCreatures() - recruited.quantity());
            };
        }

        private Dwelling withAvailable(int creatures) {
            return new Dwelling(dwellingId, creatureId, creatures);
        }
    }
}
