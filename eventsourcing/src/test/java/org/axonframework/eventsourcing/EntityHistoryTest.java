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

package org.axonframework.eventsourcing;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventhandling.processing.streaming.token.GlobalSequenceTrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.Tag;
import org.axonframework.modelling.MissingRepositoryException;
import org.axonframework.modelling.StateManager;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.axonframework.messaging.eventhandling.EventTestUtils.asEventMessage;

/**
 * Test class validating the {@link EntityHistory} as configured by the
 * {@link org.axonframework.eventsourcing.configuration.EventSourcingConfigurationDefaults}.
 *
 * @author Khaja Mohammed
 */
class EntityHistoryTest {

    private static final String ID = "account-1";
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    private AxonConfiguration configuration;
    private EntityHistory testSubject;

    @BeforeEach
    void setUp() {
        configuration = EventSourcingConfigurer
                .create()
                .componentRegistry(cr -> cr.registerModule(
                        EventSourcedEntityModule.autodetected(String.class, Account.class)
                ))
                .start();
        testSubject = configuration.getComponent(EntityHistory.class);
    }

    @AfterEach
    void tearDown() {
        configuration.shutdown();
    }

    @Nested
    class LoadAt {

        @Test
        void returnsStateAtGivenPointInTime() {
            // given
            publish(eventAt(T0, new Deposited(ID, 10)),
                    eventAt(T0.plusSeconds(60), new Deposited(ID, 20)),
                    eventAt(T0.plusSeconds(120), new Deposited(ID, 30)));

            // when / then
            assertThat(balanceAt(T0.plusSeconds(59))).isEqualTo(10);
            assertThat(balanceAt(T0.plusSeconds(60))).isEqualTo(30);
            assertThat(balanceAt(T0.plusSeconds(600))).isEqualTo(60);
        }

        @Test
        void returnsNullWhenEntityDidNotExistYet() {
            // given
            publish(eventAt(T0, new Deposited(ID, 10)));

            // when
            Account result = get(testSubject.loadAt(Account.class, ID, T0.minusSeconds(1), null));

            // then
            assertThat(result).isNull();
        }

        @Test
        void ignoresEventsOfOtherEntities() {
            // given
            publish(eventAt(T0, new Deposited(ID, 10)),
                    eventAt(T0, new Deposited("account-2", 500)));

            // when / then
            assertThat(balanceAt(T0)).isEqualTo(10);
        }

        @Test
        void stopsAtTheFirstLaterEventInStorageOrder() {
            // given -- an event with a deviating clock, stored after a later event
            publish(eventAt(T0, new Deposited(ID, 10)),
                    eventAt(T0.plusSeconds(60), new Deposited(ID, 20)),
                    eventAt(T0.plusSeconds(1), new Deposited(ID, 30)));

            // when / then
            assertThat(balanceAt(T0.plusSeconds(30))).isEqualTo(10);
        }

        @Test
        void failsForUnknownEntityType() {
            // when
            CompletableFuture<?> result = testSubject.loadAt(String.class, ID, T0, null);

            // then
            assertThatThrownBy(() -> result.get(1, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(MissingRepositoryException.class);
        }
    }

    @Nested
    class LoadWhile {

        @Test
        void canStopAtTrackingToken() {
            // given
            publish(eventAt(T0, new Deposited(ID, 10)),
                    eventAt(T0, new Deposited(ID, 20)),
                    eventAt(T0, new Deposited(ID, 30)));
            TrackingToken end = new GlobalSequenceTrackingToken(2);

            // when
            Account result = get(testSubject.loadWhile(
                    Account.class, ID, entry -> end.covers(entry.getResource(TrackingToken.RESOURCE_KEY)), null
            ));

            // then
            assertThat(result).isEqualTo(new Account(30));
        }
    }

    @Nested
    class WithinUnitOfWork {

        @Test
        void doesNotAffectStateAndConsistencyCheckOfCaller() {
            // given
            publish(eventAt(T0, new Deposited(ID, 10)),
                    eventAt(T0.plusSeconds(60), new Deposited(ID, 20)));

            // when -- the history is read while another process changes the same entity
            Account current = get(configuration.getComponent(UnitOfWorkFactory.class).create().executeWithResult(
                    context -> testSubject.loadAt(Account.class, ID, T0, context).thenCompose(past -> {
                        publish(eventAt(T0.plusSeconds(120), new Deposited(ID, 30)));
                        configuration.getComponent(EventStore.class)
                                     .transaction(context)
                                     .appendEvent(eventAt(T0, new Deposited("account-2", past.balance())));
                        return configuration.getComponent(StateManager.class)
                                            .loadEntity(Account.class, ID, context);
                    })
            ));

            // then
            assertThat(current).isEqualTo(new Account(60));
            assertThat(get(testSubject.loadAt(Account.class, "account-2", T0, null))).isEqualTo(new Account(10));
        }
    }

    @Nested
    class Registration {

        @Test
        void carriesMessageOfCallerOverToCriteriaResolver() {
            // given
            AtomicReference<Message> resolvedWith = new AtomicReference<>();
            register(Message::toString, (id, context) -> {
                resolvedWith.set(Message.fromContext(context));
                return EventCriteria.havingTags(Tag.of("Account", id));
            });
            EventMessage handled = asEventMessage("handled by the caller");

            // when
            get(testSubject.loadAt(String.class, ID, T0, StubProcessingContext.forMessage(handled)));

            // then
            assertThat(resolvedWith.get()).isSameAs(handled);
        }

        @Test
        void lastRegistrationOfSameTypesIsUsed() {
            // given
            publish(eventAt(T0, new Deposited(ID, 10)));
            register(event -> "first", (id, context) -> EventCriteria.havingTags(Tag.of("Account", id)));
            register(event -> "second", (id, context) -> EventCriteria.havingTags(Tag.of("Account", id)));

            // when
            String result = get(testSubject.loadAt(String.class, ID, T0, null));

            // then
            assertThat(result).isEqualTo("second");
        }

        private void register(Function<EventMessage, String> evolver, CriteriaResolver<String> criteriaResolver) {
            testSubject.register(String.class,
                                 String.class,
                                 criteriaResolver,
                                 EventSourcedEntityFactory.fromIdentifier(id -> id),
                                 (entity, event, context) -> evolver.apply(event));
        }
    }

    private int balanceAt(Instant pointInTime) {
        return get(testSubject.loadAt(Account.class, ID, pointInTime, null)).balance();
    }

    private void publish(EventMessage... events) {
        get(configuration.getComponent(EventStore.class).publish(null, List.of(events)));
    }

    private static EventMessage eventAt(Instant timestamp, Object payload) {
        return new GenericEventMessage(asEventMessage(payload), () -> timestamp);
    }

    private static <T> T get(CompletableFuture<T> future) {
        return future.orTimeout(5, TimeUnit.SECONDS).join();
    }

    private record Deposited(@EventTag(key = "Account") String accountId, int amount) {

    }

    @EventSourcedEntity(tagKey = "Account")
    record Account(int balance) {

        @EventSourcingHandler
        static Account on(Deposited event, @Nullable Account state) {
            return new Account((state == null ? 0 : state.balance()) + event.amount());
        }
    }
}
