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

package org.axonframework.messaging.core;

import org.junit.jupiter.api.*;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.axonframework.messaging.core.MessageStreamUtils.NO_OP_CALLBACK;

/**
 * Test class validating the {@link CompletionCallbackMessageStream} through the {@link MessageStreamTest} suite.
 *
 * @author Allard Buijze
 * @author Steven van Beelen
 */
class CompletionCallbackMessageStreamTest extends MessageStreamTest<Message> {

    @Override
    protected MessageStream<Message> completedTestSubject(List<Message> messages) {
        return new CompletionCallbackMessageStream<>(MessageStream.fromIterable(messages), NO_OP_CALLBACK);
    }

    @Override
    protected MessageStream.Single<Message> completedSingleStreamTestSubject(Message message) {
        Assumptions.abort("CompletionCallbackMessageStream does not support explicit single-item streams");
        return null;
    }

    @Override
    protected MessageStream.Empty<Message> completedEmptyStreamTestSubject() {
        Assumptions.abort("CompletionCallbackMessageStream does not support explicit zero-item streams");
        return null;
    }

    @Override
    protected MessageStream<Message> failingTestSubject(List<Message> messages,
                                                        RuntimeException failure) {
        return new CompletionCallbackMessageStream<>(MessageStream.fromIterable(messages)
                                                                  .concatWith(MessageStream.failed(failure)),
                                                     NO_OP_CALLBACK);
    }

    @Override
    protected Message createRandomMessage() {
        return new GenericMessage(new MessageType("message"),
                                    "test-" + ThreadLocalRandom.current().nextInt(10000));
    }

    @Nested
    class WhenClosedByTheConsumer {

        AtomicInteger handlerCount = new AtomicInteger();

        @Test
        void withEntriesRemainingThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject =
                    MessageStream.fromIterable(List.of(createRandomMessage(), createRandomMessage()))
                                 .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.next()).isPresent();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withAllEntriesReadButNotTheEndThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject =
                    MessageStream.fromIterable(List.of(createRandomMessage(), createRandomMessage()))
                                 .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.next()).isPresent();
            assertThat(testSubject.next()).isPresent();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withTheStreamReadPastItsEndThenRunsTheHandlerOnce() {
            // given
            MessageStream<Message> testSubject =
                    MessageStream.fromIterable(List.of(createRandomMessage(), createRandomMessage()))
                                 .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.next()).isPresent();
            assertThat(testSubject.next()).isPresent();
            assertThat(testSubject.next()).isEmpty();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(1);
        }

        @Test
        void withTheLastEntryPeekedButNotReadThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject = MessageStream.fromIterable(List.of(createRandomMessage()))
                                                              .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.peek()).isPresent();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withTheLastEntryAvailableButNotReadThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject = MessageStream.fromIterable(List.of(createRandomMessage()))
                                                              .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.hasNextAvailable()).isTrue();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withTheSingleValuePeekedButNotReadThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject =
                    MessageStream.fromFuture(CompletableFuture.completedFuture(createRandomMessage()))
                                 .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.peek()).isPresent();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withTheSingleValueAvailableButNotReadThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject =
                    MessageStream.fromFuture(CompletableFuture.completedFuture(createRandomMessage()))
                                 .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.hasNextAvailable()).isTrue();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withTheSingleValueReadButNotTheEndThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject =
                    MessageStream.fromFuture(CompletableFuture.completedFuture(createRandomMessage()))
                                 .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.next()).isPresent();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withAFailedDelegateThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject =
                    MessageStream.fromFuture(CompletableFuture.<Message>failedFuture(new RuntimeException("failed")))
                                 .onComplete(handlerCount::incrementAndGet);

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }

        @Test
        void withAPendingSingleValueThenDoesNotRunTheHandler() {
            // given
            MessageStream<Message> testSubject = MessageStream.fromFuture(new CompletableFuture<Message>())
                                                              .onComplete(handlerCount::incrementAndGet);

            assertThat(testSubject.next()).isEmpty();

            // when
            testSubject.close();

            // then
            assertThat(handlerCount).hasValue(0);
        }
    }
}
