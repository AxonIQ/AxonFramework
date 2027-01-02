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

import org.axonframework.common.infra.DescribableComponent;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventstreaming.EventCriteria;
import org.axonframework.modelling.EntityEvolver;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.repository.Repository;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Gives access to the state event-sourced entities had earlier in their history.
 * <p>
 * Where a {@link Repository} and the {@link StateManager} load the current state of an entity to handle a command, the
 * {@code EntityHistory} rebuilds the state from only the first part of the entity's events. This is useful to
 * investigate how an entity ended up in its current state, or to show an entity as it was at a given moment.
 * <p>
 * The returned state is read-only in the sense that it is detached from the event store: events appended later are not
 * applied to it, and reading it never influences the consistency check of events that are appended by the caller.
 * <p>
 * Every entity configured through an {@link org.axonframework.eventsourcing.configuration.EventSourcedEntityModule} is
 * registered with the {@code EntityHistory} automatically. Retrieve it from the
 * {@link org.axonframework.common.configuration.Configuration}, or have it injected in a message handler:
 * <pre>{@code
 * @QueryHandler
 * CompletableFuture<Course> handle(FindCourseAt query,
 *                                  @InjectComponent EntityHistory history,
 *                                  ProcessingContext context) {
 *     return history.loadAt(Course.class, query.courseId(), query.pointInTime(), context);
 * }
 * }</pre>
 *
 * @author Khaja Mohammed
 * @since 5.6.0
 */
public interface EntityHistory extends DescribableComponent {

    /**
     * Registers the entity of the given {@code entityType} and {@code idType}, so that its earlier states can be
     * loaded. Registering the same combination again replaces the earlier registration.
     *
     * @param idType           the type of the identifier of the entity
     * @param entityType       the type of the entity
     * @param criteriaResolver resolves the {@link EventCriteria} matching the events of an entity
     * @param entityFactory    creates the initial instance of the entity
     * @param entityEvolver    applies the events to the entity
     * @param <ID>             the type of the identifier of the entity
     * @param <E>              the type of the entity
     * @return this {@code EntityHistory}, for fluent interfacing
     */
    <ID, E> EntityHistory register(Class<ID> idType,
                                   Class<E> entityType,
                                   CriteriaResolver<ID> criteriaResolver,
                                   EventSourcedEntityFactory<ID, E> entityFactory,
                                   EntityEvolver<E> entityEvolver);

    /**
     * Loads the state the entity had at the given {@code pointInTime}.
     * <p>
     * The events of the entity are applied in the order in which they are stored, up to the first event with a
     * {@link EventMessage#timestamp() timestamp} after the given {@code pointInTime}. An event that occurred exactly at
     * the {@code pointInTime} is included.
     *
     * @param entityType  the type of the entity
     * @param identifier  the identifier of the entity
     * @param pointInTime the moment to load the state of the entity for
     * @param context     the {@link ProcessingContext} of the message being handled, {@code null} when there is none
     * @param <ID>        the type of the identifier of the entity
     * @param <E>         the type of the entity
     * @return a {@link CompletableFuture} resolving to the state of the entity at the given {@code pointInTime}, or to
     * {@code null} when the entity did not exist at that moment
     */
    default <ID, E> CompletableFuture<@Nullable E> loadAt(Class<E> entityType,
                                                          ID identifier,
                                                          Instant pointInTime,
                                                          @Nullable ProcessingContext context) {
        Objects.requireNonNull(pointInTime, "The point in time must not be null.");
        return loadWhile(
                entityType, identifier, entry -> !entry.message().timestamp().isAfter(pointInTime), context
        );
    }

    /**
     * Loads the state of the entity from the events preceding the first event that does not match the given
     * {@code condition}.
     * <p>
     * Use this operation when the boundary is something else than a moment in time. The condition is given the
     * {@link MessageStream.Entry} of each event, which carries the resources set by the event store. Depending on the
     * event store this includes, for example, the
     * {@link org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken}. Events after the
     * first non-matching event are never applied, also not when they match the {@code condition}.
     *
     * @param entityType the type of the entity
     * @param identifier the identifier of the entity
     * @param condition  the condition events have to match to be applied to the entity
     * @param context    the {@link ProcessingContext} of the message being handled, {@code null} when there is none
     * @param <ID>       the type of the identifier of the entity
     * @param <E>        the type of the entity
     * @return a {@link CompletableFuture} resolving to the state of the entity, or to {@code null} when none of the
     * applied events created the entity. Completes exceptionally with a
     * {@link org.axonframework.modelling.MissingRepositoryException} when no entity is registered for the given
     * {@code entityType} and type of {@code identifier}
     */
    <ID, E> CompletableFuture<@Nullable E> loadWhile(Class<E> entityType,
                                                     ID identifier,
                                                     Predicate<MessageStream.Entry<? extends EventMessage>> condition,
                                                     @Nullable ProcessingContext context);
}
