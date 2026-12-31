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

package org.axonframework.eventsourcing.snapshot.store.tracing;

import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.conversion.Converter;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.Context;
import org.axonframework.messaging.tracing.support.TestSpanFactory;
import org.axonframework.messaging.tracing.support.TestSpanFactory.TestSpanType;
import org.axonframework.eventsourcing.eventstore.Position;
import org.axonframework.eventsourcing.snapshot.api.Snapshot;
import org.axonframework.eventsourcing.snapshot.api.SnapshotMatch;
import org.axonframework.eventsourcing.snapshot.api.SnapshotQuery;
import org.axonframework.eventsourcing.snapshot.inmemory.InMemorySnapshotStore;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.axonframework.common.FutureUtils.joinAndUnwrap;
import static org.assertj.core.api.Assertions.assertThat;

class TracingSnapshotStoreTest {

    private TestSpanFactory spanFactory;
    private RecordingSnapshotStore delegate;
    private TracingSnapshotStore testSubject;

    @BeforeEach
    void setUp() {
        spanFactory = new TestSpanFactory();
        delegate = new RecordingSnapshotStore();
        testSubject = new TracingSnapshotStore(delegate, spanFactory);
    }

    @Test
    void forwardsTheConverterOfTheDelegate() {
        JacksonConverter converter = new JacksonConverter();
        TracingSnapshotStore store = new TracingSnapshotStore(new InMemorySnapshotStore(converter), spanFactory);

        assertThat(store.converter()).isSameAs(converter);
        assertThat(testSubject.converter()).isNull();
    }

    @Nested
    class Store {

        @Test
        void opensAnInternalSpanWithQualifiedNameAndIdentifier() {
            // given
            QualifiedName name = new QualifiedName("Booking");
            delegate.storeResult = CompletableFuture.completedFuture(null);

            // when
            joinAndUnwrap(testSubject.store(name, "room-42", aSnapshot(), null));

            // then
            spanFactory.verifySpanCompleted("SnapshotStore.store Booking");
            spanFactory.verifySpanHasType("SnapshotStore.store Booking", TestSpanType.INTERNAL);
            spanFactory.verifySpanHasAttributeValue("SnapshotStore.store Booking",
                                                    "axoniq.entity.id", "room-42");
        }

        @Test
        void threadsProcessingContextToTheDelegate() {
            // given - the pc is what lets the span nest under the surrounding entity-source trace
            QualifiedName name = new QualifiedName("Booking");
            Context.ResourceKey<String> marker = Context.ResourceKey.withLabel("marker");
            StubProcessingContext context = new StubProcessingContext();
            context.putResource(marker, "store-marker");

            // when
            joinAndUnwrap(testSubject.store(name, "room-42", aSnapshot(), context));

            // then - the delegate may receive a branch of the given context, never an unrelated one
            assertThat(delegate.storeContext).isNotNull();
            assertThat(delegate.storeContext.getResource(marker)).isEqualTo("store-marker");
        }
    }

    @Nested
    class Load {

        @Test
        void opensAnInternalSpanForLoad() {
            // given
            QualifiedName name = new QualifiedName("Booking");
            delegate.loadResult = CompletableFuture.completedFuture(null);

            // when
            joinAndUnwrap(testSubject.load(List.of(query(name)), "room-42", null));

            // then
            spanFactory.verifySpanCompleted("SnapshotStore.load Booking");
            spanFactory.verifySpanHasType("SnapshotStore.load Booking", TestSpanType.INTERNAL);
        }

        @Test
        void shouldNameTheSpanAfterTheFirstQueryAndPassAllQueriesOn() {
            // given
            List<SnapshotQuery> queries =
                List.of(query(new QualifiedName("Booking")), query(new QualifiedName("Reservation")));

            // when
            joinAndUnwrap(testSubject.load(queries, "room-42", null));

            // then
            spanFactory.verifySpanCompleted("SnapshotStore.load Booking");
            assertThat(delegate.loadQueries).isEqualTo(queries);
        }

        @Test
        void shouldPassTheAggregateBasedQueryOn() {
            // given
            List<SnapshotQuery> queries = List.of(query(new QualifiedName("Booking")));
            SnapshotQuery aggregateBasedQuery = query(new QualifiedName("com.example.BookingAggregate"));

            // when
            joinAndUnwrap(testSubject.load(queries, aggregateBasedQuery, "room-42", null));

            // then
            spanFactory.verifySpanCompleted("SnapshotStore.load Booking");
            assertThat(delegate.loadQueries).isEqualTo(queries);
            assertThat(delegate.loadAggregateBasedQuery).isEqualTo(aggregateBasedQuery);
        }

        @Test
        void threadsProcessingContextToTheDelegate() {
            // given
            QualifiedName name = new QualifiedName("Booking");
            Context.ResourceKey<String> marker = Context.ResourceKey.withLabel("marker");
            StubProcessingContext context = new StubProcessingContext();
            context.putResource(marker, "load-marker");

            // when
            joinAndUnwrap(testSubject.load(List.of(query(name)), "room-42", context));

            // then - the delegate may receive a branch of the given context, never an unrelated one
            assertThat(delegate.loadContext).isNotNull();
            assertThat(delegate.loadContext.getResource(marker)).isEqualTo("load-marker");
        }
    }

    private static final class RecordingSnapshotStore implements SnapshotStore {

        private CompletableFuture<Void> storeResult = CompletableFuture.completedFuture(null);
        private CompletableFuture<@Nullable SnapshotMatch> loadResult = CompletableFuture.completedFuture(null);
        private @Nullable List<SnapshotQuery> loadQueries;
        private @Nullable SnapshotQuery loadAggregateBasedQuery;
        private @Nullable ProcessingContext storeContext;
        private @Nullable ProcessingContext loadContext;

        @Override
        public @Nullable Converter converter() {
            return null;
        }

        @Override
        public CompletableFuture<Void> store(QualifiedName qualifiedName, Object identifier, Snapshot snapshot,
                                             @Nullable ProcessingContext context) {
            this.storeContext = context;
            return storeResult;
        }

        @Override
        public CompletableFuture<@Nullable SnapshotMatch> load(List<SnapshotQuery> queries, Object identifier,
                                                               @Nullable ProcessingContext context) {
            return load(queries, null, identifier, context);
        }

        @Override
        public CompletableFuture<@Nullable SnapshotMatch> load(List<SnapshotQuery> queries,
                                                               @Nullable SnapshotQuery aggregateBasedQuery,
                                                               Object identifier,
                                                               @Nullable ProcessingContext context) {
            this.loadQueries = queries;
            this.loadAggregateBasedQuery = aggregateBasedQuery;
            this.loadContext = context;
            return loadResult;
        }

        // temporary: SnapshotStore keeps this deprecated method so Axoniq Framework keeps compiling
        @Override
        public CompletableFuture<@Nullable Snapshot> load(QualifiedName qualifiedName, Object identifier,
                                                          @Nullable ProcessingContext context) {
            this.loadContext = context;
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void describeTo(ComponentDescriptor descriptor) {
            // No-op - not required for testing
        }
    }

    private static SnapshotQuery query(QualifiedName name) {
        return new SnapshotQuery(name, Set.of("1"));
    }

    private static Snapshot aSnapshot() {
        return new Snapshot(Position.START, "1", "payload", Instant.now(), Map.of());
    }
}
