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

import org.axonframework.common.ReflectionUtils;
import org.axonframework.common.StringUtils;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.axonframework.common.annotation.AnnotationUtils.findAnnotationAttributes;

/**
 * The default HandlerDefinition implementation in Axon. It implements the rules of annotated handlers used in all the
 * different types of handlers in Axon.
 * <p>
 * For this implementation to recognize a handler method, it should be (meta)annotated with {@link MessageHandler}. It
 * is recommended to meta-annotated members, and preconfigure the expected {@code messageType}. For example, and event
 * handler should define {@code @MessageHandler(messageType = EventMessage.class)}, indicating that this handler should
 * only be invoked for {@link EventMessage}s.
 * <p>
 * Use {@link HandlerEnhancerDefinition} to add extra behavior or information on top of handlers created by this
 * definition.
 *
 * @author Allard Buijze
 * @see HandlerEnhancerDefinition
 * @see CommandHandler
 * @see EventHandler
 * @since 3.0.0
 */
public class AnnotatedMessageHandlingMemberDefinition implements HandlerDefinition {

    /**
     * {@inheritDoc}
     * <p>
     * Returns the only member {@link #createHandlers(Class, Method, ParameterResolverFactory, Function)} creates. A
     * method with a repeated handler annotation, or an event handler whose parameter is a sealed type, results in
     * several members, which this method rejects rather than dropping all but one. Use {@code createHandlers} to get
     * all of them.
     *
     * @throws UnsupportedHandlerException when the method results in more than one member
     */
    @Override
    public <T> Optional<MessageHandlingMember<T>> createHandler(
            Class<T> declaringType,
            Method method,
            ParameterResolverFactory parameterResolverFactory,
            Function<Object, MessageStream<?>> messageStreamResolver
    ) {
        List<MessageHandlingMember<T>> handlers =
                createHandlers(declaringType, method, parameterResolverFactory, messageStreamResolver);
        if (handlers.size() > 1) {
            throw new UnsupportedHandlerException(
                    "Handler " + method.toGenericString() + " results in " + handlers.size()
                            + " members, as it repeats its handler annotation or handles a sealed type."
                            + " Use createHandlers to create all of them.",
                    method
            );
        }
        return handlers.stream().findFirst();
    }

    /**
     * {@inheritDoc}
     * <p>
     * An event handler whose payload parameter is a sealed type, and that declares neither an
     * {@link HandlerAttributes#EVENT_NAME event name} nor a {@link HandlerAttributes#EVENT_LOCAL_NAME local name},
     * yields one handler per concrete subtype of that sealed type, each with the subtype as its payload type. Every
     * occurrence of a repeated handler annotation is expanded on its own. An enum parameter is not expanded.
     * Event handler interceptors are not expanded, as they match payloads by type when invoked and subscribe to no
     * name. A bridge method the compiler generates for a handler that overrides a generic method is not expanded
     * either, as it casts every payload to the parameter type of the handler it forwards to.
     * <p>
     * A sealed parameter with a type argument other than an unbounded wildcard, such as {@code GenericEvent<String>},
     * is rejected, as a permitted subtype may implement the sealed type with another type argument. A wildcard equal to
     * the declared bound of its type parameter, such as {@code BoundedEvent<? extends Number>} for
     * {@code BoundedEvent<T extends Number>}, is accepted when that bound is a single class without type arguments,
     * as every subtype fits it. A parameter typed by a type variable is rejected when the variable is declared by the
     * class, as a subclass may narrow it, when it has several bounds, or when its bound is rejected by these rules. A
     * type variable of the method with the sealed type as its only bound, such as
     * {@code <E extends AccountEvent> void on(E event)}, is expanded.
     *
     * @throws UnsupportedHandlerException when the sealed type permits a subtype that is neither sealed, final nor an
     *                                     enum, or when the sealed parameter may accept fewer types than every
     *                                     subtype, through a type argument or a type variable
     */
    @SuppressWarnings("unchecked")
    @Override
    public <T> List<MessageHandlingMember<T>> createHandlers(
            Class<T> declaringType,
            Method method,
            ParameterResolverFactory parameterResolverFactory,
            Function<Object, MessageStream<?>> messageStreamResolver
    ) {
        List<MessageHandlingMember<T>> handlers = new ArrayList<>();
        for (AnnotatedElement annotatedElement : AnnotatedHandlerElement.of(method)) {
            messageHandlerAttributesOf(annotatedElement).ifPresent(attr -> {
                MessageHandlingMember<?> member = createMember(method, annotatedElement, attr, null,
                                                               parameterResolverFactory, messageStreamResolver);
                List<? extends Class<?>> subtypes = sealedEventSubtypesOf(method, attr, member);
                if (subtypes.isEmpty()) {
                    handlers.add((MessageHandlingMember<T>) member);
                } else {
                    for (Class<?> subtype : subtypes) {
                        handlers.add((MessageHandlingMember<T>) createMember(method, annotatedElement, attr, subtype,
                                                                             parameterResolverFactory,
                                                                             messageStreamResolver));
                    }
                }
            });
        }
        return handlers;
    }

    /**
     * Returns the concrete subtypes the given {@code member} expands into, or an empty list when it stays one member.
     * <p>
     * Only a member of an annotation built on {@link EventHandler} expands, recognized by its
     * {@link HandlerAttributes#EVENT_NAME event name} attribute, as only those members are subscribed by name. Event
     * handler interceptors, and handlers of other {@link EventMessage} types such as deadline handlers, match payloads
     * by type and stay one member. A member also stays one when its payload type is not sealed or is an enum, when its
     * annotation declares a {@code payloadType}, when it declares an event name or local name, which fixes one name,
     * or when the method is a bridge method, which forwards to a handler with a narrower parameter type.
     */
    private static List<? extends Class<?>> sealedEventSubtypesOf(Method method,
                                                                  Map<String, Object> attributes,
                                                                  MessageHandlingMember<?> member) {
        Class<?> payloadType = member.payloadType();
        boolean expandable = !method.isBridge()
                && EventMessage.class.isAssignableFrom(messageTypeOf(attributes))
                && declaredPayloadTypeOf(attributes) == Object.class
                && member.attribute(HandlerAttributes.EVENT_NAME).isPresent()
                && Stream.of(HandlerAttributes.EVENT_NAME, HandlerAttributes.EVENT_LOCAL_NAME)
                         .map(member::<String>attribute)
                         .noneMatch(value -> value.filter(StringUtils::nonEmpty).isPresent());
        if (!expandable) {
            return List.of();
        }
        List<? extends Class<?>> subtypes;
        try {
            subtypes = ReflectionUtils.collectConcreteSealedTypes(payloadType);
        } catch (IllegalArgumentException e) {
            throw new UnsupportedHandlerException(
                    "The event handler " + method.toGenericString() + " cannot handle the sealed type "
                            + payloadType.getName() + ": " + e.getMessage()
                            + " Alternatively, handle the types of this family in separate handlers.",
                    method
            );
        }
        if (!subtypes.isEmpty() && mayNarrowTheSealedType(method, payloadType)) {
            throw new UnsupportedHandlerException(
                    "The event handler " + method.toGenericString() + " cannot handle the sealed type "
                            + payloadType.getName() + " with a type argument or through a type variable that may"
                            + " narrow it, as its subtypes may not match. Declare the sealed type with unbounded"
                            + " wildcards only, or handle the types of this family in separate handlers.",
                    method
            );
        }
        return subtypes;
    }

    /**
     * Tells whether the parameter of the given {@code method} that declares the {@code payloadType} may accept fewer
     * types than every subtype of it: when it has a type argument other than an unbounded wildcard {@code ?} or a
     * wildcard equal to the declared bound of its type parameter, or is a type variable that a subclass can narrow,
     * that has several bounds, or whose bound may narrow it in turn.
     */
    private static boolean mayNarrowTheSealedType(Method method, Class<?> payloadType) {
        return Arrays.stream(method.getParameters())
                     .filter(parameter -> parameter.getType() == payloadType)
                     .map(Parameter::getParameterizedType)
                     .anyMatch(type -> mayNarrow(method, type));
    }

    private static boolean mayNarrow(Method method, Type type) {
        if (type instanceof TypeVariable<?> variable) {
            return !method.equals(variable.getGenericDeclaration())
                    || variable.getBounds().length > 1
                    || mayNarrow(method, variable.getBounds()[0]);
        }
        if (!(type instanceof ParameterizedType generic)) {
            return false;
        }
        Type[] arguments = generic.getActualTypeArguments();
        TypeVariable<?>[] parameters = ((Class<?>) generic.getRawType()).getTypeParameters();
        return IntStream.range(0, arguments.length)
                        .anyMatch(i -> !(arguments[i] instanceof WildcardType wildcard)
                                || wildcard.getLowerBounds().length > 0
                                || !isUnboundedOrDeclaredBound(wildcard.getUpperBounds(),
                                                               parameters[i].getBounds()));
    }

    /**
     * Tells whether the given wildcard {@code upperBounds} accept every type the type parameter with the given
     * {@code declaredBounds} accepts: when they are {@link Object}, or equal to a single declared bound that is a
     * class without type arguments, such as {@code ? extends Number} for {@code T extends Number}.
     */
    private static boolean isUnboundedOrDeclaredBound(Type[] upperBounds, Type[] declaredBounds) {
        return Arrays.equals(upperBounds, new Type[]{Object.class})
                || (declaredBounds[0] instanceof Class && Arrays.equals(upperBounds, declaredBounds));
    }

    private static Optional<Map<String, Object>> messageHandlerAttributesOf(AnnotatedElement element) {
        if (element instanceof AnnotatedHandlerElement annotatedHandler) {
            return Optional.of(annotatedHandler.messageHandlerAttributes());
        }
        return findAnnotationAttributes(element, MessageHandler.class);
    }

    private static MessageHandlingMember<?> createMember(Method method,
                                                         AnnotatedElement annotatedElement,
                                                         Map<String, Object> attributes,
                                                         @Nullable Class<?> payloadType,
                                                         ParameterResolverFactory parameterResolverFactory,
                                                         Function<Object, MessageStream<?>> messageStreamResolver) {
        return new MethodInvokingMessageHandlingMember<>(
                method,
                annotatedElement,
                messageTypeOf(attributes),
                payloadType != null ? payloadType : declaredPayloadTypeOf(attributes),
                parameterResolverFactory,
                messageStreamResolver
        );
    }

    /**
     * Returns the message type the handler annotation declares, or {@link Message} when it declares none.
     */
    @SuppressWarnings("unchecked")
    private static Class<? extends Message> messageTypeOf(Map<String, Object> attributes) {
        return (Class<? extends Message>) attributes.getOrDefault("messageType", Message.class);
    }

    /**
     * Returns the payload type the handler annotation declares, or {@link Object} when it declares none.
     */
    private static Class<?> declaredPayloadTypeOf(Map<String, Object> attributes) {
        return (Class<?>) attributes.getOrDefault("payloadType", Object.class);
    }
}
