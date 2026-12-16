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

import org.axonframework.common.FutureUtils;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.core.DelayedMessageStream;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.MessageHandlerInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.sequencing.SequencingPolicy;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.UnitOfWork;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;

/**
 * A {@link MessageHandlerInterceptor} implementation to sequence command execution.
 * <p>
 * Commands are sequenced based on a {@link SequencingPolicy} that specifies how to determine the sequence identifier
 * from the {@link CommandMessage} that is being intercepted. Commands with the same sequence identifier will be
 * executed sequentially, meaning that a command will wait for the previous command with the same identifier to complete
 * before starting execution. Commands with different sequence identifiers can be executed concurrently.
 * <p>
 * Commands for which the policy returns {@code Optional.empty()} as sequence identifier will proceed without any
 * sequencing constraints.
 * <p>
 * A command that has to wait does so without occupying a thread, and resumes on the thread that releases the lock of
 * the previous command. The exception is a {@link ProcessingContext} for which
 * {@link UnitOfWorkUtils#sameThreadProcessingRequiredFor(ProcessingContext) same-thread processing is required}: its
 * {@link UnitOfWork} blocks its own thread until the command completes, and may have started thread-bound resources,
 * such as a transaction, on it. Resuming on the thread of the previous command would invoke the handler outside of
 * those resources. A waiting command in this situation therefore waits on its own thread, which is interruptible, and
 * invokes the handler there once it is its turn.
 *
 * @param <M> the {@code CommandMessage} type this interceptor can process
 * @author Jakob Hatzl
 * @author Steven van Beelen
 * @since 5.0.3
 */
public class CommandSequencingInterceptor<M extends CommandMessage> implements MessageHandlerInterceptor<M> {

    private static final Logger logger = LoggerFactory.getLogger(CommandSequencingInterceptor.class);

    private final SequencingPolicy<? super CommandMessage> sequencingPolicy;
    private final ConcurrentMap<Object, CompletableFuture<Void>> inProgress;

    /**
     * Construct a {@code CommandSequencingInterceptor} that sequences command execution based on the supplied
     * {@link SequencingPolicy}.
     *
     * @param sequencingPolicy the {@link SequencingPolicy} to apply for retrieving the sequence identifier from the
     *                         {@link CommandMessage}
     */
    public CommandSequencingInterceptor(SequencingPolicy<? super CommandMessage> sequencingPolicy) {
        Objects.requireNonNull(sequencingPolicy, "The sequencingPolicy must not be null");
        this.sequencingPolicy = sequencingPolicy;
        this.inProgress = new ConcurrentHashMap<>();
    }

    @Override
    public MessageStream<?> interceptOnHandle(M command,
                                              ProcessingContext context,
                                              MessageHandlerInterceptorChain<M> interceptorChain) {
        Object sequenceIdentifier = sequencingPolicy.sequenceIdentifierFor(command, context)
                                                    .orElse(null);

        if (sequenceIdentifier != null) {
            // await turn to sequence command execution
            logger.debug("Sequencing command execution for [{}] in {}", sequenceIdentifier, context);

            // Create done marker for this command
            CompletableFuture<Void> currentLock = new CompletableFuture<>();
            CompletableFuture<Void> previousLock = inProgress.put(sequenceIdentifier, currentLock);

            // Automatic cleanup when current task completes
            currentLock.whenComplete((r, e) -> inProgress.remove(sequenceIdentifier, currentLock));

            // make the previous lock an empty future to complete immediately if none is present
            if (previousLock == null) {
                logger.debug("No previous command execution for [{}] in {}. Processing immediately.",
                             sequenceIdentifier,
                             context);
                previousLock = FutureUtils.emptyCompletedFuture();
            }

            return awaitPreviousAndProceed(
                    command, context, interceptorChain,
                    sequenceIdentifier, previousLock, currentLock
            );
        } else {
            logger.debug("Missing sequence identifier, skipping command execution sequencing in {}", context);
            return interceptorChain.proceed(command, context);
        }
    }

    /**
     * Awaits the {@code previousLock} before
     * {@link MessageHandlerInterceptorChain#proceed(Message, ProcessingContext) proceeding} with the given
     * {@code interceptorChain}.
     * <p>
     * A command waits without occupying a thread, unless it has to wait because
     * {@link UnitOfWorkUtils#sameThreadProcessingRequiredFor(ProcessingContext) same-thread processing is required} for
     * its {@link ProcessingContext}. In that case, it waits on its own thread.
     * <p>
     * When that wait is interrupted, the command fails without being handled, and it passes its turn on once the
     * previous command completed. It does so asynchronously, as a long run of interrupted waits would otherwise pass
     * the turn on recursively, on the stack of the thread that completes the first of them.
     */
    private MessageStream<?> awaitPreviousAndProceed(M message,
                                                     ProcessingContext context,
                                                     MessageHandlerInterceptorChain<M> interceptorChain,
                                                     Object seqId,
                                                     CompletableFuture<Void> previousLock,
                                                     CompletableFuture<Void> currentLock) {
        if (!previousLock.isDone() && UnitOfWorkUtils.sameThreadProcessingRequiredFor(context)) {
            if (logger.isDebugEnabled()) {
                logger.debug("Awaiting the previous command for [{}] on the current thread in {}, "
                                     + "since the transaction is bound to it.",
                             seqId, context);
            }

            try {
                previousLock.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                previousLock.whenCompleteAsync((result, error) -> completeProcessing(seqId, currentLock, context));
                return MessageStream.failed(e);
            } catch (ExecutionException e) {
                // The lock of a command is only ever completed normally.
                // Like the asynchronous path, proceed regardless.
                logger.debug("The previous command for [{}] completed exceptionally. Proceeding in {}.",
                             seqId, context, e);
            }
            context.doFinally(ctx -> completeProcessing(seqId, currentLock, ctx));
            return logAndProceed(message, context, interceptorChain, seqId);
        }

        return DelayedMessageStream.create(
                previousLock.handle((r, e) -> {
                    context.doFinally(ctx -> completeProcessing(seqId, currentLock, ctx));
                    return logAndProceed(message, context, interceptorChain, seqId);
                })
        );
    }

    private void completeProcessing(Object sequenceIdentifier,
                                    CompletableFuture<Void> currentLock,
                                    ProcessingContext ctx) {
        if (logger.isDebugEnabled()) {
            logger.debug("Processing command for [{}] completed in {}. Passing lock to next command.",
                         sequenceIdentifier, ctx);
        }
        currentLock.complete(null);
    }

    private MessageStream<?> logAndProceed(M message,
                                           ProcessingContext context,
                                           MessageHandlerInterceptorChain<M> interceptorChain,
                                           Object sequenceIdentifier) {
        if (logger.isDebugEnabled()) {
            logger.debug("Proceeding command execution for [{}] in {}.", sequenceIdentifier, context);
        }
        return interceptorChain.proceed(message, context);
    }
}
