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

package org.axonframework.modelling;

import org.axonframework.common.Assert;
import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.common.infra.DescribableComponent;
import org.axonframework.messaging.core.MessageTypeNotResolvedException;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.SealedTypeNames;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import static java.util.Objects.requireNonNull;

/**
 * An {@link EntityEvolvingComponent} that evolves an entity for every concrete subtype of a sealed type, through one
 * function that typically switches over them.
 * <p>
 * An event is routed by its name alone: its payload, for example a JSON map, is converted to the subtype registered for
 * that name before the function is invoked. An event under the name of the sealed type itself is converted to the sealed
 * type. An event with any other name leaves the entity unchanged. The hierarchy is read from the Java type once, on
 * construction.
 * <p>
 * Example usage:
 * <pre>{@code
 * EventSourcedEntityModule
 *         .declarative(String.class, Account.class)
 *         .messagingModel((configuration, model) -> model
 *                 .entityEvolver(new SealedTypeEntityEvolvingComponent<>(
 *                         AccountEvent.class,
 *                         Account::evolve,
 *                         configuration.getComponent(MessageTypeResolver.class),
 *                         configuration.getComponent(EventConverter.class)
 *                 ))
 *                 .build());
 * }</pre>
 *
 * @param <E> the entity type to evolve
 * @param <S> the sealed event type
 * @author Mateusz Nowak
 * @see SimpleEntityEvolvingComponent
 * @since 5.5.0
 */
public class SealedTypeEntityEvolvingComponent<E, S> implements EntityEvolvingComponent<E>, DescribableComponent {

    private final Class<S> sealedType;
    private final SimpleEntityEvolvingComponent<E> delegate;

    /**
     * Constructs a {@code SealedTypeEntityEvolvingComponent} for every concrete subtype of the given
     * {@code sealedType}, each under the name the given {@code messageTypeResolver} resolves for it.
     *
     * @param sealedType          the sealed type whose concrete subtypes the {@code evolver} handles
     * @param evolver             the function evolving the entity for an event of one of the subtypes, typically
     *                            switching over them. The entity is {@code null} while it does not exist yet,
     *                            so an instance method, such as {@code Account::evolve}, needs an entity factory that
     *                            creates the entity first. As in {@link PayloadBasedEntityEvolver}, the function gets
     *                            no {@link ProcessingContext}: the new state depends on the entity and the event only
     * @param messageTypeResolver the resolver naming each subtype
     * @param eventConverter      the converter turning an event payload into the subtype registered for its name
     * @throws NullPointerException            when any of the arguments is {@code null}
     * @throws IllegalArgumentException        when {@code sealedType} is not sealed, or permits a subtype that is
     *                                         neither sealed, final nor an enum
     * @throws MessageTypeNotResolvedException when the {@code messageTypeResolver} cannot name one of the subtypes
     * @throws AxonConfigurationException      when two subtypes resolve to the same name, other than that of the
     *                                         {@code sealedType}
     */
    public SealedTypeEntityEvolvingComponent(Class<S> sealedType,
                                             BiFunction<@Nullable E, ? super S, @Nullable E> evolver,
                                             MessageTypeResolver messageTypeResolver,
                                             EventConverter eventConverter) {
        this.sealedType = requireNonNull(sealedType, "The sealed type cannot be null.");
        requireNonNull(evolver, "The evolver cannot be null.");
        requireNonNull(eventConverter, "The event converter cannot be null.");
        Map<QualifiedName, EntityEvolver<E>> evolvers = new HashMap<>();
        SealedTypeNames.payloadTypesByName(sealedType, messageTypeResolver).forEach(
                (name, payloadType) -> evolvers.put(name, (entity, event, context) -> evolver.apply(
                        entity, event.payloadAs(payloadType, eventConverter)
                ))
        );
        Assert.isTrue(!evolvers.isEmpty(), () -> "The type [" + sealedType.getName() + "] is not a sealed type.");
        this.delegate = new SimpleEntityEvolvingComponent<>(evolvers);
    }

    @Nullable
    @Override
    public E evolve(@Nullable E entity,
                    EventMessage event,
                    ProcessingContext context) {
        return delegate.evolve(entity, event, context);
    }

    @Override
    public Set<QualifiedName> supportedEvents() {
        return delegate.supportedEvents();
    }

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeProperty("sealedType", sealedType);
        descriptor.describeWrapperOf(delegate);
    }
}
