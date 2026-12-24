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

import org.axonframework.common.annotation.Internal;
import org.axonframework.common.configuration.DecoratingComponent;
import org.axonframework.common.configuration.DecoratorOrder;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.eventsourcing.snapshot.api.SnapshotMatch;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.core.DelayedMessageStream;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.messaging.eventstreaming.StreamingCondition;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Decorator for an {@link EventStorageEngine} that adds support for the {@link SourcingStrategy.Snapshot} sourcing
 * strategy for stores that do not support this strategy natively.
 * <p>
 * When the given {@link SourcingCondition} carries a {@link SourcingStrategy.Snapshot} strategy, this decorator
 * loads the best acceptable snapshot for the strategy's queries from the given {@link SnapshotStore}, in a single
 * {@link SnapshotStore#load load} call, and prepends it as a synthetic leading message to
 * the event stream, followed by the events that occurred after the snapshot's position. If no snapshot is found, or
 * if loading fails, it falls back to full event sourcing from the beginning.
 * <p>
 * All other sourcing strategies, as well as all append and streaming operations, are delegated directly to the
 * wrapped engine.
 *
 * @author John Hendrikx
 * @since 5.1.0
 */
@Internal
public class SnapshotCapableEventStorageEngine implements EventStorageEngine {

    /**
     * The decoration order used when registering this wrapper as a decorator for {@link EventStorageEngine} components.
     *
     * @deprecated in favor of {@link DecoratorOrder#DEFAULT}
     */
    @Deprecated(since = "5.5.0")
    public static final int DECORATION_ORDER = DecoratorOrder.DEFAULT;

    private static final Logger LOGGER = LoggerFactory.getLogger(SnapshotCapableEventStorageEngine.class);

    private final EventStorageEngine delegate;
    private final SnapshotStore snapshotStore;

    /**
     * Constructs a {@code SnapshotCapableEventStorageEngine} wrapping the given {@code delegate} engine with snapshot
     * loading capability backed by the given {@code snapshotStore}.
     *
     * @param delegate      the {@link EventStorageEngine} to delegate non-snapshot operations to, cannot be
     *                      {@code null}
     * @param snapshotStore the {@link SnapshotStore} used to load snapshots, cannot be {@code null}
     */
    public SnapshotCapableEventStorageEngine(EventStorageEngine delegate, SnapshotStore snapshotStore) {
        this.delegate = Objects.requireNonNull(delegate, "The delegate parameter cannot be null.");
        this.snapshotStore = Objects.requireNonNull(snapshotStore, "The snapshotStore parameter cannot be null.");
    }

    /**
     * Returns an {@link EventStorageEngine} that supports the {@link SourcingStrategy.Snapshot} sourcing strategy,
     * given the {@code engine} to source events from and the {@code snapshotStore} holding its snapshots.
     * <p>
     * The given {@code engine} is returned as is when the given {@code snapshotStore}, once any decoration around it
     * is unwrapped through {@link DecoratingComponent}, is the {@code engine} itself. Such an engine resolves the
     * snapshot within its own {@link #source(SourcingCondition, ProcessingContext) source} call, serving the
     * snapshot and the events following it in a single round trip. Decorating it would resolve the snapshot
     * separately and pass an {@link SourcingStrategy.Absolute absolute strategy} inward, disabling that optimization.
     * <p>
     * An {@code engine} that is already decorated by this class is returned as is too, so composing twice is
     * harmless. It keeps resolving snapshots from the store it was decorated with, and the given
     * {@code snapshotStore} is ignored for it. Decorating again would put the given store in front of that one
     * instead of adding anything.
     * <p>
     * Any other {@code engine} is decorated, resolving the snapshot from the {@code snapshotStore} before sourcing
     * the events that follow it. This includes an {@code engine} that happens to implement {@link SnapshotStore}
     * itself but is not the one identified by {@code snapshotStore}: an explicitly configured, different
     * {@code SnapshotStore} always takes precedence over an engine's own, incidental snapshot support.
     *
     * @param engine        the engine to source events from
     * @param snapshotStore the store holding the snapshots of the given {@code engine}
     * @return an event storage engine supporting the snapshot sourcing strategy
     * @throws NullPointerException if the given {@code engine} or {@code snapshotStore} is {@code null}
     * @since 5.3.0
     */
    public static EventStorageEngine decorate(EventStorageEngine engine, SnapshotStore snapshotStore) {
        Objects.requireNonNull(engine, "The engine parameter cannot be null.");
        Objects.requireNonNull(snapshotStore, "The snapshotStore parameter cannot be null.");
        return DecoratingComponent.unwrapFully(snapshotStore) == engine
                || engine instanceof SnapshotCapableEventStorageEngine
                ? engine
                : new SnapshotCapableEventStorageEngine(engine, snapshotStore);
    }

    @Override
    public MessageStream<EventMessage> source(SourcingCondition condition, @Nullable ProcessingContext context) {
        if (condition.strategy() instanceof SourcingStrategy.Snapshot s) {
            return DelayedMessageStream.create(
                snapshotStore.load(s.queries(), s.aggregateBasedQuery(), s.identifier(), context)
                    .thenApply(match -> buildStream(match, condition, s.maximumPosition(), context))
                    .exceptionally(e -> {
                        LOGGER.warn("Snapshot loading failed, falling back to full reconstruction for: {} ({})", s.queries(), s.identifier(), e);

                        return source(Position.START, condition.criteria(), context);
                    })
            );
        }

        return delegate.source(condition, context);
    }

    private MessageStream<EventMessage> buildStream(
        @Nullable SnapshotMatch match,
        SourcingCondition condition,
        @Nullable Position maximumPosition,
        @Nullable ProcessingContext context
    ) {
        if (match == null || isAfter(match.snapshot().position(), maximumPosition)) {
            return source(Position.START, condition.criteria(), context);
        }

        SnapshotEventMessage message = new SnapshotEventMessage(
            match.qualifiedName(), match.snapshot(), snapshotStore.snapshotConverter()
        );
        return MessageStream.<EventMessage>just(message)
            .concatWith(source(match.snapshot().position(), condition.criteria(), context));
    }

    private static boolean isAfter(Position position, @Nullable Position maximumPosition) {
        return maximumPosition != null && !position.min(maximumPosition).equals(position);
    }

    private MessageStream<EventMessage> source(Position position, EventCriteria criteria,
                                               @Nullable ProcessingContext context) {
        return delegate.source(SourcingCondition.conditionFor(position, criteria), context);
    }

    @Override
    public CompletableFuture<AppendTransaction<?>> appendEvents(AppendCondition condition,
                                                                @Nullable ProcessingContext context,
                                                                List<TaggedEventMessage<?>> events) {
        return delegate.appendEvents(condition, context, events);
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
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeProperty("delegate", delegate);
        descriptor.describeProperty("snapshotStore", snapshotStore);
    }
}
