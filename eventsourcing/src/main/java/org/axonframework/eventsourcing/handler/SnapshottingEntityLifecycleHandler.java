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

package org.axonframework.eventsourcing.handler;

import org.axonframework.common.ClockUtils;
import org.axonframework.common.annotation.Internal;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.conversion.Converter;
import org.axonframework.eventsourcing.CriteriaResolver;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.eventsourcing.eventstore.EventStoreTransaction;
import org.axonframework.eventsourcing.eventstore.Position;
import org.axonframework.eventsourcing.eventstore.SnapshotEventMessage;
import org.axonframework.eventsourcing.eventstore.SourcingCondition;
import org.axonframework.eventsourcing.eventstore.SourcingStrategy;
import org.axonframework.eventsourcing.eventstore.TagResolver;
import org.axonframework.eventsourcing.snapshot.api.EvolutionResult;
import org.axonframework.eventsourcing.snapshot.api.Snapshot;
import org.axonframework.eventsourcing.snapshot.api.SnapshotPolicy;
import org.axonframework.eventsourcing.snapshot.api.SnapshotQuery;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.VersionedType;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.modelling.repository.ManagedEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

/**
 * An {@link EntityLifecycleHandler} implementation that reconstructs an entity from the
 * {@link EventStore}, using snapshots to improve efficiency when available.
 * <p>
 * When sourcing an entity, this handler will use a previously stored snapshot as a starting point
 * if one is available and compatible. If no suitable snapshot is found, the entity is reconstructed
 * by replaying its full event stream.
 * <p>
 * All events are applied in order using the configured {@link InitializingEntityEvolver} to rebuild
 * the entity's state.
 * <p>
 * After reconstruction, a new snapshot may be stored in the {@link SnapshotStore}, depending on the
 * configured {@link SnapshotPolicy}. This policy determines whether snapshot creation is desirable
 * based on the characteristics of the sourcing operation or the events encountered.
 * <p>
 * If an existing snapshot cannot be used, the handler will automatically fall back to full
 * reconstruction to ensure the entity can always be loaded.
 *
 * @param <I> the type of the entity identifier
 * @param <E> the type of the entity
 * @since 5.1.0
 * @author John Hendrikx
 */
@Internal
public class SnapshottingEntityLifecycleHandler<I, E> implements EntityLifecycleHandler<I, E> {
    private static final Logger logger = LoggerFactory.getLogger(SnapshottingEntityLifecycleHandler.class);

    private final EventStore eventStore;
    private final CriteriaResolver<I> criteriaResolver;
    private final TagResolver tagResolver;
    private final VersionedType versionedType;
    private final SnapshotPolicy snapshotPolicy;
    private final Class<?> entityType;
    private final Converter converter;
    private final InitializingEntityEvolver<I, E> evolver;
    private final SnapshotStore snapshotStore;

    /**
     * Constructs a new instance.
     *
     * @param eventStore the {@link EventStore} used to source events, cannot be {@code null}
     * @param criteriaResolver the resolver to use to create the {@link EventCriteria} for sourcing, cannot be {@code null}
     * @param tagResolver the {@link TagResolver} used to resolve the tags of events appended during the entity's
     *                    lifetime, so live updates can be filtered by the entity's {@link EventCriteria}, cannot be
     *                    {@code null}
     * @param evolver the {@link InitializingEntityEvolver} used to initialize and evolve the entity, cannot be {@code null}
     * @param snapshotPolicy the {@link SnapshotPolicy}, cannot be {@code null}
     * @param versionedType the {@link VersionedType} describing the type and version of the entity, cannot be {@code null}
     * @param converter the {@link Converter} to use to decode snapshots, cannot be {@code null}
     * @param entityType the type a snapshot should decode to, cannot be {@code null}
     * @param snapshotStore the {@link SnapshotStore} to use for storing snapshots, cannot be {@code null}
     * @throws NullPointerException when a non-null argument was {@code null}
     */
    public SnapshottingEntityLifecycleHandler(
        EventStore eventStore,
        CriteriaResolver<I> criteriaResolver,
        TagResolver tagResolver,
        InitializingEntityEvolver<I, E> evolver,
        SnapshotPolicy snapshotPolicy,
        VersionedType versionedType,
        Converter converter,
        Class<?> entityType,
        SnapshotStore snapshotStore
    ) {
        this.eventStore = Objects.requireNonNull(eventStore, "The eventStore parameter must not be null.");
        this.criteriaResolver = Objects.requireNonNull(criteriaResolver, "The criteriaResolver parameter must not be null.");
        this.tagResolver = Objects.requireNonNull(tagResolver, "The tagResolver parameter must not be null.");
        this.evolver = Objects.requireNonNull(evolver, "The evolver parameter must not be null.");
        this.snapshotPolicy = Objects.requireNonNull(snapshotPolicy, "The snapshotPolicy parameter must not be null.");
        this.versionedType = Objects.requireNonNull(versionedType, "The versionedType parameter must not be null.");
        this.converter = Objects.requireNonNull(converter, "The converter parameter must not be null.");
        this.entityType = Objects.requireNonNull(entityType, "The entityType parameter must not be null.");
        this.snapshotStore = Objects.requireNonNull(snapshotStore, "The snapshotStore parameter must not be null.");
    }

    @Override
    public E initialize(I identifier, ProcessingContext context) {
        return evolver.initialize(identifier, context);
    }

    @Override
    public void subscribe(ManagedEntity<I, E> entity, ProcessingContext context) {
        EventCriteria criteria = criteriaResolver.resolve(entity.identifier(), context);
        eventStore.transaction(context)
            .onAppend(event -> {
                if (criteria.matches(event.type().qualifiedName(), tagResolver.resolve(event, context))) {
                    entity.applyStateChange(e -> evolver.evolve(
                            entity.identifier(),
                            entity.entity(),
                            event,
                            context
                    ));
                }
            });
    }

    @Override
    public CompletableFuture<E> source(I identifier, ProcessingContext pc) {
        long startTime = System.currentTimeMillis();
        EventCriteria criteria = criteriaResolver.resolve(identifier, pc);
        EventStoreTransaction transaction = eventStore.transaction(pc);
        SourcingCondition condition = SourcingCondition.conditionFor(
            new SourcingStrategy.Snapshot(
                List.of(new SnapshotQuery(versionedType.qualifiedName(), Set.of(versionedType.version()))),
                identifier,
                null
            ),
            criteria
        );
        AtomicReference<Position> positionRef = new AtomicReference<>();
        AtomicInteger evolutionCount = new AtomicInteger();
        AtomicBoolean snapshotTriggered = new AtomicBoolean();
        MessageStream<? extends EventMessage> source = transaction.source(condition, positionRef::set);

        BiFunction<E, MessageStream.Entry<? extends EventMessage>, E> accumulator =
            (entity, entry) -> switch (entry.message()) {
                case SnapshotEventMessage sem -> convertSnapshotPayload(identifier, sem);
                case EventMessage em -> {
                    E evolvedEntity = evolver.evolve(identifier, entity, em, pc);

                    evolutionCount.incrementAndGet();

                    if (!snapshotTriggered.get() && snapshotPolicy.shouldSnapshot(em)) {
                        snapshotTriggered.set(true);
                    }

                    yield evolvedEntity;
                }
            };

        return reduce(source, accumulator, pc)
            .exceptionallyCompose(e -> switch (e) {
                case SnapshotIncompatibleException sce ->
                    reduce(transaction.source(SourcingCondition.conditionFor(Position.START, criteria), positionRef::set),
                           accumulator,
                           pc);
                default -> CompletableFuture.failedFuture(e);
            })
            .thenApply(entity -> {
                // An entity can still be absent after its events, for example when a static event sourcing handler
                // declined to create it. There is no state to snapshot then.
                if (entity == null) {
                    return null;
                }
                if (evolutionCount.get() > 0) {
                    Duration sourcingTime = Duration.ofMillis(Math.max(0, System.currentTimeMillis() - startTime));

                    // Snapshot is made when specifically triggered by an event, or based on the statistics:
                    if (snapshotTriggered.get() || snapshotPolicy.shouldSnapshot(new EvolutionResult(evolutionCount.get(), sourcingTime))) {
                        storeSnapshot(identifier, entity, positionRef.get(), pc);
                    }
                }

                return entity;
            });
    }

    private CompletableFuture<E> reduce(MessageStream<? extends EventMessage> source,
                                        BiFunction<E, MessageStream.Entry<? extends EventMessage>, E> accumulator,
                                        ProcessingContext pc) {
        return pc.requiresSameThreadInvocations()
            ? source.reduce(null, accumulator, null)
            : source.reduce(null, accumulator);
    }

    private void storeSnapshot(I identifier, E entity, Position position, ProcessingContext context) {
        Snapshot newSnapshot = new Snapshot(position, versionedType.version(), entity, ClockUtils.instant(), Map.of());

        CompletableFuture<Void> stored;
        try {
            stored = snapshotStore.store(versionedType.qualifiedName(), identifier, newSnapshot, context);
        } catch (Exception e) {
            stored = CompletableFuture.failedFuture(e);
        }

        stored.whenComplete((voidResult, ex) -> {
            if (ex != null) {
                logger.warn("Snapshotting failed for {} with identifier {}", versionedType, identifier, ex);
            }
        });
    }

    private E convertSnapshotPayload(I identifier, SnapshotEventMessage message) {
        Snapshot snapshot = message.payload();

        try {
            if (isOfOwnType(message)) {
                @SuppressWarnings("unchecked")
                E entity = (E) (entityType.isInstance(snapshot.payload())
                    ? snapshot.payload()
                    : snapshot.payload(converter.convert(snapshot.payload(), entityType)).payload()
                );

                return entity;
            }

            // A snapshot of another name or version that nothing transformed into this entity's type is unusable
            logger.info(
                "Unsupported snapshot name and/or version. Snapshot of {} for identifier {} had unsupported type: {}",
                versionedType,
                identifier,
                message.snapshotType()
            );
        }
        catch (Exception e) {
            logger.warn("Snapshot incompatible, falling back to full reconstruction for: {} ({})", versionedType, identifier, e);
        }

        throw new SnapshotIncompatibleException();
    }

    /*
     * A snapshot is only usable as-is when it has this entity's name and version.
     */
    private boolean isOfOwnType(SnapshotEventMessage message) {
        VersionedType snapshotType = message.snapshotType();

        return snapshotType.qualifiedName().equals(versionedType.qualifiedName())
            && snapshotType.version().equals(versionedType.version());
    }

    /*
     * Internal exception to signal incompatible snapshots, triggering a fallback
     * full sourcing. This exception never escapes to the callers of this class.
     */
    private static class SnapshotIncompatibleException extends RuntimeException {}

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeProperty("eventStore", eventStore);
        descriptor.describeProperty("criteriaResolver", criteriaResolver);
        descriptor.describeProperty("tagResolver", tagResolver);
        descriptor.describeProperty("evolver", evolver);
        descriptor.describeProperty("versionedType", versionedType);
        descriptor.describeProperty("entityType", entityType);
        descriptor.describeProperty("converter", converter);
        descriptor.describeProperty("snapshotPolicy", snapshotPolicy);
        descriptor.describeProperty("snapshotStore", snapshotStore);
    }
}
