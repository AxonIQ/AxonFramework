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

package org.axonframework.modelling.event;

import org.jspecify.annotations.NonNull;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.EventHandlingComponent;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventhandling.SimpleEventHandlingComponent;
import org.axonframework.modelling.SimpleStateManager;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.*;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test class validating the functionality of the {@link SimpleEventHandlingComponent} with command handlers that use
 * {@link StateManager}.
 */
class StatefulEventHandlingComponentTest {

    private final StateManager stateManager = SimpleStateManager
            .named("test")
            .register(String.class, Integer.class,
                      (id, ctx) -> CompletableFuture.completedFuture(Integer.parseInt(id)),
                      (id, entity, context) -> CompletableFuture.completedFuture(null));

    @Nested
    class StatefulEventHandlerTests {

        @Test
        void invokedRegisteredStatefulHandler() {
            // given
            SimpleEventHandlingComponent testSubject = SimpleEventHandlingComponent.create("test");
            AtomicBoolean invoked = new AtomicBoolean();

            testSubject.subscribe(new QualifiedName("test-event"), (event, ctx) -> {
                var state = ctx.component(StateManager.class);
                state.loadEntity(Integer.class, "42", ctx)
                     .thenAccept(result -> assertEquals(42, result))
                     .join();
                invoked.set(true);
                return MessageStream.empty().cast();
            });

            // when
            GenericEventMessage event = new GenericEventMessage(new MessageType("test-event"), "my-payload");
            testSubject.handle(event, messageProcessingContext(event)).asCompletableFuture().join();

            // then
            assertTrue(invoked.get());
        }

        @Test
        void canRegisterNonStatefulNormalHandler() {
            // given
            SimpleEventHandlingComponent testSubject = SimpleEventHandlingComponent.create("test");
            AtomicBoolean invoked = new AtomicBoolean();

            testSubject.subscribe(new QualifiedName("test-event"), (event, ctx) -> {
                invoked.set(true);
                return MessageStream.empty().cast();
            });

            // when
            GenericEventMessage event = new GenericEventMessage(new MessageType("test-event"), "my-payload");
            testSubject.handle(event, messageProcessingContext(event)).asCompletableFuture().join();

            // then
            assertTrue(invoked.get());
        }

        @Test
        void exceptionWhileHandlingEventResultsInFailedStream() {
            // given
            SimpleEventHandlingComponent testSubject = SimpleEventHandlingComponent.create("test");
            testSubject.subscribe(new QualifiedName("test-event"), (event, ctx) -> {
                throw new RuntimeException("Faking an exception");
            });

            // when / then
            GenericEventMessage event = new GenericEventMessage(new MessageType("test-event"), "my-payload");
            var stream = testSubject.handle(event, messageProcessingContext(event));

            var exception = assertThrows(CompletionException.class, () -> stream.asCompletableFuture().join());

            assertEquals("Faking an exception", exception.getCause().getMessage());
        }

        @Test
        void throwingHandlerAndHandlerReturningFailedStreamGiveTheCallerTheSameExceptionChain() {
            // given
            SimpleEventHandlingComponent thrown = SimpleEventHandlingComponent.create("thrown");
            thrown.subscribe(new QualifiedName("test-event"), (event, ctx) -> {
                throw new RuntimeException("Faking an exception");
            });
            SimpleEventHandlingComponent failed = SimpleEventHandlingComponent.create("failed");
            failed.subscribe(new QualifiedName("test-event"),
                             (event, ctx) -> MessageStream.failed(new RuntimeException("Faking an exception")));
            GenericEventMessage event = new GenericEventMessage(new MessageType("test-event"), "my-payload");

            // when
            var thrownChain = assertThrows(CompletionException.class, () -> {
                thrown.handle(event, messageProcessingContext(event)).asCompletableFuture().join();
            });
            var failedChain = assertThrows(CompletionException.class, () -> {
                failed.handle(event, messageProcessingContext(event)).asCompletableFuture().join();
            });

            // then
            assertEquals(failedChain.getMessage(), thrownChain.getMessage());
            assertEquals(failedChain.getCause().getMessage(), thrownChain.getCause().getMessage());
        }
    }

    @Nested
    class SupportedEventsTests {

        @Test
        void registeredHandlersAreListedInSupportedEvents() {
            // given
            SimpleEventHandlingComponent testSubject = SimpleEventHandlingComponent.create("test");

            testSubject.subscribe(new QualifiedName("test-event"),
                                  (event, ctx) -> MessageStream.empty().cast());
            testSubject.subscribe(new QualifiedName("test-event-2"),
                                  (event, ctx) -> MessageStream.empty().cast());

            // when
            Set<QualifiedName> supportedEvents = testSubject.supportedEvents();

            // then
            assertEquals(2, supportedEvents.size());
            assertTrue(supportedEvents.contains(new QualifiedName("test-event")));
            assertTrue(supportedEvents.contains(new QualifiedName("test-event-2")));
        }

        @Test
        void emptySupportedEventsWhenNoHandlersRegistered() {
            // given
            EventHandlingComponent testSubject = SimpleEventHandlingComponent.create("test");

            // when
            Set<QualifiedName> supportedEvents = testSubject.supportedEvents();

            // then
            assertTrue(supportedEvents.isEmpty());
        }
    }

    @Nested
    class StateManagerIntegrationTests {

        @Test
        void stateManagerIsProvidedToStatefulHandler() {
            // given
            SimpleEventHandlingComponent testSubject = SimpleEventHandlingComponent.create("test");
            AtomicBoolean stateManagerProvided = new AtomicBoolean();

            testSubject.subscribe(new QualifiedName("test-event"), (event, ctx) -> {
                var state = ctx.component(StateManager.class);
                assertSame(stateManager, state);
                stateManagerProvided.set(true);
                return MessageStream.empty().cast();
            });

            // when
            GenericEventMessage event = new GenericEventMessage(new MessageType("test-event"), "my-payload");
            testSubject.handle(event, messageProcessingContext(event)).asCompletableFuture().join();

            // then
            assertTrue(stateManagerProvided.get());
        }

        @Test
        void canLoadEntityThroughStateManager() {
            // given
            SimpleEventHandlingComponent testSubject = SimpleEventHandlingComponent.create("test");
            AtomicBoolean entityLoaded = new AtomicBoolean();

            testSubject.subscribe(new QualifiedName("test-event"), (event, ctx) -> {
                var state = ctx.component(StateManager.class);
                Integer loadedEntity = state.loadEntity(Integer.class, "123", ctx).join();
                assertEquals(123, loadedEntity);
                entityLoaded.set(true);
                return MessageStream.empty().cast();
            });

            // when
            GenericEventMessage event = new GenericEventMessage(new MessageType("test-event"), "my-payload");
            testSubject.handle(event, messageProcessingContext(event)).asCompletableFuture().join();

            // then
            assertTrue(entityLoaded.get());
        }
    }

        private @NonNull ProcessingContext messageProcessingContext(GenericEventMessage event) {
        return StubProcessingContext.withComponent(StateManager.class, stateManager).withMessage(event);
    }
}