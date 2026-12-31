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

import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageStream.Empty;
import org.axonframework.messaging.core.MessageStream.Single;
import org.axonframework.messaging.core.MessageStreamTest;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.SimpleEntry;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.junit.jupiter.api.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Test for {@link ContinuousMessageStream}.
 *
 * @author John Hendrikx
 */
public class ContinuousMessageStreamTest extends MessageStreamTest<EventMessage> {

    @Override
    protected MessageStream<EventMessage> completedTestSubject(List<EventMessage> messages) {
        AtomicBoolean called = new AtomicBoolean(false);
        return ContinuousMessageStream.async(
                () -> CompletableFuture.completedFuture(called.getAndSet(true) ? List.of() : messages),
                SimpleEntry::new,
                (ms, r) -> () -> true
        );
    }

    @Override
    protected Single<EventMessage> completedSingleStreamTestSubject(EventMessage message) {
        Assumptions.abort("doesn't support explicit single-value streams");
        return null;
    }

    @Override
    protected Empty<EventMessage> completedEmptyStreamTestSubject() {
        Assumptions.abort("doesn't support explicitly empty streams");
        return null;
    }

    @Override
    protected MessageStream<EventMessage> failingTestSubject(List<EventMessage> messages, RuntimeException failure) {
        AtomicBoolean called = new AtomicBoolean(false);
        return ContinuousMessageStream.async(
                () -> {
                    if (!called.getAndSet(true) && !messages.isEmpty()) {
                        return CompletableFuture.completedFuture(messages);
                    }
                    return CompletableFuture.failedFuture(failure);
                },
                SimpleEntry::new,
                (ms, r) -> () -> true
        );
    }

    @Override
    protected EventMessage createRandomMessage() {
        return new GenericEventMessage(new MessageType("message"), UUID.randomUUID().toString());
    }

    @Override
    protected boolean isBoundedStream() {
        return false;
    }

    @Nested
    class WhenFetcherAdvancesCursor {

        @Test
        void fetchMoreShouldAdvanceStartPositionWhenNoItemsReturned() {
            // given
            EventMessage cursorItem = new GenericEventMessage(new MessageType("cursor"), UUID.randomUUID().toString());
            List<EventMessage> capturedCursors = new ArrayList<>();
            AtomicReference<EventMessage> cursorRef = new AtomicReference<>(null);

            ContinuousMessageStream<EventMessage> stream = ContinuousMessageStream.async(
                    () -> {
                        capturedCursors.add(cursorRef.get());
                        if (capturedCursors.size() == 1) {
                            // first call: no matching items, but advance cursor
                            cursorRef.set(cursorItem);
                            return CompletableFuture.completedFuture(List.of());
                        }
                        // second call: still nothing - stream should wait
                        return CompletableFuture.completedFuture(List.of());
                    },
                    SimpleEntry::new,
                    (ms, r) -> () -> true
            );

            // when
            // both calls find no data and each independently triggers fetchMore()
            stream.peek();
            stream.peek();

            // then
            assertThat(capturedCursors).hasSize(2);
            assertThat(capturedCursors.get(0)).isNull();             // first call: cursor not yet set
            assertThat(capturedCursors.get(1)).isSameAs(cursorItem); // second call: closure advanced the cursor
        }
    }

    @Nested
    class WhenFetcherCompletesAsynchronously {

        @Test
        void peekAndNextDoNotBlockAndAvoidDuplicateFetchesWhilePending() {
            // given
            CompletableFuture<List<EventMessage>> pendingFetch = new CompletableFuture<>();
            AtomicInteger fetchCalls = new AtomicInteger();
            AtomicBoolean callbackInvoked = new AtomicBoolean();
            EventMessage expected = createRandomMessage();

            ContinuousMessageStream<EventMessage> stream = ContinuousMessageStream.async(
                    () -> {
                        fetchCalls.incrementAndGet();
                        return pendingFetch;
                    },
                    SimpleEntry::new,
                    (ms, r) -> () -> true
            );

            // when
            stream.setCallback(() -> callbackInvoked.set(true));

            // then
            assertThat(stream.peek()).isEmpty();
            assertThat(stream.hasNextAvailable()).isFalse();
            assertThat(stream.next()).isEmpty();
            assertThat(fetchCalls).hasValue(1);
            assertThat(callbackInvoked).isFalse();

            // when
            pendingFetch.complete(List.of(expected));

            // then
            assertThat(callbackInvoked).isTrue();
            assertThat(stream.peek()).isPresent()
                                     .get()
                                     .extracting(MessageStream.Entry::message)
                                     .isEqualTo(expected);
            assertThat(stream.next()).isPresent()
                                     .get()
                                     .extracting(MessageStream.Entry::message)
                                     .isEqualTo(expected);
        }

        @Test
        void emptyAsyncFetchDoesNotInvokeCallbackUnlessExternalSignalArrived() {
            // given
            CompletableFuture<List<EventMessage>> pendingFetch = new CompletableFuture<>();
            AtomicBoolean callbackInvoked = new AtomicBoolean();

            ContinuousMessageStream<EventMessage> stream = ContinuousMessageStream.async(
                    () -> pendingFetch,
                    SimpleEntry::new,
                    (ms, r) -> () -> true
            );
            stream.setCallback(() -> callbackInvoked.set(true));

            // when
            pendingFetch.complete(List.of());

            // then
            assertThat(callbackInvoked).isFalse();
            assertThat(stream.isCompleted()).isFalse();
        }

        @Test
        void externalSignalDuringInFlightEmptyFetchTriggersCallbackForRefetch() {
            // given
            CompletableFuture<List<EventMessage>> firstFetch = new CompletableFuture<>();
            EventMessage expected = createRandomMessage();
            AtomicInteger fetchCount = new AtomicInteger();
            AtomicReference<Runnable> externalTrigger = new AtomicReference<>();
            AtomicBoolean callbackInvoked = new AtomicBoolean();

            ContinuousMessageStream<EventMessage> stream = ContinuousMessageStream.async(
                    () -> fetchCount.incrementAndGet() == 1
                            ? firstFetch
                            : CompletableFuture.completedFuture(List.of(expected)),
                    SimpleEntry::new,
                    (ms, r) -> {
                        externalTrigger.set(r);
                        return () -> true;
                    }
            );
            stream.setCallback(() -> callbackInvoked.set(true));
            assertThat(fetchCount).hasValue(1);

            // when
            externalTrigger.get().run();
            assertThat(callbackInvoked).isFalse();

            firstFetch.complete(List.of());

            // then
            assertThat(callbackInvoked).isTrue();
            assertThat(stream.peek()).isPresent()
                                     .get()
                                     .extracting(MessageStream.Entry::message)
                                     .isEqualTo(expected);
            assertThat(fetchCount).hasValue(2);
        }

        @Test
        void failedAsyncFetchCompletesStreamExceptionallyAndInvokesCallback() {
            // given
            CompletableFuture<List<EventMessage>> pendingFetch = new CompletableFuture<>();
            AtomicBoolean callbackInvoked = new AtomicBoolean();
            RuntimeException failure = new RuntimeException("db failure");

            ContinuousMessageStream<EventMessage> stream = ContinuousMessageStream.async(
                    () -> pendingFetch,
                    SimpleEntry::new,
                    (ms, r) -> () -> true
            );
            stream.setCallback(() -> callbackInvoked.set(true));

            // when
            pendingFetch.completeExceptionally(failure);

            // then
            assertThat(callbackInvoked).isTrue();
            assertThat(stream.isCompleted()).isTrue();
            assertThat(stream.error()).contains(failure);
        }

        @Test
        void closingWhileFetchInFlightCancelsFetchAndIgnoresLateCompletion() {
            // given
            CompletableFuture<List<EventMessage>> pendingFetch = new CompletableFuture<>();
            AtomicInteger callbackInvocations = new AtomicInteger();
            AtomicBoolean trackerCancelled = new AtomicBoolean();

            ContinuousMessageStream<EventMessage> stream = ContinuousMessageStream.async(
                    () -> pendingFetch,
                    SimpleEntry::new,
                    (ms, r) -> () -> trackerCancelled.compareAndSet(false, true)
            );
            stream.setCallback(callbackInvocations::incrementAndGet);
            assertThat(callbackInvocations).hasValue(0);

            // when
            stream.close();

            // then
            assertThat(trackerCancelled).isTrue();
            assertThat(pendingFetch.isCancelled()).isTrue();
            assertThat(callbackInvocations).hasValue(1);
            assertThat(stream.isCompleted()).isTrue();
            assertThat(stream.error()).isEmpty();
        }

        @Test
        void asyncFetchCompletionOnBackgroundThreadWakesConsumer() throws InterruptedException {
            // given
            EventMessage expected = createRandomMessage();
            CountDownLatch callbackTriggered = new CountDownLatch(1);

            ContinuousMessageStream<EventMessage> stream = ContinuousMessageStream.async(
                    () -> CompletableFuture.supplyAsync(() -> List.of(expected)),
                    SimpleEntry::new,
                    (ms, r) -> () -> true
            );

            // when
            stream.setCallback(callbackTriggered::countDown);

            // then
            assertThat(callbackTriggered.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(stream.next())
                    .isPresent()
                    .get()
                    .extracting(MessageStream.Entry::message)
                    .isEqualTo(expected);
        }
    }

    /*
     * The new events callback is invoked by the storage engine's own threads (an event monitor or
     * a finalizer), and MessageStream requires such callbacks to be short. These tests block the
     * first fetch, standing in for a slow query or an exhausted connection pool, and check how the
     * callback behaves while that fetch is in progress.
     */
    @Nested
    class WhenFetchIsInProgress {

        private final CompletableFuture<List<EventMessage>> pendingFetch = new CompletableFuture<>();
        private final AtomicBoolean firstFetch = new AtomicBoolean(true);
        private final AtomicReference<Runnable> newEventsCallback = new AtomicReference<>();

        private ContinuousMessageStream<EventMessage> stream;

        @BeforeEach
        void setUp() {
            stream = ContinuousMessageStream.async(
                () -> firstFetch.getAndSet(false)
                        ? pendingFetch
                        : CompletableFuture.completedFuture(List.of()),
                m -> new SimpleEntry<>(m),
                (ms, callback) -> {
                    newEventsCallback.set(callback);

                    return () -> true;
                }
            );
        }

        @AfterEach
        void tearDown() {
            pendingFetch.complete(List.of());
        }

        @Test
        void newEventsCallbackReturnsWithoutWaitingForTheFetch() throws InterruptedException {
            // given
            stream.hasNextAvailable();

            // when
            Thread signaller = Thread.ofPlatform().start(newEventsCallback.get());

            // then
            assertThat(signaller.join(Duration.ofSeconds(2))).isTrue();
        }

        @Test
        void newEventsSignalledWhileFetchingStillCallBackTheConsumer() throws InterruptedException {
            // given
            CountDownLatch consumerCalledBack = new CountDownLatch(1);

            stream.setCallback(consumerCalledBack::countDown);

            // when
            Thread signaller = Thread.ofPlatform().start(newEventsCallback.get());

            assertThat(signaller.join(Duration.ofSeconds(2))).isTrue();

            pendingFetch.complete(List.of());

            // then
            assertThat(consumerCalledBack.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Nested
    class WhenCreatedWithSynchronousFetcher {

        @Test
        void synchronousFetcherDeliversMessagesAndHandlesEmptyPoll() {
            // given
            EventMessage expected = createRandomMessage();
            AtomicBoolean delivered = new AtomicBoolean(false);
            ContinuousMessageStream<EventMessage> stream = new ContinuousMessageStream<>(
                    () -> delivered.getAndSet(true) ? List.of() : List.of(expected),
                    SimpleEntry::new,
                    (ms, r) -> () -> true
            );

            // when / then
            assertThat(stream.next())
                    .isPresent()
                    .get()
                    .extracting(MessageStream.Entry::message)
                    .isEqualTo(expected);
            assertThat(stream.next()).isEmpty();
            assertThat(stream.isCompleted()).isFalse();
        }

        @Test
        void externalSignalDoesNotBlockWhileSynchronousFetcherRuns() throws InterruptedException {
            // given
            CountDownLatch fetchStarted = new CountDownLatch(1);
            CountDownLatch releaseFetch = new CountDownLatch(1);
            CountDownLatch consumerCalledBack = new CountDownLatch(1);
            AtomicBoolean firstCall = new AtomicBoolean(true);
            AtomicReference<Runnable> externalSignal = new AtomicReference<>();

            ContinuousMessageStream<EventMessage> stream = new ContinuousMessageStream<>(
                    () -> {
                        if (firstCall.getAndSet(false)) {
                            fetchStarted.countDown();
                            try {
                                releaseFetch.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        return List.of();
                    },
                    SimpleEntry::new,
                    (ms, callback) -> {
                        externalSignal.set(callback);
                        return () -> true;
                    }
            );

            Thread reader = Thread.ofPlatform().start(() -> stream.setCallback(consumerCalledBack::countDown));
            assertThat(fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();

            try {
                // when
                Thread signaller = Thread.ofPlatform().start(externalSignal.get());

                // then
                assertThat(signaller.join(Duration.ofSeconds(2))).isTrue();

                releaseFetch.countDown();
                assertThat(reader.join(Duration.ofSeconds(5))).isTrue();
                assertThat(consumerCalledBack.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                releaseFetch.countDown();
                reader.join(Duration.ofSeconds(2));
            }
        }

        @Test
        void closeDoesNotBlockWhileSynchronousFetcherRunsAndDiscardsResult() throws InterruptedException {
            // given
            EventMessage event = createRandomMessage();
            CountDownLatch fetchStarted = new CountDownLatch(1);
            CountDownLatch releaseFetch = new CountDownLatch(1);

            ContinuousMessageStream<EventMessage> stream = new ContinuousMessageStream<>(
                    () -> {
                        fetchStarted.countDown();
                        try {
                            releaseFetch.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return List.of(event);
                    },
                    SimpleEntry::new,
                    (ms, r) -> () -> true
            );

            Thread reader = Thread.ofPlatform().start(stream::peek);
            assertThat(fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();

            try {
                // when
                Thread closer = Thread.ofPlatform().start(stream::close);

                // then
                assertThat(closer.join(Duration.ofSeconds(2))).isTrue();

                releaseFetch.countDown();
                assertThat(reader.join(Duration.ofSeconds(5))).isTrue();
                assertThat(stream.isCompleted()).isTrue();
                assertThat(stream.error()).isEmpty();
                assertThat(stream.next()).isEmpty();
            } finally {
                releaseFetch.countDown();
                reader.join(Duration.ofSeconds(2));
            }
        }
    }
}
