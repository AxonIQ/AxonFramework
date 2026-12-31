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
import org.axonframework.common.ReflectionUtils;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.annotation.AnnotatedHandlerInspector;
import org.axonframework.messaging.core.annotation.ClasspathHandlerDefinition;
import org.axonframework.messaging.core.annotation.ClasspathParameterResolverFactory;
import org.axonframework.messaging.core.annotation.HandlerAttributes;
import org.axonframework.messaging.core.annotation.HandlerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.annotation.ParameterResolverFactory;
import org.axonframework.messaging.core.annotation.SealedPayloadSplitter;
import org.axonframework.messaging.core.annotation.UnsupportedHandlerException;
import org.axonframework.messaging.core.interception.annotation.ChainedMessageHandlerInterceptorMember;
import org.axonframework.messaging.core.interception.annotation.MessageHandlerInterceptorMemberChain;
import org.axonframework.messaging.core.interception.annotation.NoMoreInterceptors;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.annotation.EventHandlingMember;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.axonframework.modelling.EntityEvolver;
import org.axonframework.modelling.EntityEvolvingComponent;
import org.axonframework.modelling.StateEvolvingException;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static java.util.Objects.requireNonNull;

/**
 * Implementation of the {@link EntityEvolvingComponent} that applies state changes through
 * {@link EventHandler}(-meta)-annotated methods using the
 * {@link AnnotatedHandlerInspector}.
 * <p>
 * During construction, this component eagerly resolves the event names of all inspected handlers and builds an
 * immutable routing index. This shifts annotation inspection and message type resolution to initialization, increasing
 * startup work and memory usage in proportion to the number of handlers. In return, event evolution performs direct
 * lookups without reflection, message type resolution, cache mutation, or a scan of all handlers. Resolution failures
 * are also reported during initialization instead of on the first matching event.
 * <p>
 * An overriding method counts as one handler and runs where the handler it overrides runs; call {@code super} to run
 * the overridden one. Separate methods for the same event all run, parent handlers first, each receiving the entity
 * returned by the previous one. Within one class the order is unspecified. If a handler returns an entity the next
 * handler cannot run on, evolving fails with a {@link StateEvolvingException}. Handlers of the returned type do not run
 * for the same event.
 *
 * @param <E> The entity type to evolve.
 * @author Mateusz Nowak
 * @see AnnotatedHandlerInspector
 * @since 5.0.0
 */
public class AnnotationBasedEntityEvolvingComponent<E> implements EntityEvolvingComponent<E> {

    private static final Comparator<MessageHandlingMember<?>> LEAST_SPECIFIC_DECLARING_TYPE_FIRST =
            Comparator.comparingInt(AnnotationBasedEntityEvolvingComponent::declaringTypeSpecificity);

    private final Class<E> entityType;
    private final AnnotatedHandlerInspector<E> inspector;
    private final EventConverter converter;
    private final Map<Class<?>, Map<QualifiedName, List<EvolvingHandler<E>>>> handlersByEntityType;
    private final Set<Class<? extends E>> evolvableTypes;
    private final boolean hasStaticHandlers;
    private final MessageHandlerInterceptorMemberChain<E> interceptorsWhileAbsent;

    /**
     * Initialize a new annotation-based {@link EntityEvolver}.
     *
     * @param entityType          The type of entity this instance will handle state changes for.
     * @param converter           The converter to use for converting event payloads to the handler's expected type.
     * @param messageTypeResolver The resolver to use for resolving the event message type.
     * @deprecated in favor of
     * {@link #AnnotationBasedEntityEvolvingComponent(Class, EventConverter, MessageTypeResolver,
     * ParameterResolverFactory, HandlerDefinition)} since this allows for clean customization of the
     * {@link ParameterResolverFactory} and {@link HandlerDefinition}, which this constructor does not
     */
    @Deprecated(since = "5.3.2", forRemoval = true)
    public AnnotationBasedEntityEvolvingComponent(Class<E> entityType,
                                                  EventConverter converter,
                                                  MessageTypeResolver messageTypeResolver) {
        this(entityType,
             AnnotatedHandlerInspector.inspectType(
                     entityType,
                     messageTypeResolver,
                     ClasspathParameterResolverFactory.forClass(entityType),
                     ClasspathHandlerDefinition.forClass(entityType)
             ),
             converter,
             messageTypeResolver);
    }

    /**
     * Initialize a new annotation-based {@link EntityEvolver}.
     *
     * @param entityType               the type of entity this instance will handle state changes for
     * @param converter                the converter to use for converting event payloads to the handler's expected
     *                                 type
     * @param messageTypeResolver      the resolver to use for resolving the event message type
     * @param parameterResolverFactory the resolver factory to use during detection of the annotated model
     * @param handlerDefinition        the handler definition used to create concrete handlers of the annotated model
     * @throws UnsupportedHandlerException when the sealed parameter of a handler method cannot be split into its
     *                                     subtypes, or when one handler method would receive events of one name as two
     *                                     payload types, for example two subtypes of its sealed parameter with the
     *                                     same name
     */
    public AnnotationBasedEntityEvolvingComponent(Class<E> entityType,
                                                  EventConverter converter,
                                                  MessageTypeResolver messageTypeResolver,
                                                  ParameterResolverFactory parameterResolverFactory,
                                                  HandlerDefinition handlerDefinition) {
        this(
                entityType,
                AnnotatedHandlerInspector.inspectType(
                        entityType,
                        messageTypeResolver,
                        parameterResolverFactory,
                        handlerDefinition
                ),
                converter,
                messageTypeResolver
        );
    }

    /**
     * Initialize a new annotation-based {@link EntityEvolver}.
     * <p>
     * Defaults the evolvable types to {@code entityType}, so a handler may only return that type.
     *
     * @param entityType          The type of entity this instance will handle state changes for.
     * @param inspector           The inspector to use to find the annotated handlers on the entity.
     * @param converter           The converter to use for converting event payloads to the handler's expected type.
     * @param messageTypeResolver The resolver to use for resolving the event message type.
     */
    public AnnotationBasedEntityEvolvingComponent(Class<E> entityType,
                                                  AnnotatedHandlerInspector<E> inspector,
                                                  EventConverter converter,
                                                  MessageTypeResolver messageTypeResolver) {
        this(entityType, inspector, converter, messageTypeResolver, Set.<Class<? extends E>>of(entityType));
    }

    /**
     * Initialize a new annotation-based {@link EntityEvolver} that rejects handler results whose runtime type is not
     * among the given {@code evolvableTypes}.
     * <p>
     * The annotated metamodel passes the entity type plus every registered concrete type, including types discovered
     * from a sealed hierarchy, so a handler may return a sibling type.
     *
     * @param entityType          the type of entity this instance will handle state changes for
     * @param inspector           the inspector to use to find the annotated handlers on the entity
     * @param converter           the converter to use for converting event payloads to the handler's expected type
     * @param messageTypeResolver the resolver to use for resolving the event message type
     * @param evolvableTypes      the entity type and registered concrete types that a handler may return
     * @throws UnsupportedHandlerException when the sealed parameter of a handler method cannot be split into its
     *                                     subtypes, or when one handler method would receive events of one name as two
     *                                     payload types, for example two subtypes of its sealed parameter with the
     *                                     same name
     */
    public AnnotationBasedEntityEvolvingComponent(Class<E> entityType,
                                                  AnnotatedHandlerInspector<E> inspector,
                                                  EventConverter converter,
                                                  MessageTypeResolver messageTypeResolver,
                                                  Set<Class<? extends E>> evolvableTypes) {
        this.entityType = requireNonNull(entityType, "The entity type must not be null.");
        this.inspector = requireNonNull(inspector, "The Annotated Handler Inspector must not be null.");
        this.converter = requireNonNull(converter, "The Converter must not be null.");
        this.handlersByEntityType = indexHandlersByEntityType(
                requireNonNull(messageTypeResolver, "The Message Type Resolver must not be null.")
        );
        this.evolvableTypes = Set.copyOf(requireNonNull(
                evolvableTypes,
                "The evolvable types must not be null."
        ));
        this.hasStaticHandlers = handlersByEntityType.values().stream()
                                                     .flatMap(handlers -> handlers.values().stream())
                                                     .flatMap(List::stream)
                                                     .anyMatch(EvolvingHandler::isStatic);
        this.interceptorsWhileAbsent = staticInterceptorsOf(entityType);
    }

    @Nullable
    @Override
    public E evolve(@Nullable E entity,
                    EventMessage event,
                    ProcessingContext context) {
        if (entity == null && !hasStaticHandlers) {
            throw new AxonConfigurationException(
                    "Cannot apply [" + event.type() + "]: the [" + entityType.getName() + "] entity does not exist yet,"
                            + " and it declares no static event sourcing handler that could create it. Create the entity"
                            + " before this event, for example with an @EntityCreator or in its EventSourcedEntityFactory,"
                            + " or declare a static @EventSourcingHandler that creates it."
            );
        }
        // With a null entity the concrete type is unknown, so static (create-from-null) handlers are routed by the
        // declared entity type, mirroring how creational command handlers are registered on the super type.
        Class<?> listenerType = entity != null ? entity.getClass() : entityType;
        try {
            var handlers = handlersByEntityType.getOrDefault(listenerType, Map.of())
                                               .getOrDefault(event.type().qualifiedName(), List.of());

            E evolvedEntity = entity;
            MessageHandlingMember<? super E> previous = null;
            for (var evolvingHandler : handlers) {
                if (evolvedEntity == null && !evolvingHandler.isStatic()) {
                    // An instance handler cannot run without an instance to invoke it on.
                    continue;
                }
                var handler = evolvingHandler.member();
                var convertedEvent = event.withConvertedPayload(handler.payloadType(), converter);
                var contextWithEntity = ActiveEntity.addToContext(context, evolvedEntity);
                if (!handler.canHandle(convertedEvent, contextWithEntity)) {
                    continue;
                }
                if (evolvedEntity != null) {
                    assertHandlerCanRunOn(handler, previous, evolvedEntity, event);
                }
                previous = handler;
                var interceptor = evolvedEntity == null
                        ? interceptorsWhileAbsent
                        : inspector.chainedInterceptor(listenerType);
                var result = interceptor.handle(convertedEvent, contextWithEntity, evolvedEntity, handler)
                                        .first()
                                        .asCompletableFuture()
                                        .join();
                evolvedEntity = nextState(result, evolvedEntity, handler, evolvingHandler.declaresState(), event);
            }

            return evolvedEntity;
        } catch (StateEvolvingException e) {
            throw e;
        } catch (Exception e) {
            throw new StateEvolvingException(
                    "Failed to apply event [" + event.type() + "] in order to evolve [" + listenerType + "] state",
                    e
            );
        }
    }

    private Map<Class<?>, Map<QualifiedName, List<EvolvingHandler<E>>>> indexHandlersByEntityType(
            MessageTypeResolver messageTypeResolver
    ) {
        return inspector.getAllHandlers().entrySet().stream()
                        .collect(Collectors.toUnmodifiableMap(
                                Map.Entry::getKey,
                                entry -> indexHandlersByEventName(entry.getKey(), entry.getValue(), messageTypeResolver)
                        ));
    }

    private Map<QualifiedName, List<EvolvingHandler<E>>> indexHandlersByEventName(
            Class<?> type,
            Collection<MessageHandlingMember<? super E>> handlers,
            MessageTypeResolver messageTypeResolver
    ) {
        return handlers.stream()
                       .filter(handler -> handler.canHandleMessageType(EventMessage.class))
                       .<MessageHandlingMember<? super E>>flatMap(handler -> SealedPayloadSplitter.split(
                               handler, messageTypeResolver,
                               HandlerAttributes.EVENT_NAME, HandlerAttributes.EVENT_LOCAL_NAME
                       ).stream())
                       .collect(Collectors.groupingBy(
                               handler -> EventHandlingMember.qualifiedNameOf(handler, messageTypeResolver)
                       ))
                       .entrySet().stream()
                       .collect(Collectors.toUnmodifiableMap(
                               Map.Entry::getKey,
                               entry -> onePerDispatchTargetParentFirst(
                                       type, onePayloadTypePerMethod(entry.getKey(), entry.getValue())
                               ).stream().map(this::toEvolvingHandler).toList()
                       ));
    }

    private EvolvingHandler<E> toEvolvingHandler(MessageHandlingMember<? super E> handler) {
        boolean isStatic = isStatic(handler);
        boolean declaresState = isStatic && declaresStateParameter(handler.unwrap(Method.class).orElseThrow());
        if (declaresState) {
            assertReturnsNextState(handler.unwrap(Method.class).orElseThrow());
        }
        return new EvolvingHandler<>(handler, isStatic, declaresState);
    }

    /**
     * Whether the given {@code static} handler declares a parameter, after the payload, that receives the entity state.
     * Such a handler cannot be resolved without that state, so it never existed before static handlers could receive
     * the state, and only such a handler follows the next state rules.
     */
    private static boolean declaresStateParameter(Method method) {
        return Arrays.stream(method.getParameterTypes())
                     .skip(1)
                     .anyMatch(type -> ActiveEntityParameterResolverFactory.isEntityTyped(type,
                                                                                          method.getDeclaringClass()));
    }

    private static boolean isStatic(MessageHandlingMember<?> member) {
        return member.unwrap(Method.class).map(m -> Modifier.isStatic(m.getModifiers())).orElse(false);
    }

    /**
     * Returns the chain of the {@code static} interceptors declared for the given {@code type}, the only interceptors
     * that can run while the entity does not exist yet.
     */
    private MessageHandlerInterceptorMemberChain<E> staticInterceptorsOf(Class<?> type) {
        List<MessageHandlingMember<? super E>> staticInterceptors =
                inspector.getAllInterceptors().getOrDefault(type, Collections.emptySortedSet()).stream()
                         .filter(AnnotationBasedEntityEvolvingComponent::isStatic)
                         .toList();
        return staticInterceptors.isEmpty()
                ? NoMoreInterceptors.instance()
                : new ChainedMessageHandlerInterceptorMember<>(staticInterceptors.iterator());
    }

    /**
     * Rejects a {@code static} event sourcing handler with a state parameter whose return type cannot be the next
     * entity state, such as {@code void}. The return type is compared with the declaring type rather than this
     * component's entity type, so a handler on a polymorphic super type may return one concrete subtype.
     */
    private static void assertReturnsNextState(Method method) {
        Class<?> returnType = method.getReturnType();
        Class<?> declaringType = method.getDeclaringClass();
        if (!returnType.isAssignableFrom(declaringType) && !declaringType.isAssignableFrom(returnType)) {
            throw new UnsupportedHandlerException(
                    "Static event sourcing handler [" + method + "] declares [" + returnType.getName()
                            + "]. Return the next entity state compatible with [" + declaringType.getName()
                            + "], or use an instance handler to mutate the current entity.",
                    method
            );
        }
    }

    /**
     * Returns the given {@code handlers} after checking that no method receives events of the given {@code name} as
     * two payload types, as {@link #onePerDispatchTargetParentFirst(Class, List)} would keep only one of them. Two
     * subtypes of a sealed parameter that resolve to the same name cause this.
     */
    private static <H extends MessageHandlingMember<?>> List<H> onePayloadTypePerMethod(QualifiedName name,
                                                                                        List<H> handlers) {
        Map<Method, Class<?>> payloadTypes = new HashMap<>();
        for (H handler : handlers) {
            handler.unwrap(Method.class).ifPresent(method -> {
                Class<?> registered = payloadTypes.putIfAbsent(method, handler.payloadType());
                if (registered != null && registered != handler.payloadType()) {
                    throw new UnsupportedHandlerException(
                            "The handler " + handler.signature() + " would receive events named [" + name
                                    + "] as both " + registered.getName() + " and " + handler.payloadType().getName()
                                    + ", so it cannot tell which type to convert them to. Give each type a distinct"
                                    + " name, for example with @Event(name = ...).",
                            method
                    );
                }
            });
        }
        return handlers;
    }

    /**
     * Keeps one handler per method that Java would actually run on the given entity type, the one declared by the most
     * specific type, and orders them parent handlers first. Handlers whose methods are overridden by a method without
     * the annotation therefore still run exactly once, through virtual dispatch.
     */
    private List<MessageHandlingMember<? super E>> onePerDispatchTargetParentFirst(
            Class<?> entityType,
            List<MessageHandlingMember<? super E>> handlers
    ) {
        // Sorting before merging lets an override take the position of the handler it overrides, as merging keeps
        // the position where a dispatch target first appears. The sort is stable, keeping the inspector's order among
        // handlers declared on equally specific types.
        List<MessageHandlingMember<? super E>> parentFirst = handlers.stream()
                                                                     .sorted(LEAST_SPECIFIC_DECLARING_TYPE_FIRST)
                                                                     .toList();
        return ReflectionUtils.uniqueByDispatchTarget(entityType, parentFirst, handler -> handler.unwrap(Method.class));
    }

    private static Optional<Class<?>> declaringClass(MessageHandlingMember<?> handler) {
        return handler.unwrap(Member.class).map(Member::getDeclaringClass);
    }

    private static int declaringTypeSpecificity(MessageHandlingMember<?> handler) {
        // A subtype always has more supertypes than any of its supertypes, for classes and interfaces alike
        return declaringClass(handler).map(type -> ReflectionUtils.allSupertypes(type).size()).orElse(0);
    }

    private void assertHandlerCanRunOn(MessageHandlingMember<? super E> handler,
                                       @Nullable MessageHandlingMember<? super E> previous,
                                       E evolvedEntity,
                                       EventMessage event) {
        Optional<Class<?>> declaringClass = declaringClass(handler);
        if (declaringClass.isPresent() && !declaringClass.get().isInstance(evolvedEntity)) {
            // The first handler always fits the entity it receives, so a failing check has a previous handler
            throw new IllegalStateException(
                    "Cannot apply [" + event.type() + "]: [" + (previous == null ? "?" : shortName(previous))
                            + "] returned [" + evolvedEntity.getClass().getSimpleName() + "], but the next handler ["
                            + shortName(handler) + "] requires [" + declaringClass.get().getSimpleName()
                            + "] or a subtype. Move the type change to the last handler or return a compatible entity."
            );
        }
    }

    private static String shortName(MessageHandlingMember<?> handler) {
        return handler.unwrap(Method.class)
                      .map(method -> method.getDeclaringClass().getSimpleName() + "." + method.getName())
                      .orElseGet(handler::signature);
    }

    /**
     * Returns the entity state after the given {@code handler} ran: the entity it returned, or {@code existing} when it
     * returned anything else. A static handler with a state parameter always returns the next state, so a value that
     * is not an entity is rejected, and a {@code null} declines to create the entity while it does not exist yet, and
     * is rejected once it exists.
     */
    @Nullable
    private E nextState(MessageStream.@Nullable Entry<?> potentialEntityFromStream,
                        @Nullable E existing,
                        MessageHandlingMember<? super E> handler,
                        boolean declaresState,
                        EventMessage event) {
        Object resultPayload = potentialEntityFromStream == null ? null : potentialEntityFromStream.message().payload();
        if (resultPayload != null && entityType.isAssignableFrom(resultPayload.getClass())) {
            Class<?> resultType = resultPayload.getClass();
            if (!evolvableTypes.contains(resultType)) {
                throw new StateEvolvingException(
                        ("Cannot apply [%s]: [%s] returned [%s], which is not the entity type [%s] or a registered "
                                + "concrete type. List it in @EventSourcedEntity(concreteTypes = ...) or make the "
                                + "entity type sealed.")
                                .formatted(
                                        event.type(),
                                        handler.signature(),
                                        resultType.getName(),
                                        entityType.getName()
                                )
                );
            }
            //noinspection unchecked
            return (E) entityType.cast(resultPayload);
        }
        if (declaresState && resultPayload != null) {
            throw new StateEvolvingException(
                    "Cannot apply [" + event.type() + "]: static event sourcing handler [" + handler.signature()
                            + "] returned [" + resultPayload.getClass().getName() + "], which is not an ["
                            + entityType.getName() + "]. Return the next entity state.");
        }
        if (declaresState && existing != null) {
            throw new StateEvolvingException(
                    "A static event sourcing handler returned null for an existing [" + entityType.getName()
                            + "] entity. An entity that exists cannot be removed by returning null; "
                            + "model end-of-life as a terminal state instead.");
        }
        return existing;
    }

    @Override
    public Set<QualifiedName> supportedEvents() {
        return handlersByEntityType.values().stream()
                                  .flatMap(handlers -> handlers.keySet().stream())
                                  .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * A {@link MessageHandlingMember} together with whether it is {@code static} and declares a state parameter,
     * determined once at construction rather than on every event. Only a static handler can run while the entity does
     * not exist yet, and only a static handler with a state parameter follows the next state rules.
     *
     * @param member        the handler to invoke
     * @param isStatic      whether the handler is a {@code static} method
     * @param declaresState whether the handler is {@code static} and declares a parameter receiving the entity state
     * @param <E>           the entity type
     */
    private record EvolvingHandler<E>(MessageHandlingMember<? super E> member, boolean isStatic,
                                      boolean declaresState) {

    }
}
