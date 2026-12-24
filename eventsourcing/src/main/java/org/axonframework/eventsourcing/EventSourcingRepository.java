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

package org.axonframework.eventsourcing;

import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.eventsourcing.eventstore.AnnotationBasedTagResolver;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.eventsourcing.handler.EntityLifecycleHandler;
import org.axonframework.eventsourcing.handler.InitializingEntityEvolver;
import org.axonframework.eventsourcing.handler.SimpleEntityLifecycleHandler;
import org.axonframework.messaging.core.Context.ResourceKey;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.modelling.EntityEvolver;
import org.axonframework.modelling.annotation.DefaultStateRequest;
import org.axonframework.modelling.repository.EntityNotFoundException;
import org.axonframework.modelling.repository.ManagedEntity;
import org.axonframework.modelling.repository.Repository;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static java.util.Objects.requireNonNull;

/**
 * {@link Repository} implementation which manages event-sourced entities and delegates
 * lifecycle concerns (loading, initialization, snapshot handling, and live updates)
 * to an {@link EntityLifecycleHandler}.
 * <p>
 * The repository is responsible for:
 * <ul>
 *   <li>coordinating access to managed entity instances within a processing context</li>
 *   <li>caching active entities per identifier</li>
 *   <li>delegating entity reconstruction and initialization to the lifecycle handler</li>
 *   <li>attaching entities to the lifecycle handler for live update propagation</li>
 * </ul>
 *
 * The lifecycle handler encapsulates all event-stream interpretation concerns.
 *
 * @param <ID> The type of identifier used to identify the event sourced entity.
 * @param <E>  The type of the event sourced entity to load.
 * @author Allard Buijze
 * @author Steven van Beelen
 * @author John Hendrikx
 * @since 0.1
 */
public class EventSourcingRepository<ID, E> implements Repository.LifecycleManagement<ID, E> {
    private final ResourceKey<Map<ID, CompletableFuture<EventSourcedEntity<ID, E>>>> managedEntitiesKey =
            ResourceKey.withLabel("managedEntities");

    private final Class<ID> idType;
    private final Class<E> entityType;
    private final EntityLifecycleHandler<ID, E> lifecycleHandler;

    /**
     * Initialize the repository to load events from the given {@code eventStore} using the given {@code entityEvolver} to
     * apply state transitions to the entity based on the events received, and given {@code criteriaResolver} to resolve
     * the {@link EventCriteria} of the given identifier type used to source an entity.
     * <p>
     * This constructor implicitly builds a default lifecycle handler that:
     * <ul>
     *   <li>sources events from the given event store</li>
     *   <li>uses the criteria resolver to locate the event stream</li>
     *   <li>uses the framework-default {@link AnnotationBasedTagResolver} to resolve event tags</li>
     *   <li>applies the provided entity evolver for state transitions</li>
     *   <li>initializes entities when no event stream exists</li>
     * </ul>
     * To use a custom tag resolver, construct an {@link EntityLifecycleHandler} and use
     * {@link #EventSourcingRepository(Class, Class, EntityLifecycleHandler)} instead.
     *
     * @param idType           the type of the identifier for the event sourced entity this repository serves
     * @param entityType       the type of the event sourced entity this repository serves
     * @param eventStore       the event store to load events from
     * @param entityFactory    a factory method to create new instances of the entity based on the entity's type and a
     *                         provided identifier
     * @param criteriaResolver converts the given identifier to an {@link EventCriteria} used to load a matching event
     *                         stream
     * @param entityEvolver    the function used to evolve the state of loaded entities based on events
     * @deprecated use {@link EventSourcingRepository#EventSourcingRepository(Class, Class, EntityLifecycleHandler)}
     */
    @Deprecated
    public EventSourcingRepository(Class<ID> idType,
                                   Class<E> entityType,
                                   EventStore eventStore,
                                   EventSourcedEntityFactory<ID, E> entityFactory,
                                   CriteriaResolver<ID> criteriaResolver,
                                   EntityEvolver<E> entityEvolver
    ) {
        this(
            requireNonNull(idType, "The id type must not be null."),
            requireNonNull(entityType, "The entity type must not be null."),
            new SimpleEntityLifecycleHandler<>(
                requireNonNull(eventStore, "The event store must not be null."),
                requireNonNull(criteriaResolver, "The criteria resolver must not be null."),
                new AnnotationBasedTagResolver(),
                new InitializingEntityEvolver<>(
                    requireNonNull(entityFactory, "The entity factory must not be null."),
                    requireNonNull(entityEvolver, "The entity evolver must not be null.")
                )
            )
        );
    }

    /**
     * Initialize the repository to load events from the given {@code eventStore} using the given {@code entityEvolver} to
     * apply state transitions to the entity based on the events received, and given {@code sourcingHandler} to process
     * the event stream.
     *
     * @param idType           the type of the identifier for the event sourced entity this repository serves
     * @param entityType       the type of the event sourced entity this repository serves
     * @param lifecycleHandler the {@link EntityLifecycleHandler} used to create and manage entities
     */
    public EventSourcingRepository(
        Class<ID> idType,
        Class<E> entityType,
        EntityLifecycleHandler<ID, E> lifecycleHandler
    ) {
        this.idType = requireNonNull(idType, "The id type must not be null.");
        this.entityType = requireNonNull(entityType, "The entity type must not be null.");
        this.lifecycleHandler = requireNonNull(lifecycleHandler, "The lifecycleHandler parameter must not be null.");
    }

    @Override
    public ManagedEntity<ID, E> attach(ManagedEntity<ID, E> entity,
                                       ProcessingContext processingContext) {
        var managedEntities = processingContext.computeResourceIfAbsent(managedEntitiesKey, ConcurrentHashMap::new);

        return managedEntities.computeIfAbsent(
                entity.identifier(),
                id -> {
                    EventSourcedEntity<ID, E> sourcedEntity = EventSourcedEntity.mapToEventSourcedEntity(entity);
                    updateActiveEntity(sourcedEntity, processingContext);
                    return CompletableFuture.completedFuture(sourcedEntity);
                }
        ).resultNow();
    }

    @Override
    public Class<E> entityType() {
        return entityType;
    }

    @Override
    public Class<ID> idType() {
        return idType;
    }

    @Override
    public CompletableFuture<ManagedEntity<ID, E>> load(ID identifier,
                                                        ProcessingContext context) {
        return doLoad(identifier, false, context);
    }

    @Override
    public CompletableFuture<ManagedEntity<ID, E>> loadOrCreate(ID identifier,
                                                                ProcessingContext context) {
        return doLoad(identifier, true, context);
    }

    private CompletableFuture<ManagedEntity<ID, E>> doLoad(ID identifier,
                                                           boolean create,
                                                           ProcessingContext context) {
        var managedEntities = context.computeResourceIfAbsent(managedEntitiesKey, ConcurrentHashMap::new);
        DefaultStateRequest request = create ? DefaultStateRequest.find(context, entityType, identifier) : null;
        if (request != null) {
            // The event store keeps this context and passes it to event handlers, which did not ask for the default.
            request.markHandled(context);
        }
        var start = new CompletableFuture<Void>();
        var sourcing = start.thenCompose(ignored -> lifecycleHandler.source(identifier, context))
                            .thenApply(entity -> create && entity == null
                                    ? initializeQuietly(identifier, context)
                                    : entity)
                            .thenApply(e -> new EventSourcedEntity<>(identifier, e))
                            .whenComplete((entity, exception) -> updateActiveEntity(entity, context, exception));
        var managedEntity = managedEntities.putIfAbsent(identifier, sourcing);
        if (managedEntity == null) {
            managedEntity = sourcing;
            start.complete(null);
        }
        return managedEntity.thenApply(
                entity -> {
                    if (create && entity.entity() == null) {
                        initializeIfAbsent(identifier, context, entity);
                    }
                    if (request != null) {
                        entity.provideDefaultState(() -> createDefaultState(identifier, request, context));
                        return new DefaultStateView<>(entity, request.entityType());
                    }
                    return entity;
                }
        );
    }

    @Nullable
    private E createDefaultState(ID identifier, DefaultStateRequest request, ProcessingContext context) {
        E defaultState = initializeQuietly(identifier, request.addTo(context));
        return request.entityType().isInstance(defaultState) ? defaultState : null;
    }

    /**
     * Initializes the state of the given {@code entity} through {@link #initializeQuietly}, unless it already holds
     * state.
     * <p>
     * The given {@link EventSourcedEntity} instance is kept, so callers already holding a reference to it observe the
     * initialized state as well.
     *
     * @param identifier the identifier of the entity to initialize
     * @param context    the {@link ProcessingContext} to initialize the entity in
     * @param entity     the managed entity to initialize the state of
     */
    private void initializeIfAbsent(ID identifier,
                                    ProcessingContext context,
                                    EventSourcedEntity<ID, E> entity) {
        E initialized = initializeQuietly(identifier, context);
        entity.applyStateChange(current -> current != null ? current : initialized);
    }

    /**
     * Invokes {@link EntityLifecycleHandler#initialize(Object, ProcessingContext)}, treating an
     * {@link EntityNotFoundException} as a legitimately-{@code null} entity state rather than a failure.
     * <p>
     * This allows the resulting {@link EventSourcedEntity} to still be {@link #updateActiveEntity registered and
     * subscribed} for live updates even though the entity does not exist yet: if the caller (e.g. a command handler
     * resolving an {@code @InjectEntity} parameter with create-or-update semantics) subsequently appends creation
     * events for the same identifier within the same {@link ProcessingContext}, those events are applied to this
     * entity via its subscription. Since {@link #doLoad} never lets this exception escape, the caller always
     * receives the {@link ManagedEntity} wrapper itself - whether the entity could be constructed or not is
     * reflected solely by {@link ManagedEntity#entity()} being {@code null}.
     *
     * @param identifier the identifier of the entity to initialize
     * @param context    the {@link ProcessingContext} to initialize the entity in
     * @return the initialized entity, or {@code null} when the {@code lifecycleHandler} reports the entity does not
     * exist yet
     */
    @Nullable
    private E initializeQuietly(ID identifier, ProcessingContext context) {
        try {
            return lifecycleHandler.initialize(identifier, context);
        } catch (EntityNotFoundException e) {
            return null;
        }
    }

    @Override
    public ManagedEntity<ID, E> persist(ID identifier,
                                        E entity,
                                        ProcessingContext processingContext) {
        var managedEntities = processingContext.computeResourceIfAbsent(managedEntitiesKey, ConcurrentHashMap::new);

        return managedEntities.computeIfAbsent(identifier, id -> {
            EventSourcedEntity<ID, E> sourcedEntity = new EventSourcedEntity<>(identifier, entity);
            updateActiveEntity(sourcedEntity, processingContext);
            return CompletableFuture.completedFuture(sourcedEntity);
        }).resultNow();
    }

    private void updateActiveEntity(EventSourcedEntity<ID, E> entity, ProcessingContext processingContext,
                                    Throwable exception) {
        if (exception == null) {
            updateActiveEntity(entity, processingContext);
        }
    }

    /**
     * Registers the given entity with the lifecycle handler so it receives live updates
     * from the event stream during its lifetime.
     * <p>
     * The handler receives a {@link DefaultStateView}, so that an event evolves the default state when there is one.
     *
     * @param entity            a {@link ManagedEntity} to update
     * @param processingContext the {@link ProcessingContext} required
     */
    private void updateActiveEntity(EventSourcedEntity<ID, E> entity, ProcessingContext processingContext) {
        lifecycleHandler.subscribe(new DefaultStateView<>(entity, entityType), processingContext);
    }

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeProperty("idType", idType);
        descriptor.describeProperty("entityType", entityType);
        descriptor.describeProperty("entityLifecycleHandler", lifecycleHandler);
    }

    /**
     * Private implementation of the {@link ManagedEntity} supporting event sourcing.
     *
     * @param <ID> The type of identifier of the event sourced entity.
     * @param <M>  The type of entity managed by this event sourced entity.
     */
    private static class EventSourcedEntity<ID, M> implements ManagedEntity<ID, M> {

        private final ID identifier;
        private final AtomicReference<@Nullable M> currentState;
        /**
         * The default state of an entity without events, kept apart from the {@code currentState} so that only loads
         * asking for it observe it. It becomes the {@code currentState} on the first state change.
         */
        private @Nullable M defaultState;

        private EventSourcedEntity(ID identifier, @Nullable M currentState) {
            this.identifier = identifier;
            this.currentState = new AtomicReference<>(currentState);
        }

        private static <ID, T> EventSourcedEntity<ID, T> mapToEventSourcedEntity(ManagedEntity<ID, T> entity) {
            return switch (entity) {
                case EventSourcedEntity<ID, T> eventSourcedEntity -> eventSourcedEntity;
                case DefaultStateView<ID, T> view -> view.shared();
                default -> new EventSourcedEntity<>(entity.identifier(), entity.entity());
            };
        }

        @Override
        public ID identifier() {
            return identifier;
        }

        @Override
        public M entity() {
            return currentState.get();
        }

        @Nullable
        @Override
        public synchronized M applyStateChange(UnaryOperator<@Nullable M> change) {
            return changeState(currentState.get(), change);
        }

        private synchronized @Nullable M applyStateChange(UnaryOperator<@Nullable M> change, Class<?> requestedType) {
            return changeState(currentOrDefaultState(requestedType), change);
        }

        private @Nullable M changeState(@Nullable M visibleState, UnaryOperator<@Nullable M> change) {
            M changed = change.apply(visibleState);
            if (visibleState != null || changed != null) {
                defaultState = null;
            }
            currentState.set(changed);
            return changed;
        }

        private synchronized void provideDefaultState(Supplier<@Nullable M> creator) {
            if (currentState.get() == null && defaultState == null) {
                defaultState = creator.get();
            }
        }

        private synchronized @Nullable M currentOrDefaultState(Class<?> requestedType) {
            M current = currentState.get();
            return current != null || !requestedType.isInstance(defaultState) ? current : defaultState;
        }
    }

    /**
     * View of an {@link EventSourcedEntity} that falls back to the default state while the entity has no events.
     *
     * @param shared        the entity shared by all loads within a {@link ProcessingContext}
     * @param requestedType the type the default state must have to be visible through this view
     * @param <ID>          the type of identifier of the event sourced entity
     * @param <M>           the type of entity managed by the event sourced entity
     */
    private record DefaultStateView<ID, M>(EventSourcedEntity<ID, M> shared,
                                           Class<?> requestedType) implements ManagedEntity<ID, M> {

        @Override
        public ID identifier() {
            return shared.identifier();
        }

        @Override
        public @Nullable M entity() {
            return shared.currentOrDefaultState(requestedType);
        }

        @Override
        public @Nullable M applyStateChange(UnaryOperator<@Nullable M> change) {
            return shared.applyStateChange(change, requestedType);
        }
    }
}
