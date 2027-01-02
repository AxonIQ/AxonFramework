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
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.eventsourcing.eventstore.SourcingCondition;
import org.axonframework.eventsourcing.handler.InitializingEntityEvolver;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.UnitOfWork;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.modelling.EntityEvolver;
import org.axonframework.modelling.LoadedEntityNotOfExpectedTypeException;
import org.axonframework.modelling.MissingRepositoryException;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Simple implementation of the {@link EntityHistory}, sourcing the events of an entity from an {@link EventStore}.
 * <p>
 * Each load runs in a {@link UnitOfWork} of its own. Sourcing events in the {@link ProcessingContext} of the caller
 * would add the criteria of the entity to the condition under which the caller's own events are appended, while an
 * earlier state is no basis for a decision that has to be consistent. The {@link Message} handled by the caller is
 * carried over, as an {@link EventStore} can depend on it, for example to select the storage of a tenant.
 * <p>
 * Snapshots are not used, as a snapshot can contain events that occurred after the requested part of the history.
 *
 * @author Khaja Mohammed
 * @since 5.6.0
 */
public class SimpleEntityHistory implements EntityHistory {

    private final EventStore eventStore;
    private final UnitOfWorkFactory unitOfWorkFactory;
    private final List<RegisteredEntity<?, ?>> entities = new CopyOnWriteArrayList<>();

    /**
     * Constructs a {@code SimpleEntityHistory}.
     *
     * @param eventStore        the {@link EventStore} to source events from
     * @param unitOfWorkFactory the {@link UnitOfWorkFactory} creating the {@link UnitOfWork} events are sourced in
     */
    public SimpleEntityHistory(EventStore eventStore, UnitOfWorkFactory unitOfWorkFactory) {
        this.eventStore = Objects.requireNonNull(eventStore, "The event store must not be null.");
        this.unitOfWorkFactory =
                Objects.requireNonNull(unitOfWorkFactory, "The unit of work factory must not be null.");
    }

    @Override
    public <ID, E> EntityHistory register(Class<ID> idType,
                                          Class<E> entityType,
                                          CriteriaResolver<ID> criteriaResolver,
                                          EventSourcedEntityFactory<ID, E> entityFactory,
                                          EntityEvolver<E> entityEvolver) {
        RegisteredEntity<ID, E> entity = new RegisteredEntity<>(
                Objects.requireNonNull(idType, "The id type must not be null."),
                Objects.requireNonNull(entityType, "The entity type must not be null."),
                Objects.requireNonNull(criteriaResolver, "The criteria resolver must not be null."),
                new InitializingEntityEvolver<>(entityFactory, entityEvolver)
        );
        entities.removeIf(e -> e.entityType.equals(entityType) && e.idType.equals(idType));
        entities.add(entity);
        return this;
    }

    @Override
    public <ID, E> CompletableFuture<@Nullable E> loadWhile(
            Class<E> entityType,
            ID identifier,
            Predicate<MessageStream.Entry<? extends EventMessage>> condition,
            @Nullable ProcessingContext context
    ) {
        Objects.requireNonNull(entityType, "The entity type must not be null.");
        Objects.requireNonNull(identifier, "The identifier must not be null.");
        Objects.requireNonNull(condition, "The condition must not be null.");

        RegisteredEntity<ID, E> entity = registeredEntity(entityType, identifier);
        if (entity == null) {
            return CompletableFuture.failedFuture(new MissingRepositoryException(identifier.getClass(), entityType));
        }
        Message message = context == null ? null : Message.fromContext(context);
        return unitOfWorkFactory.create()
                                .executeWithResult(ownContext -> source(
                                        entity, identifier, condition,
                                        message == null ? ownContext : Message.addToContext(ownContext, message)
                                ))
                                .thenApply(state -> {
                                    if (state != null && !entityType.isInstance(state)) {
                                        throw new LoadedEntityNotOfExpectedTypeException(state.getClass(), entityType);
                                    }
                                    return state;
                                });
    }

    @SuppressWarnings("unchecked")
    private <ID, E> @Nullable RegisteredEntity<ID, E> registeredEntity(Class<E> entityType, ID identifier) {
        return (RegisteredEntity<ID, E>) entities.stream()
                                                 .filter(e -> e.entityType.isAssignableFrom(entityType))
                                                 .filter(e -> e.idType.isInstance(identifier))
                                                 .findFirst()
                                                 .orElse(null);
    }

    private <ID, E> CompletableFuture<@Nullable E> source(
            RegisteredEntity<ID, E> entity,
            ID identifier,
            Predicate<MessageStream.Entry<? extends EventMessage>> condition,
            ProcessingContext context
    ) {
        SourcingCondition sourcingCondition =
                SourcingCondition.conditionFor(entity.criteriaResolver.resolve(identifier, context));
        AtomicBoolean endReached = new AtomicBoolean();

        return eventStore.transaction(context)
                         .source(sourcingCondition)
                         .reduce((E) null, (state, entry) -> {
                             if (endReached.get() || !condition.test(entry)) {
                                 endReached.set(true);
                                 return state;
                             }
                             return entity.evolver.evolve(identifier, state, entry.message(), context);
                         });
    }

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeProperty("eventStore", eventStore);
        descriptor.describeProperty("unitOfWorkFactory", unitOfWorkFactory);
        descriptor.describeProperty("entities", entities.stream().map(e -> e.entityType).toList());
    }

    private record RegisteredEntity<ID, E>(
            Class<ID> idType,
            Class<E> entityType,
            CriteriaResolver<ID> criteriaResolver,
            InitializingEntityEvolver<ID, E> evolver
    ) {

    }
}
