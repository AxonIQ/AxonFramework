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

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.annotation.WrappedMessageHandlingMember;
import org.axonframework.messaging.core.interception.annotation.MessageHandlerInterceptor;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotationPredicates;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.security.access.annotation.Secured;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Executable;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor.METADATA_AUTHORITIES_KEY;

/**
 * A {@link HandlerEnhancerDefinition} that verifies authorization based on the {@link Secured} annotation of a message
 * handler.
 * <p>
 * The annotation is resolved in a fixed order. First the payload type the handler declares is inspected, so annotating
 * a message class secures every handler that declares that class. Handlers that declare another representation of the
 * message, such as a {@code JsonNode} or {@code Map}, or no payload at all, are not secured through the payload type.
 * When the payload type does not carry the annotation, the handler method itself is inspected, including the methods it
 * overrides or implements in super types. Finally, the class declaring the handler is inspected, including its super
 * classes and interfaces. The first annotation found wins, so a payload-level {@code @Secured} replaces, rather than
 * adds to, a method-level or class-level one.
 * <p>
 * Like Spring Security, competing annotations are rejected: when several interfaces or super types at the same level
 * declare {@code @Secured} with different authorities, wrapping the handler fails with an
 * {@link AxonConfigurationException}.
 * <p>
 * Event sourcing handlers, reset handlers, and message handler interceptors are never guarded, regardless of where the
 * annotation is placed. Event sourcing handlers evolve an entity from events that already happened, carrying the
 * authorities of whoever published them, so guarding them would reject stored events and block the entity from being
 * sourced. Reset messages carry no authorities, so guarding a reset handler would make every reset fail. A guarded
 * interceptor would reject callers that the handlers it surrounds accept. {@link EventHandler} methods are not guarded
 * by default either, unless {@link #SecuredMessageHandlerDefinition(boolean)} is constructed with {@code true}.
 * <p>
 * The required authorities are matched against the {@code authorities} metadata of the handled message, which is
 * trusted as-is. A message without any of the required authorities, or without {@code authorities} metadata at all, is
 * not handled and results in a {@link MessageStream#failed(Throwable) failed} {@link MessageStream} containing an
 * {@link UnauthorizedMessageException}. The exception does not disclose the required authorities. The reason for the
 * rejection is logged at {@code DEBUG} level.
 * <p>
 * See {@link MessageAuthorizationDispatchInterceptor} for how it is populated.
 *
 * @author Roald Bankras
 * @author Steven van Beelen
 * @since 4.11.0
 */
public class SecuredMessageHandlerDefinition implements HandlerEnhancerDefinition {

    private static final Logger logger = LoggerFactory.getLogger(SecuredMessageHandlerDefinition.class);

    private static final List<Class<? extends Annotation>> UNSUPPORTED_HANDLERS = List.of(
            EventSourcingHandler.class,
            ResetHandler.class,
            MessageHandlerInterceptor.class
    );

    private final boolean securedEventHandlers;

    /**
     * Constructs a {@code SecuredMessageHandlerDefinition} that does not secure {@link EventHandler} methods.
     */
    public SecuredMessageHandlerDefinition() {
        this(false);
    }

    /**
     * Constructs a {@code SecuredMessageHandlerDefinition}, deciding whether {@link EventHandler} methods are secured.
     *
     * @param securedEventHandlers {@code true} to secure {@link EventHandler} methods like any other handler,
     *                             {@code false} to never secure them
     */
    public SecuredMessageHandlerDefinition(boolean securedEventHandlers) {
        this.securedEventHandlers = securedEventHandlers;
    }

    @Override
    public <T> MessageHandlingMember<T> wrapHandler(MessageHandlingMember<T> original) {
        return original.unwrap(Executable.class)
                       .filter(executable -> !isUnsupportedHandler(executable))
                       .filter(executable -> securedEventHandlers || !isEventHandler(executable))
                       .flatMap(executable -> findSecured(
                               executable, original.declaringClass(), original.payloadType()
                       ))
                       .map(secured -> (MessageHandlingMember<T>) new SecuredMessageHandlingMember<>(
                               original, secured.value()
                       ))
                       .orElse(original);
    }

    private static boolean isEventHandler(Executable executable) {
        return AnnotationUtils.isAnnotationPresent(executable, EventHandler.class);
    }

    private static boolean isUnsupportedHandler(Executable executable) {
        return UNSUPPORTED_HANDLERS.stream()
                                   .anyMatch(annotation -> AnnotationUtils.isAnnotationPresent(executable, annotation));
    }

    private static Optional<Secured> findSecured(Executable executable,
                                                 Class<?> declaringClass,
                                                 Class<?> payloadType) {
        return findUniqueSecured(payloadType).or(() -> findUniqueSecured(executable))
                                             .or(() -> findUniqueSecured(declaringClass));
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
                return MessageStream.failed(new UnauthorizedMessageException(
                        "Unauthorized message with identifier [" + message.identifier() + "]."
                ));
            }
            return super.handle(message, context, target);
        }

        private boolean hasRequiredRoles(Message message) {
            String authorityMetadata = message.metadata().get(METADATA_AUTHORITIES_KEY);
            if (authorityMetadata == null) {
                logger.debug("No authorities found for message [{}] with identifier [{}], while [{}] is required.",
                             message.type().name(), message.identifier(), requiredRoles);
                return false;
            }
            logger.debug("Found authorities [{}] for message [{}] with identifier [{}].",
                         authorityMetadata, message.type().name(), message.identifier());
            Set<String> authorities = new HashSet<>(Arrays.asList(authorityMetadata.split(",")));
            authorities.retainAll(requiredRoles);
            boolean authorized = !authorities.isEmpty();
            if (!authorized) {
                logger.debug("Authorities [{}] do not include any of the required [{}] for message [{}] with "
                                     + "identifier [{}].",
                             authorityMetadata, requiredRoles, message.type().name(), message.identifier());
            }
            return authorized;
        }
    }
}
