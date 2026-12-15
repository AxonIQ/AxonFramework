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

package org.axonframework.messaging.commandhandling.interception;

import org.axonframework.common.configuration.ComponentNotFoundException;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.core.ApplicationContext;
import org.axonframework.messaging.core.DelayedMessageStream;
import org.axonframework.messaging.core.EmptyApplicationContext;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageHandlerInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.sequencing.SequencingPolicy;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.SimpleUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.core.unitofwork.TransactionalUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.transaction.Transaction;
import org.axonframework.messaging.core.unitofwork.transaction.TransactionManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.*;
import org.mockito.*;
import org.mockito.junit.jupiter.*;
import org.mockito.stubbing.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Test class validating the {@link CommandSequencingInterceptor}.
 *
 * @author Jakob Hatzl
 */
@ExtendWith(MockitoExtension.class)
class CommandSequencingInterceptorTest {

    private static final CommandMessage TEST_MESSAGE_1 = new GenericCommandMessage(new MessageType("message"),
                                                                                   "payload");
    private static final CommandMessage TEST_MESSAGE_2 = new GenericCommandMessage(new MessageType("message"),
                                                                                   "payload");
    @Mock
    private SequencingPolicy<CommandMessage> sequencingPolicy;
    @Mock
    private MessageHandlerInterceptorChain<CommandMessage> interceptorChain1;
    @Mock
    private ProcessingContext ctx1;
    @Mock
    private Message exCmd1Result;
    @Captor
    private ArgumentCaptor<Consumer<ProcessingContext>> ctx1CompletionCapture;
    @Mock
    private MessageHandlerInterceptorChain<CommandMessage> interceptorChain2;
    @Mock
    private ProcessingContext ctx2;
    @Mock
    private Message exCmd2Result;
    @Captor
    private ArgumentCaptor<Consumer<ProcessingContext>> ctx2CompletionCapture;

    private CommandSequencingInterceptor<CommandMessage> testSubject;

    @BeforeEach
    void setUp() {
        testSubject = new CommandSequencingInterceptor<>(sequencingPolicy);
    }

    @Test
    void interceptOnHandleSerializesCommandExecutionForSameSequence() throws ExecutionException, InterruptedException {
        Object exSequenceIdentifier = "sequenceIdentifier";
        ExecutorService executor = Executors.newFixedThreadPool(2);

        when(sequencingPolicy.sequenceIdentifierFor(any(), any()))
                .thenReturn(Optional.of(exSequenceIdentifier));
        when(interceptorChain1.proceed(any(), any()))
                .thenAnswer((Answer<MessageStream<? extends Message>>) invocation -> MessageStream.just(exCmd1Result));
        when(interceptorChain2.proceed(any(), any()))
                .thenAnswer((Answer<MessageStream<? extends Message>>) invocation -> MessageStream.just(exCmd2Result));

        // handle command 1
        Future<? extends MessageStream<?>> ctx1Execution =
                executor.submit(() -> testSubject.interceptOnHandle(TEST_MESSAGE_1, ctx1, interceptorChain1));

        // verify command 1 returns immediately with the result message stream not wrapped in DelayedMessageStream
        await().untilAsserted(() -> assertEquals(Future.State.SUCCESS, ctx1Execution.state()));
        MessageStream<?> cmd1ResultStream = ctx1Execution.get();
        assertFalse(cmd1ResultStream instanceof DelayedMessageStream<?>);
        assertTrue(cmd1ResultStream.hasNextAvailable());
        assertEquals(exCmd1Result, cmd1ResultStream.next().orElseThrow().message());
        // verify sequencing policy is called and capture the context completion callback
        verify(sequencingPolicy)
                .sequenceIdentifierFor(TEST_MESSAGE_1, ctx1);
        verify(ctx1)
                .doFinally(ctx1CompletionCapture.capture());
        verify(interceptorChain1)
                .proceed(TEST_MESSAGE_1, ctx1);

        // handle command 2 before releasing ctx1 lock by invoking the context completion callback
        Future<? extends MessageStream<?>> ctx2Execution =
                executor.submit(() -> testSubject.interceptOnHandle(TEST_MESSAGE_2, ctx2, interceptorChain2));

        // verify command 2 returns immediately, but with the result message stream wrapped in DelayedMessageStream
        // verify the wrapped command 2 result message stream does not have the result message available yet
        await().untilAsserted(() -> assertEquals(Future.State.SUCCESS, ctx2Execution.state()));
        MessageStream<?> cmd2ResultStream = ctx2Execution.get();
        assertInstanceOf(DelayedMessageStream.class, cmd2ResultStream);
        await()
                .pollDelay(Duration.ofSeconds(1))
                .untilAsserted(() -> assertFalse(cmd2ResultStream.hasNextAvailable()));

        // release lock of ctx1
        ctx1CompletionCapture.getValue().accept(ctx1);

        // verify the wrapped command 2 result message stream has the result available now after releasing the lock
        await()
                .untilAsserted(() -> assertTrue(cmd2ResultStream.hasNextAvailable()));
        assertEquals(exCmd2Result, cmd2ResultStream.next().orElseThrow().message());
        // verify sequencing policy is called and capture the context completion callback
        verify(sequencingPolicy)
                .sequenceIdentifierFor(TEST_MESSAGE_2, ctx2);
        verify(ctx2)
                .getResource(any());
        verify(ctx2)
                .doFinally(ctx2CompletionCapture.capture());
        verify(interceptorChain2)
                .proceed(TEST_MESSAGE_2, ctx2);

        // release lock of ctx2
        ctx2CompletionCapture.getValue().accept(ctx2);

        verifyNoMoreInteractions(sequencingPolicy, interceptorChain1, interceptorChain2, ctx1, ctx2);

        executor.shutdown();
    }

    @Test
    void interceptOnHandleDoesNotSerializeCommandExecutionForDifferentSequence()
            throws ExecutionException, InterruptedException {
        Object exSequenceIdentifier1 = "sequenceIdentifier1";
        Object exSequenceIdentifier2 = "sequenceIdentifier2";
        ExecutorService executor = Executors.newFixedThreadPool(2);

        when(sequencingPolicy.sequenceIdentifierFor(TEST_MESSAGE_1, ctx1))
                .thenReturn(Optional.of(exSequenceIdentifier1));
        when(sequencingPolicy.sequenceIdentifierFor(TEST_MESSAGE_2, ctx2))
                .thenReturn(Optional.of(exSequenceIdentifier2));
        when(interceptorChain1.proceed(any(), any()))
                .thenAnswer((Answer<MessageStream<? extends Message>>) invocation -> MessageStream.just(exCmd1Result));
        when(interceptorChain2.proceed(any(), any()))
                .thenAnswer((Answer<MessageStream<? extends Message>>) invocation -> MessageStream.just(exCmd2Result));

        // handle command 1
        Future<? extends MessageStream<?>> ctx1Execution =
                executor.submit(() -> testSubject.interceptOnHandle(TEST_MESSAGE_1, ctx1, interceptorChain1));

        // verify command 1 returns immediately with the result message stream not wrapped in DelayedMessageStream
        await().untilAsserted(() -> assertEquals(Future.State.SUCCESS, ctx1Execution.state()));
        MessageStream<?> cmd1ResultStream = ctx1Execution.get();
        assertFalse(cmd1ResultStream instanceof DelayedMessageStream<?>);
        assertTrue(cmd1ResultStream.hasNextAvailable());
        assertEquals(exCmd1Result, cmd1ResultStream.next().orElseThrow().message());
        // verify sequencing policy is called and capture the context completion callback
        verify(sequencingPolicy)
                .sequenceIdentifierFor(TEST_MESSAGE_1, ctx1);
        verify(ctx1)
                .doFinally(ctx1CompletionCapture.capture());
        verify(interceptorChain1)
                .proceed(TEST_MESSAGE_1, ctx1);

        // handle command 2
        Future<? extends MessageStream<?>> ctx2Execution =
                executor.submit(() -> testSubject.interceptOnHandle(TEST_MESSAGE_2, ctx2, interceptorChain2));

        // verify command 2 returns immediately with the result message stream not wrapped in DelayedMessageStream, despite the lock on ctx1 not yet released
        await().untilAsserted(() -> assertEquals(Future.State.SUCCESS, ctx2Execution.state()));
        MessageStream<?> cmd2ResultStream = ctx2Execution.get();
        assertFalse(cmd2ResultStream instanceof DelayedMessageStream<?>);
        assertTrue(cmd2ResultStream.hasNextAvailable());
        assertEquals(exCmd2Result, cmd2ResultStream.next().orElseThrow().message());
        // verify sequencing policy is called and capture the context completion callback
        verify(sequencingPolicy)
                .sequenceIdentifierFor(TEST_MESSAGE_2, ctx2);
        verify(ctx2)
                .doFinally(ctx2CompletionCapture.capture());
        verify(interceptorChain2)
                .proceed(TEST_MESSAGE_2, ctx2);

        // release lock of ctx1
        ctx1CompletionCapture.getValue().accept(ctx1);
        // release lock of ctx2
        ctx2CompletionCapture.getValue().accept(ctx2);

        verifyNoMoreInteractions(sequencingPolicy, interceptorChain1, interceptorChain2, ctx1, ctx2);

        executor.shutdown();
    }

    @Test
    void interceptOnHandleSkipsSerializationForEmptyIdentifier() {
        ProcessingContext testContext = new StubProcessingContext();
        MessageHandlerInterceptorChain<CommandMessage> handlerInterceptorChain = mock();

        when(sequencingPolicy.sequenceIdentifierFor(any(), any()))
                .thenReturn(Optional.empty());

        testSubject.interceptOnHandle(TEST_MESSAGE_1, testContext, handlerInterceptorChain);

        verify(sequencingPolicy).sequenceIdentifierFor(TEST_MESSAGE_1, testContext);
        verify(handlerInterceptorChain)
                .proceed(TEST_MESSAGE_1, testContext);
        verifyNoMoreInteractions(handlerInterceptorChain, sequencingPolicy);
    }

    /**
     * Validates on which thread a command that has to wait for the command in progress resumes, given a
     * {@link TransactionManager} that binds its transactions to a thread.
     */
    @Nested
    class WhenTransactionsAreBoundToAThread {

        private static final CommandMessage COMMAND = new GenericCommandMessage(new MessageType("command"), "payload");

        private ExecutorService executor;
        private ThreadBoundTransactionManager transactionManager;
        private CommandSequencingInterceptor<CommandMessage> sequencingInterceptor;

        @BeforeEach
        void setUp() {
            executor = Executors.newCachedThreadPool();
            transactionManager = new ThreadBoundTransactionManager();
            sequencingInterceptor = new CommandSequencingInterceptor<>((command, context) -> Optional.of("sequence"));
        }

        @AfterEach
        void tearDown() {
            executor.shutdownNow();
        }

        @Nested
        class WhenTheUnitOfWorkRequiresSameThreadInvocations {

            private UnitOfWorkFactory unitOfWorkFactory;

            @BeforeEach
            void setUp() {
                transactionManager.requireSameThread = true;
                unitOfWorkFactory = new TransactionalUnitOfWorkFactory(
                        transactionManager,
                        new SimpleUnitOfWorkFactory(componentsOf(transactionManager))
                );
            }

            @Test
            void waitingCommandIsHandledOnItsOwnThreadInsideItsOwnTransaction() {
                // given
                Command first = startBlockingCommand("first");
                Command second = startCommand("second");
                awaitWaiting(second);

                // when
                first.release();

                // then
                await().atMost(5, TimeUnit.SECONDS).until(() -> second.result.isDone());
                assertThat(second.result).isCompleted();
                assertThat(second.handlerThread).hasValue("second");
                assertThat(second.transactionBoundOnHandlerThread).isTrue();
                assertThat(transactionManager.committedOn).contains("second");
            }

            @Test
            void waitingCommandIsNotHandledBeforeTheCommandInProgressCompleted() {
                // given
                Command first = startBlockingCommand("first");
                Command second = startCommand("second");
                awaitWaiting(second);

                // when / then
                await().during(Duration.ofMillis(300)).untilAsserted(() -> assertThat(second.handlerThread).hasValue(null));
                first.release();
                await().atMost(5, TimeUnit.SECONDS).until(() -> second.result.isDone());
            }

            @Test
            void commandsAreHandledInTheOrderTheyArrived() {
                // given
                Command first = startBlockingCommand("first");
                Command second = startCommand("second");
                awaitWaiting(second);
                Command third = startCommand("third");
                awaitWaiting(third);

                // when
                first.release();

                // then
                await().atMost(5, TimeUnit.SECONDS).until(() -> second.result.isDone() && third.result.isDone());
                assertThat(handledOrder).containsExactly("first", "second", "third");
            }

            @Test
            void interruptedWaitFailsTheWaitingCommandWithoutLettingTheCommandBehindItOvertake() {
                // given
                Command first = startBlockingCommand("first");
                Command second = startCommand("second");
                awaitWaiting(second);
                Command third = startCommand("third");
                awaitWaiting(third);

                // when
                second.thread.interrupt();

                // then
                await().atMost(5, TimeUnit.SECONDS).until(() -> second.result.isDone());
                assertThat(second.result).isCompletedExceptionally();
                assertThat(second.handlerThread).hasValue(null);
                // the interrupt is kept for the code that called the waiting command
                assertThat(second.interruptedWhenDone).isTrue();
                // the command behind the interrupted one still waits for the command in progress
                await().during(Duration.ofMillis(300)).untilAsserted(() -> assertThat(third.handlerThread).hasValue(null));
                first.release();
                await().atMost(5, TimeUnit.SECONDS).until(() -> third.result.isDone());
                assertThat(third.result).isCompleted();
                assertThat(third.handlerThread).hasValue("third");
            }

            @Test
            void longRunOfInterruptedWaitsStillPassesTheTurnToTheCommandAfterThem() throws InterruptedException {
                // given
                CountDownLatch firstStarted = new CountDownLatch(1);
                CountDownLatch releaseFirst = new CountDownLatch(1);
                // the first command completes on a thread with a small stack, which a recursive hand-over of the
                // turn through every interrupted wait below would overflow
                Thread first = new Thread(null, () -> unitOfWorkFactory.create("first").executeWithResult(
                        context -> sequencingInterceptor.interceptOnHandle(COMMAND, context, (message, ctx) -> {
                            firstStarted.countDown();
                            awaitUninterruptibly(releaseFirst);
                            return MessageStream.empty();
                        }).first().asCompletableFuture()
                ), "first", 256 * 1024);
                first.start();
                assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
                List<Thread> interruptedWaits = new ArrayList<>();
                for (int i = 0; i < 2_000; i++) {
                    Thread waiting = Thread.ofVirtual().start(() -> unitOfWorkFactory.create().executeWithResult(
                            context -> sequencingInterceptor.interceptOnHandle(
                                    COMMAND, context, (message, ctx) -> MessageStream.empty()
                            ).first().asCompletableFuture()
                    ));
                    interruptedWaits.add(waiting);
                }
                await().atMost(10, TimeUnit.SECONDS).until(() -> interruptedWaits.stream().allMatch(
                        waiting -> waiting.getState() == Thread.State.WAITING
                ));
                for (Thread waiting : interruptedWaits) {
                    waiting.interrupt();
                    assertThat(waiting.join(Duration.ofSeconds(5))).isTrue();
                }
                Command last = startCommand("last");
                awaitWaiting(last);

                // when
                releaseFirst.countDown();

                // then
                await().atMost(5, TimeUnit.SECONDS).until(() -> last.result.isDone());
                assertThat(last.result).isCompleted();
                assertThat(last.handlerThread).hasValue("last");
            }

            @Test
            void commandIsHandledImmediatelyWhenThePreviousCommandAlreadyCompleted() {
                // given
                Command first = startCommand("first");
                await().atMost(5, TimeUnit.SECONDS).until(() -> first.result.isDone());

                // when
                Command second = startCommand("second");

                // then
                await().atMost(5, TimeUnit.SECONDS).until(() -> second.result.isDone());
                assertThat(second.result).isCompleted();
                assertThat(second.handlerThread).hasValue("second");
            }

            private Command startBlockingCommand(String name) {
                Command command = new Command(name, true);
                run(command);
                await().atMost(5, TimeUnit.SECONDS).until(() -> command.started.getCount() == 0);
                return command;
            }

            private Command startCommand(String name) {
                Command command = new Command(name, false);
                run(command);
                await().atMost(5, TimeUnit.SECONDS).until(() -> command.thread != null);
                return command;
            }

            private void run(Command command) {
                executor.submit(() -> {
                    Thread.currentThread().setName(command.name);
                    command.thread = Thread.currentThread();
                    unitOfWorkFactory.create(command.name).executeWithResult(
                            context -> sequencingInterceptor.interceptOnHandle(COMMAND, context, (message, ctx) -> {
                                handledOrder.add(command.name);
                                command.handlerThread.set(Thread.currentThread().getName());
                                command.transactionBoundOnHandlerThread = transactionManager.isBoundToCurrentThread();
                                command.started.countDown();
                                if (command.blocking) {
                                    awaitRelease(command);
                                }
                                return MessageStream.empty();
                            }).first().asCompletableFuture()
                    ).whenComplete((result, error) -> {
                        command.interruptedWhenDone = Thread.currentThread().isInterrupted();
                        if (error != null) {
                            command.result.completeExceptionally(error);
                        } else {
                            command.result.complete(null);
                        }
                    });
                });
            }

            private void awaitRelease(Command command) {
                try {
                    command.released.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            private void awaitUninterruptibly(CountDownLatch latch) {
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            private void awaitWaiting(Command command) {
                // WAITING: the thread is parked until the command in progress completes
                await().atMost(5, TimeUnit.SECONDS).until(() -> command.thread.getState() == Thread.State.WAITING);
            }
        }

        @Nested
        class WhenTheUnitOfWorkDoesNotRequireSameThreadInvocations {

            @Test
            void waitingCommandDoesNotBlockTheCallingThreadWithATransactionManagerThatDoesNotRequireIt() {
                // given
                assertWaitingCommandDoesNotBlockTheCallingThread(new TransactionalUnitOfWorkFactory(
                        transactionManager,
                        new SimpleUnitOfWorkFactory(componentsOf(transactionManager))
                ));
            }

            @Test
            void waitingCommandDoesNotBlockTheCallingThreadWithoutATransactionManager() {
                assertWaitingCommandDoesNotBlockTheCallingThread(
                        new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE)
                );
            }

            private void assertWaitingCommandDoesNotBlockTheCallingThread(UnitOfWorkFactory unitOfWorkFactory) {
                // given
                CompletableFuture<Void> firstCanComplete = new CompletableFuture<>();
                unitOfWorkFactory.create("first").executeWithResult(
                        context -> sequencingInterceptor.interceptOnHandle(
                                COMMAND, context, (message, ctx) -> MessageStream.fromFuture(
                                        firstCanComplete.thenApply(ignored -> COMMAND)
                                )
                        ).first().asCompletableFuture()
                );
                AtomicBoolean secondHandled = new AtomicBoolean(false);

                // when
                CompletableFuture<?> second = unitOfWorkFactory.create("second").executeWithResult(
                        context -> sequencingInterceptor.interceptOnHandle(COMMAND, context, (message, ctx) -> {
                            secondHandled.set(true);
                            return MessageStream.empty();
                        }).first().asCompletableFuture()
                );

                // then
                assertThat(second).isNotDone();
                assertThat(secondHandled).isFalse();
                firstCanComplete.complete(null);
                await().atMost(5, TimeUnit.SECONDS).until(second::isDone);
                assertThat(secondHandled).isTrue();
            }
        }

        private final List<String> handledOrder = new CopyOnWriteArrayList<>();

        private static ApplicationContext componentsOf(TransactionManager transactionManager) {
            return new ApplicationContext() {
                @Override
                @SuppressWarnings("unchecked")
                public <C> C component(Class<C> type, String name) {
                    if (type.equals(TransactionManager.class)) {
                        return (C) transactionManager;
                    }
                    throw new ComponentNotFoundException(type, name);
                }
            };
        }

        private static class Command {

            final String name;
            final boolean blocking;
            final CountDownLatch started = new CountDownLatch(1);
            final CountDownLatch released = new CountDownLatch(1);
            final CompletableFuture<Void> result = new CompletableFuture<>();
            final AtomicReference<String> handlerThread = new AtomicReference<>();
            volatile Thread thread;
            volatile boolean transactionBoundOnHandlerThread;
            volatile boolean interruptedWhenDone;

            Command(String name, boolean blocking) {
                this.name = name;
                this.blocking = blocking;
            }

            void release() {
                released.countDown();
            }
        }

        /**
         * A {@link TransactionManager} whose transactions are bound to the thread that started them, as JTA and JPA
         * transactions are.
         */
        private static class ThreadBoundTransactionManager implements TransactionManager {

            private final ThreadLocal<Boolean> bound = new ThreadLocal<>();
            private final List<String> committedOn = new CopyOnWriteArrayList<>();
            private volatile boolean requireSameThread;

            @Override
            public Transaction startTransaction() {
                bound.set(true);
                return new Transaction() {
                    @Override
                    public void commit() {
                        committedOn.add(Thread.currentThread().getName());
                        bound.remove();
                    }

                    @Override
                    public void rollback() {
                        bound.remove();
                    }
                };
            }

            boolean isBoundToCurrentThread() {
                return Boolean.TRUE.equals(bound.get());
            }

            @Override
            public boolean requiresSameThreadInvocations() {
                return requireSameThread;
            }
        }
    }
}
