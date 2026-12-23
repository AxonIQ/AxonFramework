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

package org.axonframework.messaging.core.retry;

import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.messaging.core.FluxUtils;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.common.util.MockException;
import org.junit.jupiter.api.*;
import reactor.test.StepVerifier;

import java.util.LinkedList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.NonNull;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AsyncRetrySchedulerTest {

    private static final MessageType TEST_TYPE = new MessageType("message");

    private AsyncRetryScheduler testSubject;
    private RetryPolicy retryPolicy;
    private ScheduledExecutorService executor;
    private AtomicReference<RetryPolicy.Outcome> policyOutcome;
    private Queue<ScheduledTask> scheduledTasks;

    @BeforeEach
    void setup() {
        policyOutcome = new AtomicReference<>(RetryPolicy.Outcome.doNotReschedule());
        scheduledTasks = new LinkedList<>();
        retryPolicy = spy(new TestRetryPolicy(policyOutcome));
        executor = mock(ScheduledExecutorService.class);
        when(executor.schedule(any(Runnable.class), anyLong(), any())).thenAnswer(
                i -> {
                    scheduledTasks.add(new ScheduledTask(i.getArgument(0), i.getArgument(1), i.getArgument(2)));
                    return null;
                }
        );
        testSubject = new AsyncRetryScheduler(retryPolicy, executor);
    }

    @Test
    void shouldReturnFailedStreamIfPolicyOutcomeIsNoRetry() {
        Message testMessage = new GenericMessage(TEST_TYPE, "stub");
        RetryScheduler.Dispatcher<Message, Message> dispatcher = mock();

        MessageStream<Message> actual =
                testSubject.scheduleRetry(testMessage, null, new MockException("Simulating exception"), dispatcher);

        assertTrue(actual.first().asCompletableFuture().isCompletedExceptionally());
        verify(dispatcher, never()).dispatch(any(), any());
        verify(executor, never()).schedule(any(Runnable.class), anyLong(), any());
    }

    @Test
    void shouldScheduleRetryIfPolicyOutcomeIsRetry() {
        Message testMessage = new GenericMessage(TEST_TYPE, "stub");
        policyOutcome.set(RetryPolicy.Outcome.rescheduleIn(1, TimeUnit.SECONDS));
        RetryScheduler.Dispatcher<Message, Message> dispatcher = mock();
        when(dispatcher.dispatch(any(), any())).thenReturn(MessageStream.empty().cast());

        MessageStream<Message> actual =
                testSubject.scheduleRetry(testMessage, null, new MockException("Simulating exception"), dispatcher);
        // make sure the policy as asked with the right details
        verify(retryPolicy).defineFor(eq(testMessage), isA(MockException.class), argThat(List::isEmpty));

        assertFalse(actual.first().asCompletableFuture().isDone());
        ScheduledTask scheduledTask = scheduledTasks.poll();
        assertNotNull(scheduledTask, "Expected task to have been scheduled");
        assertEquals(1, scheduledTask.delay);
        assertEquals(TimeUnit.SECONDS, scheduledTask.unit);

        scheduledTask.task.run();

        verify(dispatcher).dispatch(eq(testMessage), any());
        assertTrue(actual.first().asCompletableFuture().isDone());
        verifyNoMoreInteractions(retryPolicy);
    }

    @Test
    void shouldRescheduleAgainWhenRetryReturnsFailedStream() {
        Message testMessage = new GenericMessage(TEST_TYPE, "stub");
        policyOutcome.set(RetryPolicy.Outcome.rescheduleIn(1, TimeUnit.SECONDS));
        RetryScheduler.Dispatcher<Message, Message> dispatcher = mock();
        when(dispatcher.dispatch(any(), any()))
                .thenReturn(MessageStream.failed(new MockException("Repeated failure")))
                .thenReturn(MessageStream.empty().cast());

        MessageStream<Message> actual =
                testSubject.scheduleRetry(testMessage, null, new MockException("Simulating exception"), dispatcher);

        verify(retryPolicy).defineFor(eq(testMessage), isA(MockException.class), argThat(List::isEmpty));

        assertFalse(actual.first().asCompletableFuture().isDone());
        ScheduledTask scheduledTask = scheduledTasks.poll();
        assertNotNull(scheduledTask, "Expected task to have been scheduled");
        assertEquals(1, scheduledTask.delay);
        assertEquals(TimeUnit.SECONDS, scheduledTask.unit);

        scheduledTask.task.run();
        verify(retryPolicy).defineFor(eq(testMessage), isA(MockException.class), argThat(h -> h.size() == 1));

        verify(dispatcher, times(1)).dispatch(eq(testMessage), any());
        assertFalse(actual.first().asCompletableFuture().isDone());

        scheduledTasks.remove().task.run();
        assertTrue(actual.first().asCompletableFuture().isDone());
    }

    @Test
    void shouldReturnFailedStreamIfFailureIsNotFirstItemInStream() {
        Message testMessage = new GenericMessage(TEST_TYPE, "stub");
        Message responseMessage = new GenericMessage(TEST_TYPE, "OK");
        policyOutcome.set(RetryPolicy.Outcome.rescheduleIn(1, TimeUnit.SECONDS));
        RetryScheduler.Dispatcher<Message, Message> dispatcher = mock();
        when(dispatcher.dispatch(any(), any())).thenAnswer(
                i -> MessageStream.just(responseMessage)
                                  .concatWith(MessageStream.failed(new MockException("Streaming error")))
        );

        MessageStream<Message> actual =
                testSubject.scheduleRetry(testMessage, null, new MockException("Simulating exception"), dispatcher);

        assertFalse(actual.hasNextAvailable());
        verify(dispatcher, never()).dispatch(any(), any());
        scheduledTasks.remove().task.run();

        assertTrue(actual.hasNextAvailable());

        StepVerifier.create(FluxUtils.of(actual))
                    .expectNextCount(1)
                    .verifyError(MockException.class);

        // no tasks have been scheduled for this failure
        assertTrue(scheduledTasks.isEmpty());
        verify(dispatcher, times(1)).dispatch(any(), any());
    }

    @Test
    void shouldNotScheduleAnotherRetryWhenPolicyIndicatesSo() {
        Message testMessage = new GenericMessage(TEST_TYPE, "stub");
        policyOutcome.set(RetryPolicy.Outcome.rescheduleIn(1, TimeUnit.SECONDS));
        RetryScheduler.Dispatcher<Message, Message> dispatcher = mock();
        when(dispatcher.dispatch(any(), any())).thenAnswer(i -> MessageStream.failed(new MockException("Retry error")));

        MessageStream<Message> actual =
                testSubject.scheduleRetry(testMessage, null, new MockException("Simulating exception"), dispatcher);

        assertFalse(actual.first().asCompletableFuture().isDone());
        verify(dispatcher, never()).dispatch(any(), any());

        policyOutcome.set(RetryPolicy.Outcome.doNotReschedule());
        scheduledTasks.remove().task.run();

        assertTrue(actual.first().asCompletableFuture().isDone());
        assertInstanceOf(MockException.class, actual.first().asCompletableFuture().exceptionNow());
        assertEquals("Retry error", actual.first().asCompletableFuture().exceptionNow().getMessage());

        // no tasks have been scheduled for this failure
        assertTrue(scheduledTasks.isEmpty());
        verify(dispatcher, times(1)).dispatch(any(), any());
    }

    @Nested
    class ThrowingDispatcher {

        @Test
        void treatsAThrownDispatchAsAFailedStreamAndSchedulesAnotherRetry() {
            // given
            Message testMessage = new GenericMessage(TEST_TYPE, "stub");
            policyOutcome.set(RetryPolicy.Outcome.rescheduleIn(1, TimeUnit.SECONDS));
            AtomicInteger attempts = new AtomicInteger();
            RetryScheduler.Dispatcher<Message, Message> dispatcher = (message, context) -> {
                if (attempts.incrementAndGet() == 1) {
                    throw new MockException("dispatch threw");
                }
                return MessageStream.empty().cast();
            };

            // when
            MessageStream<Message> actual = testSubject.scheduleRetry(
                    testMessage, null, new MockException("Simulating exception"), dispatcher
            );
            scheduledTasks.remove().task.run();

            // then
            assertThat(actual.first().asCompletableFuture()).isNotDone();
            verify(retryPolicy).defineFor(eq(testMessage), isA(MockException.class), argThat(h -> h.size() == 1));
            scheduledTasks.remove().task.run();
            assertThat(actual.first().asCompletableFuture()).isDone();
            assertThat(actual.first().asCompletableFuture()).isNotCompletedExceptionally();
            assertThat(attempts).hasValue(2);
        }

        @Test
        void completesExceptionallyWhenAThrownDispatchExhaustsRetries() {
            // given
            Message testMessage = new GenericMessage(TEST_TYPE, "stub");
            policyOutcome.set(RetryPolicy.Outcome.rescheduleIn(1, TimeUnit.SECONDS));
            RetryScheduler.Dispatcher<Message, Message> dispatcher = (message, context) -> {
                throw new MockException("dispatch threw");
            };

            // when
            MessageStream<Message> actual = testSubject.scheduleRetry(
                    testMessage, null, new MockException("Simulating exception"), dispatcher
            );
            policyOutcome.set(RetryPolicy.Outcome.doNotReschedule());
            scheduledTasks.remove().task.run();

            // then
            assertThat(actual.first().asCompletableFuture()).isCompletedExceptionally();
            assertThat(actual.first().asCompletableFuture().exceptionNow())
                    .isInstanceOf(MockException.class)
                    .hasMessage("dispatch threw");
            assertThat(scheduledTasks).isEmpty();
        }
    }

    @Test
    void shouldDescribeItsProperties() {
        ComponentDescriptor mock = mock();
        testSubject.describeTo(mock);
        verify(mock).describeProperty("retryPolicy", retryPolicy);
        verify(mock).describeProperty("executor", executor);
    }

    @SuppressWarnings("ClassCanBeRecord") // This class is spied, so it cannot be final like a record
    private static class TestRetryPolicy implements RetryPolicy {

        private final AtomicReference<Outcome> policyOutcome;

        private TestRetryPolicy(AtomicReference<Outcome> policyOutcome) {
            this.policyOutcome = policyOutcome;
        }

        @Override
        public @NonNull Outcome defineFor(@NonNull Message message,
                                 @NonNull Throwable cause,
                                 @NonNull List<Class<? extends Throwable>[]> previousFailures) {
            return policyOutcome.get();
        }

        @Override
        public void describeTo(@NonNull ComponentDescriptor descriptor) {

        }

        @Override
        public boolean equals(Object obj) {
            if (obj == this) {
                return true;
            }
            if (obj == null || obj.getClass() != this.getClass()) {
                return false;
            }
            var that = (TestRetryPolicy) obj;
            return Objects.equals(this.policyOutcome, that.policyOutcome);
        }

        @Override
        public int hashCode() {
            return Objects.hash(policyOutcome);
        }

        @Override
        public String toString() {
            return "TestRetryPolicy[" +
                    "policyOutcome=" + policyOutcome + ']';
        }
    }

    private record ScheduledTask(Runnable task, long delay, TimeUnit unit) {

    }
}