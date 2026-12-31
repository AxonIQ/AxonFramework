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

package org.axonframework.messaging.eventhandling;

import org.axonframework.common.Assert;
import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.common.infra.DescribableComponent;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageTypeNotResolvedException;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.SealedTypeNames;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;

import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import static java.util.Objects.requireNonNull;

/**
 * An {@link EventHandler} for every concrete subtype of a sealed type, through one function that typically switches
 * over them.
 * <p>
 * An event is routed by its name alone: its payload, for example a JSON map, is converted to the subtype registered for
 * that name before the function is invoked. An event under the name of the sealed type itself is converted to the sealed
 * type. The hierarchy is read from the Java type once, on construction. Subscribe the handler for its
 * {@link #supportedEvents()}:
 * <pre>{@code
 * var handler = new SealedTypeEventHandler<>(AccountEvent.class, (event, context) -> {
 *     switch (event) {
 *         case AccountOpened opened -> ...
 *         case MoneyDeposited deposited -> ...
 *     }
 *     return MessageStream.empty();
 * }, messageTypeResolver, eventConverter);
 *
 * SimpleEventHandlingComponent.create("account-projection")
 *                             .subscribe(handler.supportedEvents(), handler);
 * }</pre>
 *
 * @param <S> the sealed event type
 * @author Mateusz Nowak
 * @see SimpleEventHandlingComponent#subscribe(Set, EventHandler)
 * @since 5.5.0
 */
public class SealedTypeEventHandler<S> implements EventHandler, DescribableComponent {

    private final Class<S> sealedType;
    private final BiFunction<? super S, ProcessingContext, MessageStream.Empty<Message>> handler;
    private final Map<QualifiedName, Class<? extends S>> payloadTypesByName;
    private final EventConverter eventConverter;

    /**
     * Constructs a {@code SealedTypeEventHandler} for every concrete subtype of the given {@code sealedType}, each
     * under the name the given {@code messageTypeResolver} resolves for it.
     *
     * @param sealedType          the sealed type whose concrete subtypes the {@code handler} handles
     * @param handler             the function handling an event of one of the subtypes, typically switching over them
     * @param messageTypeResolver the resolver naming each subtype
     * @param eventConverter      the converter turning an event payload into the subtype registered for its name
     * @throws NullPointerException            when any of the arguments is {@code null}
     * @throws IllegalArgumentException        when {@code sealedType} is not sealed, or permits a subtype that is
     *                                         neither sealed, final nor an enum
     * @throws MessageTypeNotResolvedException when the {@code messageTypeResolver} cannot name one of the subtypes
     * @throws AxonConfigurationException      when two subtypes resolve to the same name, other than that of the
     *                                         {@code sealedType}
     */
    public SealedTypeEventHandler(Class<S> sealedType,
                                  BiFunction<? super S, ProcessingContext, MessageStream.Empty<Message>> handler,
                                  MessageTypeResolver messageTypeResolver,
                                  EventConverter eventConverter) {
        this.payloadTypesByName = SealedTypeNames.payloadTypesByName(sealedType, messageTypeResolver);
        Assert.isTrue(!payloadTypesByName.isEmpty(),
                      () -> "The type [" + sealedType.getName() + "] is not a sealed type.");
        this.sealedType = sealedType;
        this.handler = requireNonNull(handler, "The handler cannot be null.");
        this.eventConverter = requireNonNull(eventConverter, "The event converter cannot be null.");
    }

    /**
     * Returns the names of the sealed type and its concrete subtypes, to
     * {@link EventHandlerRegistry#subscribe(Set, EventHandler) subscribe} this handler for.
     *
     * @return the names of the sealed type and its concrete subtypes
     */
    public Set<QualifiedName> supportedEvents() {
        return Set.copyOf(payloadTypesByName.keySet());
    }

    @Override
    public MessageStream.Empty<Message> handle(EventMessage event, ProcessingContext context) {
        QualifiedName name = event.type().qualifiedName();
        Class<? extends S> payloadType = payloadTypesByName.get(name);
        if (payloadType == null) {
            return MessageStream.failed(new NoHandlerForEventException(name, getClass().getName()));
        }
        return handler.apply(event.payloadAs(payloadType, eventConverter), context);
    }

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        descriptor.describeProperty("sealedType", sealedType);
        descriptor.describeProperty("payloadTypesByName", payloadTypesByName);
        descriptor.describeProperty("handler", handler);
        descriptor.describeProperty("eventConverter", eventConverter);
    }
}
