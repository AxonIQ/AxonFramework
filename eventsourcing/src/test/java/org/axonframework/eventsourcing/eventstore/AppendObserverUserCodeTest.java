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

package org.axonframework.eventsourcing.eventstore;

import org.axonframework.common.configuration.Configuration;
import org.axonframework.common.configuration.DecoratorOrder;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.eventstore.AppendObservation.Outcome;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine.AppendTransaction;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.Tag;
import org.axonframework.messaging.tracing.SpanFactory;
import org.axonframework.messaging.tracing.support.TestSpanFactory;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probes of what a user has to write to observe appends: the wiring, combined observers, the decoration order, a
 * rejection counter, metrics per outcome and a conflict log by tag, run through {@link EventSourcingConfigurer} with
 * the default in-memory engine.
 */
class AppendObserverUserCodeTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Tag COURSE = Tag.of("courseId", "42");

    private final List<AppendObservation> observations = new CopyOnWriteArrayList<>();

    @Nested
    class Wiring {

        @Test
        void registeringOnlyAnAppendObserverObservesTheAppend() {
            // given
            Configuration configuration = EventSourcingConfigurer.create().componentRegistry(
                    registry -> registry.registerComponent(AppendObserver.class, config -> observations::add)
            ).build();

            // when
            publish(configuration);

            // then
            assertThat(observations).singleElement()
                                    .extracting(AppendObservation::outcome)
                                    .isInstanceOf(Outcome.Committed.class);
        }

        @Test
        void withoutAnAppendObserverTheEngineIsNotDecorated() {
            // given
            Configuration configuration = EventSourcingConfigurer.create().build();

            // when / then
            assertThat(configuration.getComponent(EventStorageEngine.class))
                    .isNotInstanceOf(AppendObservingEventStorageEngine.class);
        }

        @Test
        void anAppendObserverRegisteredUnderANameIsNotCalled() {
            // given
            Configuration configuration = EventSourcingConfigurer.create().componentRegistry(
                    registry -> registry.registerComponent(AppendObserver.class, "metrics",
                                                           config -> observations::add)
            ).build();

            // when
            publish(configuration);

            // then
            assertThat(observations).isEmpty();
        }
    }

    @Nested
    class CombinedObservers {

        @Test
        void anExceptionInOneObserverStillReachesTheNextOne() {
            // given
            AppendObserver failing = observation -> {
                throw new IllegalStateException("metrics backend down");
            };
            EventStorageEngine engine = observedEngine(new MultiAppendObserver(failing, observations::add),
                                                       registry -> {
                                                       });

            // when
            appendTaggedEvent(engine, AppendCondition.none());

            // then
            assertThat(observations).singleElement()
                                    .extracting(AppendObservation::outcome)
                                    .isInstanceOf(Outcome.Committed.class);
        }

        @Test
        void anErrorInOneObserverSkipsTheNextOneAndFailsTheCommittedAppend() {
            // given
            AppendObserver failing = observation -> {
                throw new AssertionError("observer assertion failed");
            };
            EventStorageEngine engine = observedEngine(new MultiAppendObserver(failing, observations::add),
                                                       registry -> {
                                                       });
            TaggedEventMessage<?> event =
                    new GenericTaggedEventMessage<>(EventTestUtils.createEvent(0), Set.of(COURSE));

            // when
            Throwable failure = commit(engine, AppendCondition.none(), event);

            // then the events are stored, yet the append looks failed and the second observer saw nothing
            assertThat(failure).hasRootCauseInstanceOf(AssertionError.class);
            assertThat(observations).isEmpty();
            assertThat(engine.source(SourcingCondition.conditionFor(EventCriteria.havingTags(COURSE)), null)
                             .reduce(0, (count, entry) -> event.event().identifier().equals(entry.message().identifier()) ? count + 1 : count)
                             .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                             .join()).isEqualTo(1);
        }
    }

    @Nested
    class DecorationOrder {

        @Test
        void theTracingSpanIsStillOpenWhenTheObserverIsCalled() {
            // given
            TestSpanFactory spanFactory = new TestSpanFactory();
            List<Boolean> spanOpen = new CopyOnWriteArrayList<>();
            EventStorageEngine engine = observedEngine(observation -> {
                try {
                    spanFactory.verifySpanActive("EventStorageEngine.appendTransaction");
                    spanOpen.add(true);
                } catch (AssertionError notActive) {
                    spanOpen.add(false);
                }
            }, registry -> registry.registerComponent(SpanFactory.class, config -> spanFactory));

            // when
            appendTaggedEvent(engine, AppendCondition.none());

            // then
            assertThat(engine.getClass().getSimpleName()).isEqualTo("TracingEventStorageEngine");
            assertThat(spanOpen).containsExactly(true);
        }
    }

    @Nested
    class CommonTasks {

        @Test
        void countRejectionsAndMetricsPerOutcome() {
            // given
            LongAdder rejected = new LongAdder();
            Map<String, LongAdder> perOutcome = new ConcurrentHashMap<>();
            AppendObserver metrics = observation -> {
                String name = switch (observation.outcome()) {
                    case Outcome.Committed committed -> "committed";
                    case Outcome.Rejected rejection -> "rejected";
                    case Outcome.Failed failed -> "failed";
                    case Outcome.RolledBack rolledBack -> "rolled-back";
                };
                perOutcome.computeIfAbsent(name, n -> new LongAdder()).increment();
                if (observation.outcome() instanceof Outcome.Rejected) {
                    rejected.increment();
                }
            };
            EventStorageEngine engine = observedEngine(metrics, registry -> {
            });

            // when
            appendTaggedEvent(engine, AppendCondition.none());
            appendTaggedEvent(engine, AppendCondition.withCriteria(EventCriteria.havingTags(COURSE)));

            // then
            assertThat(rejected.sum()).isEqualTo(1);
            assertThat(perOutcome).containsOnlyKeys("committed", "rejected");
        }

        @Test
        void conflictTagsAreOnTheRejectionForTheInMemoryEngineAndAlwaysOnTheCondition() {
            // given
            EventStorageEngine engine = observedEngine(observations::add, registry -> {
            });

            // when
            appendTaggedEvent(engine, AppendCondition.none());
            appendTaggedEvent(engine, AppendCondition.withCriteria(EventCriteria.havingTags(COURSE)));

            // then
            AppendObservation rejection = observations.get(1);
            assertThat(((Outcome.Rejected) rejection.outcome()).exception().tags()).containsExactly(COURSE);
            assertThat(rejection.condition().criteria().flatten())
                    .flatExtracting(criterion -> criterion.tags())
                    .containsExactly(COURSE);
        }

        @Test
        void aggregateBasedEnginesRejectWithoutTags() {
            // given
            AppendCondition condition = AppendCondition.withCriteria(EventCriteria.havingTags(COURSE));

            // when
            Throwable rejection = AggregateBasedEventStorageEngineUtils.translateConflictException(
                    condition.consistencyMarker(), new IllegalStateException("duplicate key"), failure -> true
            );

            // then
            assertThat(rejection).isInstanceOfSatisfying(
                    AppendEventsTransactionRejectedException.class,
                    exception -> assertThat(exception.tags()).isEmpty()
            );
        }
    }

    @Nested
    class ConflictingEvent {

        @Test
        void isUnknownWithTheDocumentedWiring() {
            // given
            EventStorageEngine engine = observedEngine(observations::add, registry -> {
            });

            // when
            appendTaggedEvent(engine, AppendCondition.none());
            appendTaggedEvent(engine, AppendCondition.withCriteria(EventCriteria.havingTags(COURSE)));

            // then
            assertThat(conflictingEventOf(observations.get(1))).isEmpty();
        }

        @Test
        void isKnownWhenConflictDiagnosingDecoratesInsideTheObserver() {
            // given
            EventStorageEngine engine = observedEngine(observations::add, registry -> registry.registerDecorator(
                    EventStorageEngine.class,
                    DecoratorOrder.MONITORING - 1,
                    (config, name, delegate) -> new ConflictDiagnosingEventStorageEngine(delegate)
            ));

            // when
            appendTaggedEvent(engine, AppendCondition.none());
            appendTaggedEvent(engine, AppendCondition.withCriteria(EventCriteria.havingTags(COURSE)));

            // then
            assertThat(conflictingEventOf(observations.get(1))).isPresent();
        }

        @Test
        void isUnknownWhenConflictDiagnosingDecoratesOutsideTheObserver() {
            // given
            EventStorageEngine engine = observedEngine(observations::add, registry -> registry.registerDecorator(
                    EventStorageEngine.class,
                    DecoratorOrder.MONITORING + 1,
                    (config, name, delegate) -> new ConflictDiagnosingEventStorageEngine(delegate)
            ));

            // when
            appendTaggedEvent(engine, AppendCondition.none());
            appendTaggedEvent(engine, AppendCondition.withCriteria(EventCriteria.havingTags(COURSE)));

            // then
            assertThat(conflictingEventOf(observations.get(1))).isEmpty();
        }
    }

    @Nested
    class ObserverError {

        @Test
        void anErrorThrownWhileReportingARejectionOnlyEndsUpSuppressed() {
            // given
            AssertionError observerError = new AssertionError("observer assertion failed");
            EventStorageEngine engine = observedEngine(observation -> {
                if (observation.outcome() instanceof Outcome.Rejected) {
                    throw observerError;
                }
            }, registry -> {
            });
            appendTaggedEvent(engine, AppendCondition.none());
            TaggedEventMessage<?> event =
                    new GenericTaggedEventMessage<>(EventTestUtils.createEvent(1), Set.of(COURSE));

            // when
            CompletableFuture<?> append = engine.appendEvents(
                    AppendCondition.withCriteria(EventCriteria.havingTags(COURSE)), null, List.of(event)
            );

            // then the caller sees the rejection, and the observer's Error only as a suppressed exception
            Throwable failure = append.handle((result, thrown) -> thrown)
                                      .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                                      .join();
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            assertThat(cause).isInstanceOf(AppendEventsTransactionRejectedException.class);
            assertThat(cause.getSuppressed()).containsExactly(observerError);
        }
    }

    private static EventStorageEngine observedEngine(
            AppendObserver observer,
            Consumer<org.axonframework.common.configuration.ComponentRegistry> extra
    ) {
        return EventSourcingConfigurer.create().componentRegistry(registry -> {
            registry.registerComponent(AppendObserver.class, config -> observer);
            extra.accept(registry);
        }).build().getComponent(EventStorageEngine.class);
    }

    private static void publish(Configuration configuration) {
        configuration.getComponent(EventStore.class)
                     .publish(null, EventTestUtils.createEvent(0))
                     .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                     .join();
    }

    @SuppressWarnings("unchecked")
    private static void appendTaggedEvent(EventStorageEngine engine, AppendCondition condition) {
        TaggedEventMessage<?> event = new GenericTaggedEventMessage<>(EventTestUtils.createEvent(0), Set.of(COURSE));
        engine.appendEvents(condition, null, List.of(event))
              .thenCompose(tx -> ((AppendTransaction<Object>) tx).commit()
                                                                  .thenCompose(((AppendTransaction<Object>) tx)::afterCommit))
              .exceptionally(failure -> null)
              .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
              .join();
    }

    @SuppressWarnings("unchecked")
    private static Throwable commit(EventStorageEngine engine, AppendCondition condition, TaggedEventMessage<?> event) {
        return engine.appendEvents(condition, null, List.of(event))
                     .thenCompose(tx -> ((AppendTransaction<Object>) tx).commit()
                                                                         .thenCompose(((AppendTransaction<Object>) tx)::afterCommit))
                     .handle((marker, failure) -> failure)
                     .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                     .join();
    }

    private static Optional<?> conflictingEventOf(AppendObservation observation) {
        assertThat(observation.outcome()).isInstanceOf(Outcome.Rejected.class);
        return ((Outcome.Rejected) observation.outcome()).exception().conflictingEvent();
    }
}
