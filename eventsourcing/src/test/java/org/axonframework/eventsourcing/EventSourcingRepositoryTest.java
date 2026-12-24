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

import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.eventsourcing.eventstore.EventStoreTransaction;
import org.axonframework.eventsourcing.eventstore.SourcingCondition;
import org.axonframework.eventsourcing.handler.EntityLifecycleHandler;
import org.axonframework.eventsourcing.handler.InitializingEntityEvolver;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventstreaming.Tag;
import org.axonframework.modelling.annotation.DefaultStateRequest;
import org.axonframework.modelling.repository.EntityNotFoundException;
import org.axonframework.modelling.repository.ManagedEntity;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.*;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.eventhandling.EventTestUtils.createEvent;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Test class validating the {@link EventSourcingRepository}.
 *
 * @author Allard Buijze
 * @author John Hendrikx
 */
@ExtendWith(MockitoExtension.class)
class EventSourcingRepositoryTest {

    private static final Set<Tag> TEST_TAGS = Set.of(new Tag("aggregateId", "id"));

    private EventStore eventStore = mock();
    private EventStoreTransaction eventStoreTransaction = mock();
    private EntityLifecycleHandler<String, String> handler = mock();
    private EventSourcedEntityFactory<String, String> factory;

    private EventSourcingRepository<String, String> testSubject;
    private List<EventMessage> eventsToLoad = new ArrayList<>(List.of(createEvent(0), createEvent(1)));

    @BeforeEach
    void setUp() {
        when(eventStore.transaction(any())).thenReturn(eventStoreTransaction);

        factory = (id, event, ctx) -> {
            if (event != null) {
                return id + "(" + event.payload() + ")";
            }
            return id + "()";
        };
        testSubject = new EventSourcingRepository<>(
                String.class,
                String.class,
                handler
        );

        InitializingEntityEvolver<String, String> evolver = new InitializingEntityEvolver<>(
            (id, event, context) -> factory.create(id, event, context),
            (entity, event, context) -> entity + "-" + event.payload()
        );

        // Simulate event evolution:
        when(handler.source(eq("test"), any())).thenAnswer(invocation -> {
            if (invocation.getArgument(0) instanceof String id
                && invocation.getArgument(1) instanceof ProcessingContext pc
            ) {
                return CompletableFuture.supplyAsync(() -> {
                    String result = null;

                    for (EventMessage event : eventsToLoad) {
                        String evolved = evolver.evolve(id, result, event, pc);

                        result = evolved;
                    }

                    return result;
                });
            }

            throw new AssertionError("Unexpected invocation: " + invocation);
        });
    }

    @Test
    void loadEventSourcedEntity() {
        ProcessingContext processingContext = new StubProcessingContext();

        ManagedEntity<String, String> result = testSubject.load("test", processingContext).join();

        assertEquals("test(0)-0-1", result.entity());

        verify(handler).source("test", processingContext);
    }

    @Test
    void persistNewEntityRegistersItToListenToEvents() {
        ProcessingContext processingContext = new StubProcessingContext();

        ManagedEntity<String, String> result = testSubject.persist("id", "entity", processingContext);

        verifySubscribed(result, processingContext);

        assertEquals("entity", result.entity());
        assertEquals("id", result.identifier());
    }

    @Test
    void persistAlreadyPersistedEntityDoesNotRegisterItToListenToEvents() {
        ProcessingContext processingContext = new StubProcessingContext();

        ManagedEntity<String, String> first = testSubject.persist("id", "entity", processingContext);
        ManagedEntity<String, String> second = testSubject.persist("id", "entity", processingContext);

        assertSame(first, second);

        verifySubscribed(first, processingContext);

        assertEquals("entity", first.entity());
        assertEquals("id", first.identifier());
    }

    @Test
    void assigningEntityToOtherProcessingContextInExactFormat() throws Exception {
        ProcessingContext processingContext = new StubProcessingContext();
        ProcessingContext processingContext2 = new StubProcessingContext();

        ManagedEntity<String, String> result = testSubject.load("test", processingContext).get();

        // Attaches entity of correct internal type:
        testSubject.attach(result, processingContext2);

        verifySubscribed(result, processingContext);
        verifySubscribed(result, processingContext2);
    }

    @Test
    void assigningEntityToOtherProcessingContextInOtherFormat() throws Exception {
        ProcessingContext processingContext = new StubProcessingContext();
        ProcessingContext processingContext2 = new StubProcessingContext();

        ManagedEntity<String, String> result = testSubject.load("test", processingContext).get();

        ManagedEntity<String, String> externalManagedEntity = new ManagedEntity<>() {
            @Override
            public String identifier() {
                return result.identifier();
            }

            @Override
            public String entity() {
                return result.entity();
            }

            @Override
            public String applyStateChange(@NonNull UnaryOperator<String> change) {
                fail("This should not have been invoked");
                return "ERROR";
            }
        };

        // Attaches entity of incorrect internal type (which will then be recreated):
        ManagedEntity<String, String> internalManagedEntity = testSubject.attach(externalManagedEntity, processingContext2);

        verifySubscribed(result, processingContext);
        verifySubscribed(internalManagedEntity, processingContext2);
    }

    @Test
    void attachingAnEntityLoadedWithItsDefaultStateKeepsThatStateToTheLoadThatAskedForIt() {
        // given
        when(handler.source(eq("test"), any())).thenReturn(CompletableFuture.completedFuture(null));
        when(handler.initialize(eq("test"), any())).thenAnswer(
                call -> DefaultStateRequest.find(call.getArgument(1), String.class, "test") != null ? "default" : null
        );
        ProcessingContext processingContext = new StubProcessingContext();
        ProcessingContext otherProcessingContext = new StubProcessingContext();
        ManagedEntity<String, String> loaded = testSubject.loadOrCreate(
                "test", new DefaultStateRequest(String.class, "test").addTo(processingContext)
        ).join();
        assertEquals("default", loaded.entity());

        // when
        testSubject.attach(loaded, otherProcessingContext);

        // then
        assertEquals("default", loaded.entity());
        assertNull(testSubject.load("test", otherProcessingContext).join().entity());
    }

    @Test
    void loadOrCreateShouldLoadWhenEventsAreReturned() {
        ProcessingContext processingContext = new StubProcessingContext();

        CompletableFuture<ManagedEntity<String, String>> result =
                testSubject.load("test", processingContext);

        assertEquals("test(0)-0-1", result.join().entity());
    }

    @Test
    void loadShouldReturnNullEntityWhenNoEventsAreReturned() {
        StubProcessingContext processingContext = new StubProcessingContext();

        when(handler.source(eq("test"), eq(processingContext))).thenReturn(CompletableFuture.completedFuture(null));

        doReturn(MessageStream.empty())
                .when(eventStoreTransaction)
                .source(argThat(EventSourcingRepositoryTest::conditionPredicate), any());

        ManagedEntity<String, String> loaded = testSubject.load("test", processingContext).join();

        assertNull(loaded.entity());
    }

    @Test
    void loadOrCreateShouldReturnNoEventMessageConstructorEntityWhenNoEventsAreReturned() {
        ProcessingContext processingContext = new StubProcessingContext();

        eventsToLoad = List.of();

        when(handler.initialize("test", processingContext)).thenReturn("test()");

        ManagedEntity<String, String> loaded = testSubject.loadOrCreate("test", processingContext).join();

        assertEquals("test()", loaded.entity());
    }

    @Test
    void loadOrCreateAllowsSubsequentResolutionToObserveEntityCreatedWithinSameUnitOfWork() {
        ProcessingContext processingContext = new StubProcessingContext();
        eventsToLoad = List.of();

        when(handler.initialize("test", processingContext)).thenThrow(new EntityNotFoundException("test"));

        // Even though initialize() failed, loadOrCreate resolves normally to a ManagedEntity wrapping a null
        // entity - the wrapper itself is still subscribed for live updates, which is what allows a
        // same-unit-of-work creation to be observed by a later resolution instead of a poisoned result.
        ManagedEntity<String, String> firstResult = testSubject.loadOrCreate("test", processingContext)
                                                               .orTimeout(2, TimeUnit.SECONDS)
                                                               .join();

        assertNull(firstResult.entity());
        verifySubscribed(firstResult, processingContext);

        // Simulate a creation event being appended and applied via the onAppend callback a real
        // EntityLifecycleHandler would have registered through subscribe(...).
        firstResult.applyStateChange(current -> "test(created)");

        ManagedEntity<String, String> secondResult = testSubject.loadOrCreate("test", processingContext).join();

        assertSame(firstResult, secondResult);
        assertEquals("test(created)", secondResult.entity());
    }

    @Test
    void secondLoadOfTheSameEntityDoesNotWaitWhileTheFirstLoadIsSourcing() {
        // given - sourcing of "slow" only finishes after a second load of "slow", on another thread, has returned
        ProcessingContext processingContext = new StubProcessingContext();
        CompletableFuture<CompletableFuture<ManagedEntity<String, String>>> secondLoad = new CompletableFuture<>();
        AtomicBoolean firstSourcing = new AtomicBoolean(true);
        when(handler.source(eq("slow"), any())).thenAnswer(invocation -> {
            if (firstSourcing.getAndSet(false)) {
                Thread.ofVirtual().start(() -> secondLoad.complete(testSubject.load("slow", processingContext)));
                secondLoad.get(2, TimeUnit.SECONDS);
            }
            return CompletableFuture.completedFuture("slow(0)");
        });

        // when
        ManagedEntity<String, String> first = testSubject.load("slow", processingContext)
                                                         .orTimeout(2, TimeUnit.SECONDS)
                                                         .join();

        // then - the second load returned while the first was still sourcing, and both share one managed entity
        ManagedEntity<String, String> second = secondLoad.resultNow().orTimeout(2, TimeUnit.SECONDS).join();
        assertThat(second).isSameAs(first);
        verify(handler, times(1)).source("slow", processingContext);
    }

    @Nested
    class LoadAndLoadOrCreateWithinOneProcessingContext {

        private final ProcessingContext processingContext = new StubProcessingContext();

        @BeforeEach
        void noEventsForTheIdentifier() {
            eventsToLoad = List.of();
        }

        @Test
        void loadOrCreateAfterNotFoundLoadCreatesThroughTheLifecycleHandler() {
            // given a load reporting the entity as missing, without invoking initialize(...)
            when(handler.initialize("test", processingContext)).thenReturn("test()");

            ManagedEntity<String, String> loaded = testSubject.load("test", processingContext).join();
            assertThat(loaded.entity()).isNull();

            // when loadOrCreate follows for the same identifier in the same context
            ManagedEntity<String, String> created = testSubject.loadOrCreate("test", processingContext).join();

            // then the entity was created, on the very same managed instance the earlier load handed out
            assertThat(created.entity()).isEqualTo("test()");
            assertThat(created).isSameAs(loaded);
            assertThat(loaded.entity()).isEqualTo("test()");
        }

        @Test
        void loadOrCreateAfterNotFoundLoadReturnsSameInstanceWithNullStateWhenEntityRequiresAFirstEvent() {
            // given an entity that cannot be constructed from its identifier alone
            when(handler.initialize("test", processingContext)).thenThrow(new EntityNotFoundException("test"));

            ManagedEntity<String, String> loaded = testSubject.load("test", processingContext).join();
            assertThat(loaded.entity()).isNull();

            // when loadOrCreate follows for the same identifier in the same context
            ManagedEntity<String, String> result = testSubject.loadOrCreate("test", processingContext)
                                                              .orTimeout(2, TimeUnit.SECONDS)
                                                              .join();

            // then it resolves normally, on the same managed instance, still available for the first appended
            // event to evolve
            assertThat(result).isSameAs(loaded);
            assertThat(result.entity()).isNull();
        }

        @Test
        void loadAfterLoadOrCreateObservesTheCreatedEntity() {
            // given loadOrCreate created the entity
            when(handler.initialize("test", processingContext)).thenReturn("test()");

            ManagedEntity<String, String> created = testSubject.loadOrCreate("test", processingContext).join();

            // when load follows for the same identifier in the same context
            ManagedEntity<String, String> loaded = testSubject.load("test", processingContext).join();

            // then both calls describe the same managed entity
            assertThat(loaded).isSameAs(created);
            assertThat(loaded.entity()).isEqualTo("test()");
        }

        @Test
        void repeatedLoadOrCreateCreatesTheEntityOnlyOnce() {
            // given a first loadOrCreate creating the entity
            when(handler.initialize("test", processingContext)).thenReturn("test()");

            ManagedEntity<String, String> first = testSubject.loadOrCreate("test", processingContext).join();

            // when loadOrCreate is invoked again for the same identifier in the same context
            ManagedEntity<String, String> second = testSubject.loadOrCreate("test", processingContext).join();

            // then the cached entity is returned without creating a second instance
            assertThat(second).isSameAs(first);
            assertThat(second.entity()).isEqualTo("test()");
            verify(handler, times(1)).initialize("test", processingContext);
        }

        @Test
        void loadOfMissingEntityDoesNotInvokeTheLifecycleHandlerInitialization() {
            // when loading an identifier without events
            ManagedEntity<String, String> loaded = testSubject.load("test", processingContext).join();

            // then the managed entity holds no state and no creation was attempted
            assertThat(loaded.entity()).isNull();
            verify(handler, never()).initialize(any(), any());
        }
    }

    private void verifySubscribed(ManagedEntity<String, String> entity, ProcessingContext context) {
        ArgumentCaptor<ManagedEntity<String, String>> captor = ArgumentCaptor.captor();
        verify(handler).subscribe(captor.capture(), eq(context));
        ManagedEntity<String, String> subscribed = captor.getValue();
        String state = entity.entity();
        assertEquals(entity.identifier(), subscribed.identifier());
        assertEquals(state, subscribed.entity());

        // An event evolves the subscribed entity, which must reach the entity the caller holds.
        subscribed.applyStateChange(current -> "evolved");
        assertEquals("evolved", entity.entity());
        subscribed.applyStateChange(current -> state);
    }

    private static boolean conditionPredicate(SourcingCondition condition) {
        return condition.matches(new QualifiedName("ignored"), TEST_TAGS);
    }
}