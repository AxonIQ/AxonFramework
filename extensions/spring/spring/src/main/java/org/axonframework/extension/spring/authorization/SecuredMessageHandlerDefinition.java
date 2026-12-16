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
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.annotation.WrappedMessageHandlingMember;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.annotation.Secured;

import java.lang.reflect.Executable;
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
 * A class-level {@code @Secured} only applies to handlers of commands and queries. Event handlers, including
 * event sourcing handlers, receive events that already happened, carrying the authorities of whoever published them.
 * Guarding them with the class-level annotation would reject stored events and block an entity from being sourced.
 * Place {@code @Secured} on the event handler method itself to restrict it.
 * <p>
 * The required authorities are matched against the {@code authorities} metadata of the handled message, which is
 * trusted as-is. See {@link MessageAuthorizationDispatchInterceptor} for how it is populated.
 *
 * @author Roald Bankras
 * @since 4.11.0
 */
public class SecuredMessageHandlerDefinition implements HandlerEnhancerDefinition {

    @Override
    public <T> MessageHandlingMember<T> wrapHandler(MessageHandlingMember<T> original) {
        return original.unwrap(Executable.class)
                       .flatMap(executable -> findSecured(executable, original))
                       .map(secured -> (MessageHandlingMember<T>) new SecuredMessageHandlingMember<>(
                               original, secured.value()
                       ))
                       .orElse(original);
    }

    private static Optional<Secured> findSecured(Executable executable, MessageHandlingMember<?> handler) {
        Optional<Secured> methodLevel =
                Optional.ofNullable(AnnotatedElementUtils.findMergedAnnotation(executable, Secured.class));
        if (methodLevel.isPresent() || handler.canHandleMessageType(EventMessage.class)) {
            return methodLevel;
        }
        return Optional.ofNullable(AnnotatedElementUtils.findMergedAnnotation(handler.declaringClass(), Secured.class));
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
