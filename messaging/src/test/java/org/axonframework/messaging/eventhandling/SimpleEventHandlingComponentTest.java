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

package org.axonframework.messaging.eventhandling;

import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.sequencing.SequencingPolicy;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.eventhandling.replay.GenericReplayStatusChanged;
import org.axonframework.messaging.eventhandling.replay.GenericResetContext;
import org.axonframework.messaging.eventhandling.replay.ReplayStatus;
import org.axonframework.messaging.eventhandling.replay.ReplayStatusChangedHandler;
import org.axonframework.messaging.eventhandling.replay.ResetHandler;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.*;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.THROWABLE;

/**
 * Test class validating the {@link SimpleEventHandlingComponent} functionality.
 *
 * @author Mateusz Nowak
 * @since 5.0.0
 */
class SimpleEventHandlingComponentTest {

    private static final StubProcessingContext STUB_PROCESSING_CONTEXT = new StubProcessingContext();

    @Nested
    class SequencingPolicyTest {

        @Test
        void shouldApplySequencingPolicyAndReturnRequiredEventHandlerPhase() {
            // given
            var expectedIdentifier = "sequenceId";
            SequencingPolicy<EventMessage> sequencingPolicy = (event, context) -> Optional.of(expectedIdentifier);

            // when
            var component = SimpleEventHandlingComponent.create("test", sequencingPolicy);
            component.subscribe(new QualifiedName(String.class), (e, c) -> MessageStream.empty());

            // then
            var sampleEvent = EventTestUtils.asEventMessage("sample");
            assertThat(
                    component.sequenceIdentifierFor(sampleEvent, STUB_PROCESSING_CONTEXT)).isSameAs(expectedIdentifier);
        }
    }

    @Nested
    class SequenceIdentifierTest {

        @Test
        void shouldApplySequencingPolicyAndReturnRequiredEventHandlerPhase() {
            // given
            var expectedIdentifier = "sequenceId";

            // when
            var component = SimpleEventHandlingComponent.create("test", (e, ctx) -> Optional.of(expectedIdentifier));
            component.subscribe(new QualifiedName(String.class), (e, c) -> MessageStream.empty());

            // then
            var sampleEvent = EventTestUtils.asEventMessage("sample");
            assertThat(
                    component.sequenceIdentifierFor(sampleEvent, STUB_PROCESSING_CONTEXT)).isSameAs(expectedIdentifier);
        }
    }

    @Nested
    class HandlesTest {

        @Test
        void shouldRegisterEventHandlers() {
            // given
            var handler1Invoked = new AtomicBoolean();
            var handler2Invoked = new AtomicBoolean();
            var component = SimpleEventHandlingComponent.create("test")
                                                        .subscribe(new QualifiedName(String.class), (e, c) -> {
                                                            handler1Invoked.set(true);
                                                            return MessageStream.empty();
                                                        })
                                                        .subscribe(new QualifiedName(String.class), (e, c) -> {
                                                            handler2Invoked.set(true);
                                                            return MessageStream.empty();
                                                        });

            //  when
            EventMessage sampleMessage = EventTestUtils.asEventMessage("Message1");
            component.handle(sampleMessage, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(handler1Invoked).isTrue();
            assertThat(handler2Invoked).isTrue();
        }
    }

    @Nested
    class DecoratedTest {

        @Test
        void shouldDecorateEventHandlingComponent() {
            // given
            SampleDecoration component = new SampleDecoration(
                    SimpleEventHandlingComponent.create("test")
                                                .subscribe(new QualifiedName(String.class),
                                                           (e, c) -> MessageStream.empty())
            );

            // when
            EventMessage sampleMessage = EventTestUtils.asEventMessage("Message1");
            component.handle(sampleMessage, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(component.invoked).isTrue();
        }


        static class SampleDecoration extends DelegatingEventHandlingComponent {

            AtomicBoolean invoked = new AtomicBoolean();

            public SampleDecoration(@NonNull EventHandlingComponent delegate) {
                super(delegate);
            }

            @Override
            public MessageStream.@NonNull Empty<Message> handle(@NonNull EventMessage event,
                                                                @NonNull ProcessingContext context) {
                invoked.set(true);
                return super.handle(event, context);
            }
        }
    }

    @Nested
    class HandlerThrowsSynchronouslyTest {

        private final EventMessage event = EventTestUtils.asEventMessage("Message1");

        @Test
        void eventHandlerThrowIsReturnedAsFailedStream() {
            // given
            var component = SimpleEventHandlingComponent.create("test")
                                                        .subscribe(new QualifiedName(String.class), (e, c) -> {
                                                            throw new IllegalStateException("boom");
                                                        });

            // when
            var result = component.handle(event, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(result.error()).get(THROWABLE).isInstanceOf(IllegalStateException.class).hasMessage("boom");
        }

        @Test
        void eventHandlersAfterTheThrowingOneAreStillInvoked() {
            // given
            var secondInvoked = new AtomicBoolean();
            var component = SimpleEventHandlingComponent.create("test")
                                                        .subscribe(new QualifiedName(String.class), (e, c) -> {
                                                            throw new IllegalStateException("boom");
                                                        })
                                                        .subscribe(new QualifiedName(String.class), (e, c) -> {
                                                            secondInvoked.set(true);
                                                            return MessageStream.empty();
                                                        });

            // when
            var result = component.handle(event, STUB_PROCESSING_CONTEXT);

            // then - same as when the first handler returns a failed stream
            assertThat(secondInvoked).isTrue();
            assertThat(result.error()).get(THROWABLE).hasMessage("boom");
        }

        @Test
        void resetHandlerThrowIsReturnedAsFailedStream() {
            // given
            var component = SimpleEventHandlingComponent.create("test");
            component.subscribe((ResetHandler) (resetContext, context) -> {
                throw new IllegalStateException("boom");
            });

            // when
            var result = component.handle(new GenericResetContext(new MessageType(String.class), "reset-payload"),
                                          STUB_PROCESSING_CONTEXT);

            // then
            assertThat(result.error()).get(THROWABLE).isInstanceOf(IllegalStateException.class).hasMessage("boom");
        }

        @Test
        void replayStatusChangedHandlerThrowIsReturnedAsFailedStream() {
            // given
            var component = SimpleEventHandlingComponent.create("test");
            component.subscribe((ReplayStatusChangedHandler) (statusChange, context) -> {
                throw new IllegalStateException("boom");
            });

            // when
            var result = component.handle(new GenericReplayStatusChanged(ReplayStatus.REPLAY, (Object) null),
                                          STUB_PROCESSING_CONTEXT);

            // then
            assertThat(result.error()).get(THROWABLE).isInstanceOf(IllegalStateException.class).hasMessage("boom");
        }

        @Test
        void eventHandlerReturningFailedStreamBehavesTheSame() {
            // given
            var component = SimpleEventHandlingComponent.create("test")
                                                        .subscribe(new QualifiedName(String.class), (e, c) ->
                                                                MessageStream.failed(new IllegalStateException("boom")));

            // when
            var result = component.handle(event, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(result.error()).get(THROWABLE).isInstanceOf(IllegalStateException.class).hasMessage("boom");
        }
    }

    @Nested
    class ResetHandlerTest {

        @Test
        void subscribedResetHandlerIsInvoked() {
            // given
            var invocationCount = new AtomicInteger(0);
            ResetHandler resetHandler = (resetContext, context) -> {
                invocationCount.incrementAndGet();
                return MessageStream.empty();
            };

            var component = SimpleEventHandlingComponent.create("test");
            component.subscribe(resetHandler);

            // when
            var resetContext = new GenericResetContext(new MessageType(String.class), "reset-payload");
            component.handle(resetContext, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(invocationCount.get()).isEqualTo(1);
        }

        @Test
        void sameResetHandlerSubscribedTwiceIsInvokedOnlyOnce() {
            // given
            var invocationCount = new AtomicInteger(0);
            ResetHandler resetHandler = (resetContext, context) -> {
                invocationCount.incrementAndGet();
                return MessageStream.empty();
            };

            var component = SimpleEventHandlingComponent.create("test");
            component.subscribe(resetHandler);
            component.subscribe(resetHandler);

            // when
            var resetContext = new GenericResetContext(new MessageType(String.class), "reset-payload");
            component.handle(resetContext, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(invocationCount.get()).isEqualTo(1);
        }
    }

    @Nested
    class ReplayStatusChangedHandlerTest {

        @Test
        void subscribedReplayStatusChangeHandlerIsInvoked() {
            // given
            var invocationCount = new AtomicInteger(0);
            ReplayStatusChangedHandler handler = (statusChange, context) -> {
                invocationCount.incrementAndGet();
                return MessageStream.empty();
            };

            var component = SimpleEventHandlingComponent.create("test");
            component.subscribe(handler);

            // when
            var statusChange = new GenericReplayStatusChanged(ReplayStatus.REPLAY, (Object) null);
            component.handle(statusChange, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(invocationCount.get()).isEqualTo(1);
        }

        @Test
        void sameReplayStatusChangeHandlerSubscribedTwiceIsInvokedOnlyOnce() {
            // given
            var invocationCount = new AtomicInteger(0);
            ReplayStatusChangedHandler handler = (statusChange, context) -> {
                invocationCount.incrementAndGet();
                return MessageStream.empty();
            };

            var component = SimpleEventHandlingComponent.create("test");
            component.subscribe(handler);
            component.subscribe(handler);

            // when
            var statusChange = new GenericReplayStatusChanged(ReplayStatus.REPLAY, (Object) null);
            component.handle(statusChange, STUB_PROCESSING_CONTEXT);

            // then
            assertThat(invocationCount.get()).isEqualTo(1);
        }
    }
}