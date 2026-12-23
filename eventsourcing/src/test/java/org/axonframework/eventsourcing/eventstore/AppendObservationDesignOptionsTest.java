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
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine.AppendTransaction;
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine;
import org.axonframework.eventsourcing.eventstore.tracing.TracingEventStorageEngine;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.ProcessingLifecycle;
import org.axonframework.messaging.core.unitofwork.UnitOfWork;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.Tag;
import org.axonframework.messaging.tracing.Span;
import org.axonframework.messaging.tracing.support.TestSpanFactory;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils.aUnitOfWork;

/**
 * Probes of what the places other than the PR's decorator can see of an append: the existing tracing decorator and an
 * observer written only against public {@link EventStoreTransaction} and {@link ProcessingContext} API.
 */
class AppendObservationDesignOptionsTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Tag COURSE = Tag.of("courseId", "42");
    private static final EventCriteria COURSE_CRITERIA = EventCriteria.havingTags(COURSE);

    @Nested
    class ExistingTracingDecorator {

        private final List<Span> appendSpans = new CopyOnWriteArrayList<>();
        private final TestSpanFactory spanFactory = new TestSpanFactory() {
            @Override
            public Span createInternalSpan(String operationName, @Nullable ProcessingContext context) {
                Span span = super.createInternalSpan(operationName, context);
                appendSpans.add(span);
                return span;
            }
        };

        @Test
        void appendSpanRecordsTheRejectionButCarriesNoConditionTagsOrMarker() {
            // given
            EventStorageEngine engine = new TracingEventStorageEngine(new InMemoryEventStorageEngine(), spanFactory);

            // when
            appendTaggedEvent(engine, AppendCondition.none());
            appendTaggedEvent(engine, AppendCondition.withCriteria(COURSE_CRITERIA));

            // then
            assertThat(appendSpans).hasSize(2);
            assertThat(appendSpans.get(0).toString())
                    .contains("name='EventStorageEngine.appendTransaction'", "exception=null", "attributes={}");
            assertThat(appendSpans.get(1).toString())
                    .contains("exception=" + AppendEventsTransactionRejectedException.class.getName(),
                              "attributes={}");
        }
    }

    @Nested
    class InterceptorOnPublicApi {

        private final Configuration configuration = EventSourcingConfigurer.create().build();
        private final EventStore eventStore = configuration.getComponent(EventStore.class);
        private final EventStorageEngine engine = configuration.getComponent(EventStorageEngine.class);
        private final PublicApiObserver.Observed observed = new PublicApiObserver.Observed();

        @Test
        void seesFinalConditionEventsAndMarkerAfterCommitButNoTags() {
            // given
            UnitOfWork uow = aUnitOfWork();
            uow.runOnPreInvocation(context -> {
                EventStoreTransaction transaction = observe(context);
                transaction.source(SourcingCondition.conditionFor(COURSE_CRITERIA));
            }).runOnInvocation(context -> {
                EventStoreTransaction transaction = eventStore.transaction(context);
                transaction.overrideAppendCondition(condition -> condition.replaceCriteria(COURSE_CRITERIA));
                transaction.appendEvent(EventTestUtils.createEvent(0));
            });

            // when
            uow.execute().orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).join();

            // then the override made in the handler is in the observed condition
            assertThat(observed.condition.get().criteria()).isEqualTo(COURSE_CRITERIA);
            assertThat(observed.events).hasSize(1);
            // and the events are plain EventMessages: the tags are resolved below this API
            assertThat(observed.events.getFirst()).isNotInstanceOf(TaggedEventMessage.class);
            // and whenComplete sees the marker after the commit, runOnAfterCommit sees ORIGIN
            assertThat(GlobalIndexConsistencyMarker.position(observed.markerOnComplete.get())).isEqualTo(1);
            assertThat(observed.markerOnAfterCommit.get()).isEqualTo(ConsistencyMarker.ORIGIN);
            assertThat(observed.error.get()).isNull();
        }

        @Test
        void seesTheRejectionWithTagsButWithoutTheConflictingEvent() {
            // given
            UnitOfWork uow = aUnitOfWork();
            uow.runOnPreInvocation(context -> {
                EventStoreTransaction transaction = observe(context);
                transaction.source(SourcingCondition.conditionFor(COURSE_CRITERIA));
            }).runOnInvocation(context -> {
                appendTaggedEvent(engine, AppendCondition.none());
                eventStore.transaction(context).appendEvent(EventTestUtils.createEvent(1));
            });

            // when
            Throwable failure = uow.execute().handle((result, thrown) -> thrown)
                                   .orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).join();

            // then
            assertThat(failure).hasRootCauseInstanceOf(AppendEventsTransactionRejectedException.class);
            // and onError gets the rejection wrapped, so user code has to unwrap it
            assertThat(observed.error.get()).isInstanceOf(java.util.concurrent.CompletionException.class)
                                            .cause().isInstanceOf(AppendEventsTransactionRejectedException.class);
            AppendEventsTransactionRejectedException rejection =
                    (AppendEventsTransactionRejectedException) observed.error.get().getCause();
            assertThat(rejection.tags()).containsExactly(COURSE);
            assertThat(rejection.conflictingEvent()).isEmpty();
            assertThat(observed.condition.get().criteria()).isEqualTo(COURSE_CRITERIA);
        }

        private EventStoreTransaction observe(ProcessingContext context) {
            EventStoreTransaction transaction = eventStore.transaction(context);
            PublicApiObserver.attach(context, transaction, observed);
            return transaction;
        }
    }

    /**
     * What a user can write in a command handler interceptor with public API only.
     */
    private static final class PublicApiObserver {

        private static final ProcessingLifecycle.Phase JUST_BEFORE_APPEND =
                () -> EventStoreTransaction.APPEND_EVENTS.order() - 1;

        private static final class Observed {

            private final AtomicReference<AppendCondition> condition = new AtomicReference<>();
            private final List<EventMessage> events = new CopyOnWriteArrayList<>();
            private final AtomicReference<ConsistencyMarker> markerOnComplete = new AtomicReference<>();
            private final AtomicReference<ConsistencyMarker> markerOnAfterCommit = new AtomicReference<>();
            private final AtomicReference<Throwable> error = new AtomicReference<>();
        }

        private static void attach(ProcessingContext context, EventStoreTransaction transaction, Observed observed) {
            transaction.onAppend(observed.events::add);
            context.runOn(JUST_BEFORE_APPEND, c -> transaction.overrideAppendCondition(condition -> {
                observed.condition.set(condition);
                return condition;
            }));
            context.runOnAfterCommit(c -> observed.markerOnAfterCommit.set(transaction.appendPosition()));
            context.whenComplete(c -> observed.markerOnComplete.set(transaction.appendPosition()));
            context.onError((c, phase, error) -> observed.error.set(error));
        }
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
}
