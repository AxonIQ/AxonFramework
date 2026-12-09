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
 * the {@link AppendObserver} is logged at {@code WARN} level without affecting the append. The observer is invoked
 * before the stage the caller depends on completes. Read and token operations are delegated as is.
 * <p>
 * Install it through {@link #decoratorDefinition()}, which reports to the {@link AppendObserver} component, if one is
 * registered, and otherwise to a {@link LoggingAppendObserver}:
 * <pre>{@code
 * EventSourcingConfigurer.create()
 *                        .componentRegistry(registry -> registry
 *                                .registerComponent(AppendObserver.class, config -> new MyAppendObserver())
 *                                .registerDecorator(AppendObservingEventStorageEngine.decoratorDefinition()));
 * }</pre>
 * In a Spring Boot application, declare the returned {@link DecoratorDefinition} as a bean, optionally next to an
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
     * {@link EventStorageEngine}: outside the decorator adding snapshot support and inside the tracing decorators, so
     * a traced append also covers the time spent in the {@link AppendObserver}.
     */
    public static final int DECORATION_ORDER = 100;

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
     * Append outcomes are reported to the {@link AppendObserver} component of the configuration, if one is
     * registered, and to a {@link LoggingAppendObserver} otherwise.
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
        return invoke(() -> delegate.appendEvents(condition, context, events), reporter)
                .whenComplete((transaction, failure) -> {
                    if (failure != null) {
                        reporter.failed(failure);
                    }
                })
                .thenApply(transaction -> observing(transaction, reporter));
    }

    private static <R> AppendTransaction<R> observing(AppendTransaction<R> transaction, AppendReporter reporter) {
        return new ObservingAppendTransaction<>(transaction, reporter);
    }

    private static <T> CompletableFuture<T> invoke(Supplier<CompletableFuture<T>> operation,
                                                   AppendReporter reporter) {
        try {
            return Objects.requireNonNull(operation.get(), "The EventStorageEngine returned a null CompletableFuture.");
        } catch (RuntimeException failure) {
            reporter.failed(failure);
            throw failure;
        }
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

        private void failed(Throwable failure) {
            report(ExceptionUtils.findException(failure, AppendEventsTransactionRejectedException.class)
                                 .<Outcome>map(Outcome.Rejected::new)
                                 .orElseGet(() -> new Outcome.Failed(FutureUtils.unwrap(failure))));
        }

        private void committed(ConsistencyMarker marker) {
            report(new Outcome.Committed(marker));
        }

        private void rolledBack() {
            report(new Outcome.RolledBack());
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
     * @param <R> the type of the commit result of the wrapped transaction
     */
    private static final class ObservingAppendTransaction<R> implements AppendTransaction<R> {

        private final AppendTransaction<R> delegate;
        private final AppendReporter reporter;

        private ObservingAppendTransaction(AppendTransaction<R> delegate, AppendReporter reporter) {
            this.delegate = delegate;
            this.reporter = reporter;
        }

        @Override
        public CompletableFuture<R> commit() {
            return invoke(delegate::commit, reporter).whenComplete((commitResult, failure) -> {
                if (failure != null) {
                    reporter.failed(failure);
                }
            });
        }

        @Override
        public CompletableFuture<ConsistencyMarker> afterCommit(R commitResult) {
            return invoke(() -> delegate.afterCommit(commitResult), reporter).whenComplete((marker, failure) -> {
                if (failure != null) {
                    reporter.failed(failure);
                } else {
                    reporter.committed(marker);
                }
            });
        }

        @Override
        public void rollback() {
            try {
                delegate.rollback();
            } catch (RuntimeException failure) {
                reporter.failed(failure);
                throw failure;
            }
            reporter.rolledBack();
        }
    }
}
