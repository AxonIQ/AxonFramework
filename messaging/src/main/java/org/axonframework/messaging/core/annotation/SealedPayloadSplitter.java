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

package org.axonframework.messaging.core.annotation;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.StringUtils;
import org.axonframework.common.TypeReflectionUtils;
import org.axonframework.common.annotation.Internal;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.SealedTypeNames;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * Splits a handler whose payload is a sealed type into one handler per concrete subtype, each with that subtype as its
 * payload type, and one for the sealed type itself, as messages may be stored under its name.
 * <p>
 * It knows no kind of message. The component that subscribes the handlers decides which ones to split, and passes the
 * {@link HandlerAttributes} through which their annotation can declare a name.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@Internal
public final class SealedPayloadSplitter {

    private SealedPayloadSplitter() {
        // Utility class
    }

    /**
     * Returns one handler for the payload type of the given {@code original} and one per concrete subtype of it, or
     * only the {@code original} when it stays whole. A subtype that shares the name of the sealed type gets no handler
     * of its own, as the one for the sealed type receives it.
     * <p>
     * A handler stays whole when:
     * <ul>
     *     <li>its payload type is not sealed, or is an enum</li>
     *     <li>its annotation declares a name through one of the {@code nameAttributes}, as that is one name for all
     *     subtypes</li>
     *     <li>it has none of the {@code nameAttributes}, as an interceptor, which is not subscribed by name</li>
     *     <li>its annotation declares a payload type</li>
     *     <li>its method is a bridge method, which forwards to a handler with a narrower parameter type</li>
     *     <li>it is the result of an earlier split</li>
     * </ul>
     *
     * @param original            the handler to split
     * @param messageTypeResolver the resolver of the names the handlers are subscribed to
     * @param nameAttributes      the {@link HandlerAttributes} through which the annotation of the handler can declare
     *                            a name
     * @param <T>                 the type declaring the handler
     * @return the handlers to subscribe instead of the {@code original}
     * @throws UnsupportedHandlerException when the sealed type permits a subtype that is neither sealed, final nor an
     *                                     enum, when two subtypes resolve to the same name, or when the parameter may
     *                                     accept fewer types than every subtype, through a type argument or a type
     *                                     variable
     */
    public static <T> List<MessageHandlingMember<T>> split(MessageHandlingMember<T> original,
                                                           MessageTypeResolver messageTypeResolver,
                                                           String... nameAttributes) {
        Collection<? extends Class<?>> payloadTypes =
                original.unwrap(Method.class)
                        .filter(method -> isSplittable(original, method, nameAttributes))
                        .map(method -> payloadTypesOf(original.payloadType(), method, messageTypeResolver))
                        .orElse(List.of());
        if (payloadTypes.isEmpty()) {
            return List.of(original);
        }
        return payloadTypes.stream()
                           .<MessageHandlingMember<T>>map(type -> new SealedSubtypeHandlingMember<>(original, type))
                           .toList();
    }

    private static boolean isSplittable(MessageHandlingMember<?> handler, Method method, String... nameAttributes) {
        List<String> names = Arrays.stream(nameAttributes)
                                   .flatMap(attribute -> handler.<String>attribute(attribute).stream())
                                   .toList();
        return !names.isEmpty()
                && names.stream().noneMatch(StringUtils::nonEmpty)
                && handler.<Class<?>>attribute(HandlerAttributes.PAYLOAD_TYPE)
                          .filter(type -> type != Object.class).isEmpty()
                && !method.isBridge()
                && handler.unwrap(SealedSubtypeHandlingMember.class).isEmpty();
    }

    private static Collection<? extends Class<?>> payloadTypesOf(Class<?> payloadType,
                                                                 Method method,
                                                                 MessageTypeResolver messageTypeResolver) {
        Collection<? extends Class<?>> payloadTypes;
        try {
            payloadTypes = SealedTypeNames.payloadTypesByName(payloadType, messageTypeResolver).values();
        } catch (IllegalArgumentException e) {
            throw cannotHandle(payloadType, method, ": " + e.getMessage()
                    + " Alternatively, handle the types of this family in separate handlers.");
        } catch (AxonConfigurationException e) {
            throw cannotHandle(payloadType, method, ": " + e.getMessage());
        }
        if (!payloadTypes.isEmpty() && mayNarrowTheSealedType(method, payloadType)) {
            throw cannotHandle(payloadType, method, " with a type argument or through a type variable that may narrow"
                    + " it, as its subtypes may not match. Declare the sealed type with unbounded wildcards only, or"
                    + " handle the types of this family in separate handlers.");
        }
        return payloadTypes;
    }

    private static UnsupportedHandlerException cannotHandle(Class<?> sealedType, Method method, String reason) {
        return new UnsupportedHandlerException(
                "The handler " + method.toGenericString() + " cannot handle the sealed type " + sealedType.getName()
                        + reason,
                method
        );
    }

    /**
     * Tells whether the parameter of the given {@code method} that declares the {@code payloadType} may accept fewer
     * types than every subtype of it.
     */
    private static boolean mayNarrowTheSealedType(Method method, Class<?> payloadType) {
        return Arrays.stream(method.getParameters())
                     .filter(parameter -> parameter.getType() == payloadType)
                     .anyMatch(parameter -> TypeReflectionUtils.mayNarrowErasure(method,
                                                                                 parameter.getParameterizedType()));
    }

    /**
     * Handles the messages of one concrete subtype of the sealed payload type of the handler it wraps, or those of the
     * sealed type itself.
     *
     * @param <T> the type declaring the handler
     */
    private static class SealedSubtypeHandlingMember<T> extends WrappedMessageHandlingMember<T> {

        private final Class<?> subtype;

        private SealedSubtypeHandlingMember(MessageHandlingMember<T> delegate, Class<?> subtype) {
            super(delegate);
            this.subtype = subtype;
        }

        @Override
        public Class<?> payloadType() {
            return subtype;
        }

        @Override
        public boolean canHandle(Message message, ProcessingContext context) {
            return canHandleType(message.payloadType()) && super.canHandle(message, context);
        }

        @Override
        public boolean canHandleType(Class<?> payloadType) {
            return subtype.isAssignableFrom(payloadType);
        }
    }
}
