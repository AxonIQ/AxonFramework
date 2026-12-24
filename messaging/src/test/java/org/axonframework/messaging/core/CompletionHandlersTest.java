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

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests when the {@link MessageStream#onComplete(Runnable)} and {@link MessageStream#onClose(Runnable)} handlers run,
 * and how that relates to {@link MessageStream#isCompleted()}. The handler of {@code onComplete} runs when a read
 * observed a normal end of the stream, while {@code isCompleted()} and the handler of {@code onClose} cover every
 * terminal state.
 */
class CompletionHandlersTest {

    private final AtomicInteger completeRuns = new AtomicInteger();
    private final AtomicInteger closeRuns = new AtomicInteger();

    private static Message message(String name) {
        return new GenericMessage(new MessageType(name), name);
    }

    private static MessageStream<Message> twoEntries() {
        return MessageStream.fromIterable(List.of(message("first"), message("second")));
    }

    private static void readToTheEnd(MessageStream<Message> stream) {
        while (stream.hasNextAvailable()) {
            stream.next();
        }
    }

    @Nested
    class OnOneStream {

        private final MessageStream<Message> origin = twoEntries();
        private final MessageStream<Message> completing = origin.onComplete(completeRuns::incrementAndGet);
        private final MessageStream<Message> testSubject = completing.onClose(closeRuns::incrementAndGet);

        @Test
        void shouldRunNeitherHandlerAndNotReportCompletedBeforeAnythingIsRead() {
            assertThat(completeRuns).hasValue(0);
            assertThat(closeRuns).hasValue(0);
            assertThat(origin.isCompleted()).isFalse();
            assertThat(completing.isCompleted()).isFalse();
            assertThat(testSubject.isCompleted()).isFalse();
        }

        @Test
        void shouldRunBothHandlersWhenReadToItsEnd() {
            readToTheEnd(testSubject);

            assertThat(completeRuns).hasValue(1);
            assertThat(closeRuns).hasValue(1);
            assertThat(origin.isCompleted()).isTrue();
            assertThat(completing.isCompleted()).isTrue();
            assertThat(testSubject.isCompleted()).isTrue();
        }

        @Test
        void shouldRunOnlyTheCloseHandlerWhenClosedWithAnEntryUnread() {
            testSubject.next();

            testSubject.close();

            assertThat(completeRuns).hasValue(0);
            assertThat(closeRuns).hasValue(1);
            assertThat(origin.isCompleted()).isTrue();
            assertThat(completing.isCompleted()).isTrue();
            assertThat(testSubject.isCompleted()).isTrue();
        }

        @Test
        void shouldRunOnlyTheCloseHandlerWhenClosedDirectlyAfterTheLastEntry() {
            testSubject.next();
            testSubject.next();

            testSubject.close();

            assertThat(completeRuns).hasValue(0);
            assertThat(closeRuns).hasValue(1);
            assertThat(testSubject.isCompleted()).isTrue();
        }

        @Test
        void shouldRunOnlyTheCloseHandlerWhenTheSourceFails() {
            RuntimeException failure = new RuntimeException("source failed");
            MessageStream<Message> failingOrigin = MessageStream.fromIterable(List.of(message("only")))
                                                                .concatWith(MessageStream.failed(failure));
            MessageStream<Message> failingCompleting = failingOrigin.onComplete(completeRuns::incrementAndGet);
            MessageStream<Message> failing = failingCompleting.onClose(closeRuns::incrementAndGet);

            readToTheEnd(failing);

            assertThat(completeRuns).hasValue(0);
            assertThat(closeRuns).hasValue(1);
            assertThat(failing.isCompleted()).isTrue();
            assertThat(failing.error()).contains(failure);
        }
    }

    @Nested
    class WithFirst {

        @Test
        void shouldRunTheHandlerAfterFirstButNotTheOneBeforeItWhenTheResultIsReadToItsEnd() {
            AtomicInteger before = new AtomicInteger();
            MessageStream<Message> testSubject = twoEntries().onComplete(before::incrementAndGet)
                                                             .first()
                                                             .onComplete(completeRuns::incrementAndGet);

            assertThat(testSubject.next()).isPresent();
            assertThat(completeRuns).hasValue(0);
            assertThat(testSubject.next()).isEmpty();

            assertThat(completeRuns).hasValue(1);
            assertThat(before).hasValue(0);
        }

        @Test
        void shouldRunNeitherHandlerWhenTheResultIsClosedAfterItsEntry() {
            AtomicInteger before = new AtomicInteger();
            MessageStream<Message> testSubject = twoEntries().onComplete(before::incrementAndGet)
                                                             .first()
                                                             .onComplete(completeRuns::incrementAndGet);

            assertThat(testSubject.next()).isPresent();
            testSubject.close();

            assertThat(completeRuns).hasValue(0);
            assertThat(before).hasValue(0);
        }

        @Test
        void shouldRunTheCloseHandlersOfBothStreamsWhenTheResultIsReadToItsEnd() {
            AtomicInteger before = new AtomicInteger();
            MessageStream<Message> testSubject = twoEntries().onClose(before::incrementAndGet)
                                                             .first()
                                                             .onClose(closeRuns::incrementAndGet);

            readToTheEnd(testSubject);

            assertThat(before).hasValue(1);
            assertThat(closeRuns).hasValue(1);
        }

        @Test
        void shouldRunTheHandlerBeforeFirstOfASingleStreamThatFirstReturnsUnchanged() {
            MessageStream<Message> testSubject = MessageStream.just(message("only"))
                                                              .onComplete(completeRuns::incrementAndGet)
                                                              .first();

            readToTheEnd(testSubject);

            assertThat(completeRuns).hasValue(1);
        }
    }
}
