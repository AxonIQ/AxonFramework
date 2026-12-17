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

package org.axonframework.modelling.annotation;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.common.annotation.Internal;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * {@link HandlerEnhancerDefinition} rejecting a {@link CreateIfMissing} annotation on a message handler that can never
 * create an entity: any handler that is not a command handler, such as an event, event sourcing or query handler, and a
 * {@code static} command handler.
 * <p>
 * The framework picks this definition up from the classpath, so the check runs when a handler is inspected, which is
 * at startup for configured components and entities. It leaves every handler unchanged.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@Internal
public class CreateIfMissingHandlerEnhancerDefinition implements HandlerEnhancerDefinition {

    @Override
    public <T> MessageHandlingMember<T> wrapHandler(MessageHandlingMember<T> original) {
        original.unwrap(Method.class)
                .filter(method -> AnnotationUtils.isAnnotationPresent(method, CreateIfMissing.class))
                .ifPresent(method -> {
                    if (!original.canHandleMessageType(CommandMessage.class)) {
                        throw misplaced(original, "is not a command handler");
                    }
                    if (Modifier.isStatic(method.getModifiers())) {
                        throw misplaced(original, "is static, so it already runs when the entity does not exist");
                    }
                });
        return original;
    }

    private static AxonConfigurationException misplaced(MessageHandlingMember<?> handler, String reason) {
        return new AxonConfigurationException(
                ("@CreateIfMissing belongs on an instance @CommandHandler method inside an entity, but [%s] %s. "
                        + "Outside the entity, inject the entity with @InjectEntity @Nullable and start from a default "
                        + "state when it is null.").formatted(handler.signature(), reason)
        );
    }
}
