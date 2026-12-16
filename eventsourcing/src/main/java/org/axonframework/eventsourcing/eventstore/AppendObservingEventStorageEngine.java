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

import org.axonframework.common.ExceptionUtils;
import org.axonframework.common.FutureUtils;
import org.axonframework.common.configuration.DecoratingComponent;
import org.axonframework.common.configuration.DecoratorDefinition;
import org.axonframework.common.configuration.DecoratorOrder;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.eventsourcing.eventstore.AppendObservation.Outcome;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventstreaming.StreamingCondition;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Decorator for an {@link EventStorageEngine} that reports the terminal outcome of every append to an
 * {@link AppendObserver}.
 * <p>
 * An append is reported at most once: as {@link Outcome.Committed committed} once the
 * {@link AppendTransaction#afterCommit(Object) consistency marker} of the committed events is known, as
 * {@link Outcome.Rejected rejected} when an {@link AppendEventsTransactionRejectedException} anywhere in the cause
 * chain signals that its {@link AppendCondition} was violated, as {@link Outcome.Failed failed} on any other failure,
 * or as {@link Outcome.RolledBack rolled back} when the {@link AppendTransaction} is rolled back before any other
 * outcome was reported.
 * <p>
 * The decorator only observes: it returns the results and failures of the wrapped engine, and an exception thrown by
 * the {@link AppendObserver} is logged at {@code WARN} level without affecting the append. An {@link Error} thrown by
 * the observer is not caught. The observer is invoked before the stage the caller depends on completes. Read and token
 * operations are delegated as is.
 * <p>
 * Install it through {@link #decoratorDefinition()}, as shown in the {@link AppendObserver} documentation. In a Spring
 * Boot application, declare the returned {@link DecoratorDefinition} as a bean, optionally next to an
 * {@link AppendObserver} bean.
 *
 * @author Alexey Afanasyev
 * @see AppendObserver
 * @see AppendObservation
 * @since 5.5.0
 */
public final class AppendObservingEventStorageEngine implements EventStorageEngine, DecoratingComponent {

    /**
     * The order in which the {@link #decoratorDefinition() decorator definition} decorates an
     * {@link EventStorageEngine}: outside the decorator adding snapshot support and inside the tracing decorators, so a
     * traced append also covers the time spent in the {@link AppendObserver}.
     */
    public static final int DECORATION_ORDER = DecoratorOrder.DEFAULT + 100;

    private static final Logger logger = LoggerFactory.getLogger(AppendObservingEventStorageEngine.class);

    private final EventStorageEngine delegate;
    private final AppendObserver observer;

    /**
     * Constructs an {@code AppendObservingEventStorageEngine} wrapping the given {@code delegate}, reporting append
     * outcomes to the given {@code observer}.
     *
     * @param delegate the {@link EventStorageEngine} to delegate to, cannot be {@code null}
     * @param observer the {@link AppendObserver} to report append outcomes to, cannot be {@code null}
     */
    public AppendObservingEventStorageEngine(EventStorageEngine delegate, AppendObserver observer) {
        this.delegate = Objects.requireNonNull(delegate, "The delegate parameter cannot be null.");
        this.observer = Objects.requireNonNull(observer, "The observer parameter cannot be null.");
    }

    /**
     * Returns a {@link DecoratorDefinition} decorating every {@link EventStorageEngine} component with an
     * {@code AppendObservingEventStorageEngine} at {@link #DECORATION_ORDER}.
     * <p>
     * Append outcomes are reported to the {@link AppendObserver} component of the configuration, if one is registered,
     * and to a {@link LoggingAppendObserver} otherwise.
     *
     * @return a {@link DecoratorDefinition} observing the appends of every {@link EventStorageEngine} component
     */
    public static DecoratorDefinition<EventStorageEngine, AppendObservingEventStorageEngine> decoratorDefinition() {
        return DecoratorDefinition.forType(EventStorageEngine.class)
                                  .with((config, name, delegate) -> new AppendObservingEventStorageEngine(
                                          delegate,
                                          config.getOptionalComponent(AppendObserver.class)
                                                .orElseGet(LoggingAppendObserver::new)
                                  ))
                                  .order(DECORATION_ORDER);
    }

    @Override
    public CompletableFuture<AppendTransaction<?>> appendEvents(AppendCondition condition,
                                                                @Nullable ProcessingContext context,
                                                                List<TaggedEventMessage<?>> events) {
        AppendReporter reporter = new AppendReporter(condition, events, context);
        return reporter.observe(() -> delegate.appendEvents(condition, context, events))
                       .thenApply(transaction -> new ObservingAppendTransaction<>(transaction, reporter));
    }

    @Override
    public MessageStream<EventMessage> source(SourcingCondition condition, @Nullable ProcessingContext context) {
        return delegate.source(condition, context);
    }

    @Override
    public MessageStream<EventMessage> stream(StreamingCondition condition) {
        return delegate.stream(condition);
    }

    @Override
    public CompletableFuture<TrackingToken> firstToken() {
        return delegate.firstToken();
    }

    @Override
    public CompletableFuture<TrackingToken> latestToken() {
        return delegate.latestToken();
    }

    @Override
    public CompletableFuture<TrackingToken> tokenAt(Instant at) {
        return delegate.tokenAt(at);
    }

    @Override
    public Object decoratedDelegate() {
        return delegate;
    }

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeWrapperOf(delegate);
        descriptor.describeProperty("observer", observer);
    }

    /**
     * Reports the outcome of a single append to the {@link AppendObserver}, letting only the first outcome through.
     */
    private final class AppendReporter {

        private final AppendCondition condition;
        private final List<TaggedEventMessage<?>> events;
        private final @Nullable ProcessingContext context;
        private final AtomicBoolean reported = new AtomicBoolean(false);

        private AppendReporter(AppendCondition condition,
                               List<TaggedEventMessage<?>> events,
                               @Nullable ProcessingContext context) {
            this.condition = condition;
            this.events = List.copyOf(events);
            this.context = context;
        }

        private <T> CompletableFuture<T> observe(Supplier<CompletableFuture<T>> operation) {
            return observe(operation, result -> {
            });
        }

        /**
         * Invokes the given {@code operation} and reports its failure, or hands its result to {@code onSuccess}. The
         * returned future is a {@link CompletableFuture#copy() copy}, so a caller completing it early, for example
         * through a timeout, does not skip the report.
         */
        private <T> CompletableFuture<T> observe(Supplier<CompletableFuture<T>> operation, Consumer<T> onSuccess) {
            CompletableFuture<T> result;
            try {
                result = Objects.requireNonNull(operation.get(), "The EventStorageEngine returned a null future.");
            } catch (Throwable failure) {
                failed(failure);
                throw failure;
            }
            return result.whenComplete((value, failure) -> {
                if (failure != null) {
                    failed(failure);
                } else {
                    onSuccess.accept(value);
                }
            }).copy();
        }

        private void failed(Throwable failure) {
            report(ExceptionUtils.findException(failure, AppendEventsTransactionRejectedException.class)
                                 .<Outcome>map(Outcome.Rejected::new)
                                 .orElseGet(() -> new Outcome.Failed(
                                         Objects.requireNonNullElse(FutureUtils.unwrap(failure), failure)
                                 )));
        }

        private void report(Outcome outcome) {
            if (!reported.compareAndSet(false, true)) {
                return;
            }
            try {
                observer.observe(new AppendObservation(condition, events, context, outcome));
            } catch (Exception observerFailure) {
                logger.warn("AppendObserver [{}] failed; the append outcome is unaffected.",
                            observer, observerFailure);
            }
        }
    }

    /**
     * An {@link AppendTransaction} reporting the outcome of its commit, its
     * {@link AppendTransaction#afterCommit(Object) after commit} step, or its rollback.
     *
     * @param delegate the {@link AppendTransaction} to delegate to
     * @param reporter the {@link AppendReporter} to report the outcome of the append to
     * @param <R>      the type of the commit result of the wrapped transaction
     */
    private record ObservingAppendTransaction<R>(AppendTransaction<R> delegate, AppendReporter reporter)
            implements AppendTransaction<R> {

        @Override
        public CompletableFuture<R> commit() {
            return reporter.observe(delegate::commit);
        }

        @Override
        public CompletableFuture<ConsistencyMarker> afterCommit(R commitResult) {
            return reporter.observe(() -> delegate.afterCommit(commitResult),
                                    marker -> reporter.report(new Outcome.Committed(marker)));
        }

        @Override
        public void rollback() {
            try {
                delegate.rollback();
            } catch (Throwable failure) {
                reporter.failed(failure);
                throw failure;
            }
            reporter.report(new Outcome.RolledBack());
        }
    }
}
