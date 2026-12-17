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

package org.axonframework.extension.spring.authorization;

import org.jspecify.annotations.Nullable;
import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.annotation.WrappedMessageHandlingMember;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotationPredicates;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.security.access.annotation.Secured;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Executable;
import java.util.List;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * A {@link HandlerEnhancerDefinition} that verifies authorization based on the {@link Secured} annotation of a message
 * handler.
 * <p>
 * The annotation is resolved from the most specific to the least specific location. First the handler method itself
 * is inspected, including the methods it overrides or implements in super types. When none of those carry the
 * annotation, the class declaring the handler is inspected, including its super classes and interfaces. The first
 * annotation found wins, so a method-level {@code @Secured} replaces, rather than adds to, a class-level one.
 * <p>
 * Like Spring Security, competing annotations are rejected: when several interfaces or super types at the same level
 * declare {@code @Secured} with different authorities, wrapping the handler fails with an
 * {@link AxonConfigurationException}.
 * <p>
 * Event sourcing handlers are never guarded, regardless of where the annotation is placed. They evolve an entity from
 * events that already happened, carrying the authorities of whoever published them, so guarding them would reject
 * stored events and block the entity from being sourced.
 * <p>
 * The required authorities are matched against the {@code authorities} metadata of the handled message, which is
 * trusted as-is. See {@link MessageAuthorizationDispatchInterceptor} for how it is populated.
 *
 * @author Roald Bankras
 * @since 4.11.0
 */
public class SecuredMessageHandlerDefinition implements HandlerEnhancerDefinition {

    private final boolean checkPayloadType;

    /**
     * Construct a {@code SecuredMessageHandlerDefinition} that only enforces {@link Secured} on the handler method and
     * the class declaring it.
     */
    public SecuredMessageHandlerDefinition() {
        this(false);
    }

    /**
     * Construct a {@code SecuredMessageHandlerDefinition} that, when {@code checkPayloadType} is {@code true}, also
     * enforces a {@link Secured} annotation on the payload type the handler declares.
     * <p>
     * The declared payload type is known when the handler is wrapped, also for a message whose payload is still
     * serialized when it reaches the handler, for example a {@code byte[]} received from another node. The
     * {@link MessageAuthorizationHandlerInterceptor} only sees the payload type of the message itself, so it cannot
     * check such a message. The payload-level check comes on top of a method or class level one: the message must
     * satisfy both.
     *
     * @param checkPayloadType whether to enforce {@link Secured} on the payload type the handler declares
     */
    public SecuredMessageHandlerDefinition(boolean checkPayloadType) {
        this.checkPayloadType = checkPayloadType;
    }

    @Override
    public <T> MessageHandlingMember<T> wrapHandler(MessageHandlingMember<T> original) {
        Optional<Executable> handler = original.unwrap(Executable.class)
                                               .filter(executable -> !AnnotationUtils.isAnnotationPresent(
                                                       executable, EventSourcingHandler.class
                                               ));
        if (handler.isEmpty()) {
            return original;
        }
        MessageHandlingMember<T> wrapped =
                findSecured(handler.get(), original.declaringClass())
                        .map(secured -> (MessageHandlingMember<T>) new SecuredMessageHandlingMember<>(
                                original, secured.value()
                        ))
                        .orElse(original);
        if (!checkPayloadType) {
            return wrapped;
        }
        // Same lookup as MessageAuthorizationHandlerInterceptor, on the declared type instead of the message's own.
        return Optional.ofNullable(original.payloadType().getAnnotation(Secured.class))
                       .map(secured -> (MessageHandlingMember<T>) new SecuredMessageHandlingMember<>(
                               wrapped, secured.value()
                       ))
                       .orElse(wrapped);
    }

    private static Optional<Secured> findSecured(Executable executable, Class<?> declaringClass) {
        return findUniqueSecured(executable).or(() -> findUniqueSecured(declaringClass));
    }

    private static Optional<Secured> findUniqueSecured(AnnotatedElement element) {
        List<Secured> closest = MergedAnnotations.from(element, MergedAnnotations.SearchStrategy.TYPE_HIERARCHY)
                                                 .stream(Secured.class)
                                                 .filter(MergedAnnotationPredicates.firstRunOf(
                                                         MergedAnnotation::getDistance
                                                 ))
                                                 .map(MergedAnnotation::synthesize)
                                                 .distinct()
                                                 .toList();
        if (closest.size() > 1) {
            throw new AxonConfigurationException(
                    "Found competing @Secured annotations " + closest + " on [" + element + "]. "
                            + "Declare a single @Secured annotation on the element itself to resolve the conflict."
            );
        }
        return closest.stream().findFirst();
    }

    private static class SecuredMessageHandlingMember<T> extends WrappedMessageHandlingMember<T> {

        private final Set<String> requiredRoles;

        public SecuredMessageHandlingMember(MessageHandlingMember<T> delegate,
                                            String[] securityConfiguration) {
            super(delegate);
            this.requiredRoles = new HashSet<>(Arrays.asList(securityConfiguration));
        }

        @Override
        public MessageStream<?> handle(Message message,
                                       ProcessingContext context,
                                       @Nullable T target) {
            if (!hasRequiredRoles(message)) {
                throw new UnauthorizedMessageException(
                        "Unauthorized message with identifier [" + message.identifier() + "]"
                );
            }
            return super.handle(message, context, target);
        }

        private boolean hasRequiredRoles(Message message) {
            Set<String> authorities = new HashSet<>();
            if (message.metadata().containsKey("authorities")) {
                authorities.addAll(Arrays.asList(message.metadata().get("authorities").split(",")));
            }
            authorities.retainAll(requiredRoles);
            return !authorities.isEmpty();
        }
    }
}
