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

package org.axonframework.eventsourcing.annotation.reflection;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.ObjectUtils;
import org.axonframework.common.ReflectionUtils;
import org.axonframework.common.TypeReflectionUtils;
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.eventsourcing.EntityMissingAfterFirstEventException;
import org.axonframework.eventsourcing.EventSourcedEntityFactory;
import org.axonframework.messaging.core.Context;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.SealedTypeNames;
import org.axonframework.messaging.core.annotation.ParameterResolver;
import org.axonframework.messaging.core.annotation.ParameterResolverFactory;
import org.axonframework.messaging.core.annotation.PayloadParameterResolver;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Reflection-based implementation of the {@link EventSourcedEntityFactory} interface. This factory will look for
 * {@link EntityCreator}-annotated constructors and static methods on the entity type and its supertypes to find a
 * suitable constructor or static method to create an entity instance.
 * <p>
 * This class implements the requirements as per the {@link EntityCreator} annotation. It also honors
 * {@link ForcedEntityCreator}-annotated constructors and static methods, invoking them regardless of whether a first
 * event is present, as described on {@link ForcedEntityCreator}.
 * <p>
 * When no creator matches the first event, an {@link AxonConfigurationException} is thrown, and when a creator returns
 * {@code null} for the first event, an {@link EntityMissingAfterFirstEventException} is thrown. Both only apply when
 * the entity declares no {@code static} event sourcing handlers. Otherwise creation is deferred by returning
 * {@code null}, allowing a static event sourcing handler to create the entity from the event instead. For the same
 * reason, an entity without any {@link EntityCreator} is only accepted when it declares static event sourcing
 * handlers.
 * <p>
 * A creator with a sealed payload parameter creates the entity from every concrete subtype. When several creators match
 * an event, one that matches it without its sealed parameter goes first, then the one with the narrowest sealed
 * parameter. When that leaves several sealed creators with the most parameters, an {@link AxonConfigurationException} is
 * thrown. This class is thread-safe.
 *
 * @param <E>  The type of entity to create.
 * @param <ID> The type of identifier used by the entity.
 * @author Mitchell Herrijgers
 * @since 5.0.0
 */
public class AnnotationBasedEventSourcedEntityFactory<E, ID> implements EventSourcedEntityFactory<ID, E> {

    private static final Logger logger = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    private final Context.ResourceKey<ID> ID_KEY = Context.ResourceKey.withLabel("EventSourcedEntityFactory.id");

    private final Class<E> entityType;
    private final Set<Class<? extends E>> types;
    private final Class<ID> idType;
    private final List<ScannedEntityCreator> creators = new ArrayList<>();
    private final IdTypeParameterResolver idTypeParameterResolver = new IdTypeParameterResolver();
    private final ParameterResolverFactory resolverFactory;
    private final MessageTypeResolver messageTypeResolver;
    private final EventConverter converter;
    private final boolean declaresStaticEventHandler;

    /**
     * Instantiate an annotation-based {@link EventSourcedEntityFactory} for the given concrete {@code entityType}. When
     * using a polymorphic entity type, you can use the
     * {@link #AnnotationBasedEventSourcedEntityFactory(Class, Class, Set, ParameterResolverFactory,
     * MessageTypeResolver, EventConverter)}, so that all subtypes of the entity type will be scanned for static methods
     * and constructors.
     *
     * @param entityType               The type of the entity to create. Must be concrete.
     * @param idType                   The type of the identifier used by the entity.
     * @param parameterResolverFactory The factory to use to resolve parameters.
     * @param messageTypeResolver      The factory to use to resolve the payload type.
     * @param converter                The converter to use for converting event payloads to the handler's expected
     *                                 type.
     */
    public AnnotationBasedEventSourcedEntityFactory(Class<E> entityType,
                                                    Class<ID> idType,
                                                    ParameterResolverFactory parameterResolverFactory,
                                                    MessageTypeResolver messageTypeResolver,
                                                    EventConverter converter
    ) {
        this(entityType, idType, Collections.emptySet(), parameterResolverFactory, messageTypeResolver, converter);
    }

    /**
     * Instantiate a reflection-based {@link EventSourcedEntityFactory} for the given super {@code entityType}, with the
     * given {@code subTypes}. The {@code subTypes} must be concrete types that extend the {@code entityType}. The
     * factory will look for static methods and constructors on the {@code subTypes} and their supertypes to find a
     * suitable constructor or static method to create an entity instance. Creating an entity whose class is neither
     * the {@code entityType} nor one of the {@code subTypes} fails with an {@link AxonConfigurationException}, as the
     * entity model has no event handlers for it.
     *
     * @param entityType               The type of the entity to create. Can be abstract.
     * @param idType                   The type of the identifier used by the entity.
     * @param subTypes                 The concrete types that extend the {@code entityType}.
     * @param parameterResolverFactory The factory to use to resolve parameters.
     * @param messageTypeResolver      The factory to use to resolve the payload type.
     * @param converter                The converter to use for converting event payloads to the handler's expected
     *                                 type.
     */
    public AnnotationBasedEventSourcedEntityFactory(Class<E> entityType,
                                                    Class<ID> idType,
                                                    Set<Class<? extends E>> subTypes,
                                                    ParameterResolverFactory parameterResolverFactory,
                                                    MessageTypeResolver messageTypeResolver,
                                                    EventConverter converter
    ) {
        this.entityType = Objects.requireNonNull(entityType, "The entityType must not be null.");
        this.types = new HashSet<>(subTypes);
        types.add(entityType);
        this.idType = Objects.requireNonNull(idType, "The idType must not be null.");

        this.resolverFactory = Objects.requireNonNull(parameterResolverFactory,
                                                      "The parameterResolverFactory must not be null.");
        this.messageTypeResolver = Objects.requireNonNull(messageTypeResolver,
                                                          "The messageTypeResolver must not be null.");
        this.converter = Objects.requireNonNull(converter, "The converter must not be null.");
        this.declaresStaticEventHandler = !isPolymorphic() && scanForStaticEventHandlers();

        initialize();
    }

    private void initialize() {
        scanMethods();
        scanConstructors();
        validate();
    }

    private boolean isPolymorphic() {
        return types.size() > 1;
    }

    private void validate() {
        if (creators.isEmpty() && isPolymorphic()) {
            throw new AxonConfigurationException(
                    ("No @EntityCreator present on polymorphic entity of type [%s]. A static @EventSourcingHandler "
                            + "cannot create a polymorphic entity, so declare an @EntityCreator.")
                            .formatted(entityType.getName()));
        }
        if (creators.isEmpty() && !declaresStaticEventHandler) {
            throw new AxonConfigurationException(
                    "No @EntityCreator present on entity of type [%s], nor any static @EventSourcingHandler. Can not initialize AnnotationBasedEventSourcedEntityFactory.".formatted(
                            entityType.getName()));
        }
    }

    private boolean scanForStaticEventHandlers() {
        return types.stream()
                    .flatMap(type -> StreamSupport.stream(ReflectionUtils.methodsOf(type).spliterator(), false))
                    .anyMatch(method -> Modifier.isStatic(method.getModifiers())
                            && AnnotationUtils.isAnnotationPresent(method, EventHandler.class)
                            && canReturnEntity(method));
    }

    private static boolean canReturnEntity(Method method) {
        Class<?> returnType = method.getReturnType();
        Class<?> declaringType = method.getDeclaringClass();
        return returnType.isAssignableFrom(declaringType) || declaringType.isAssignableFrom(returnType);
    }

    private void scanConstructors() {
        types.stream()
             .flatMap(type -> Arrays.stream(type.getDeclaredConstructors()))
             .filter(constructor -> AnnotationUtils.isAnnotationPresent(constructor, EntityCreator.class))
             .distinct()
             .forEach(this::addEntityCreatorExecutable);
    }

    private void scanMethods() {
        types.stream()
             .flatMap(type -> StreamSupport.stream(ReflectionUtils.methodsOf(type).spliterator(), false))
             .filter(method -> AnnotationUtils.isAnnotationPresent(method, EntityCreator.class))
             .distinct()
             .forEach(this::addEntityCreatorMethod);
    }

    private void addEntityCreatorMethod(Method method) {
        if (!Modifier.isStatic(method.getModifiers())) {
            throw new AxonConfigurationException("Method-based @EntityCreator must be static. Found method: %s".formatted(
                    method));
        }
        if (!this.entityType.isAssignableFrom(method.getReturnType())) {
            throw new AxonConfigurationException(
                    "Method-based @EntityCreator must return the entity type or a subtype. Found method: [%s]".formatted(
                            method));
        }
        addEntityCreatorExecutable(method);
    }

    private void addEntityCreatorExecutable(Executable executable) {
        boolean forced = AnnotationUtils.isAnnotationPresent(executable, ForcedEntityCreator.class);
        String[] payloadQualifiedNamesAttribute = AnnotationUtils
                .findAnnotationAttribute(executable, EntityCreator.class, "payloadQualifiedNames")
                .map(o -> (String[]) o)
                // This would have been caught by the validation
                .orElseThrow();

        List<QualifiedName> payloadQualifiedNames = Arrays
                .stream(payloadQualifiedNamesAttribute)
                .map(QualifiedName::new)
                .collect(Collectors.toList());
        ParameterResolver<?>[] parameterResolvers = new ParameterResolver[executable.getParameterCount()];
        boolean hasMessageParameter = false;
        Class<?> concreteIdType = null;
        Class<?> expectedPayloadRepresentation = null;
        Map<QualifiedName, ? extends Class<?>> sealedPayloadTypes = Map.of();

        for (int i = 0; i < executable.getParameterCount(); i++) {
            Class<?> parameterType = executable.getParameterTypes()[i];

            // Check the parameter type for the ID type and assign our special IdTypeParameterResolver
            if (AnnotationUtils.isAnnotationPresent(executable.getParameters()[i], InjectEntityId.class)) {
                if (concreteIdType != null && !concreteIdType.isAssignableFrom(parameterType)) {
                    throw new AxonConfigurationException(
                            "The @InjectEntityId annotation can only be used on a single parameter of type [%s] or a subtype. Found [%s] on parameter %d of method [%s]"
                                    .formatted(concreteIdType, parameterType.getName(), i, executable));
                }
                parameterResolvers[i] = idTypeParameterResolver;
                concreteIdType = idType;
                continue;
            }
            if (Message.class.isAssignableFrom(parameterType)) {
                hasMessageParameter = true;
            }

            ParameterResolver<?> instance = resolverFactory.createInstance(executable, executable.getParameters(), i);
            if (instance == null) {
                throw new AxonConfigurationException(
                        "Could not resolve parameter [%d] of [%s]. No suitable ParameterResolver found for type [%s]"
                                .formatted(i, executable, parameterType.getName()));
            }
            if (instance instanceof PayloadParameterResolver payloadParameterResolver) {
                if (expectedPayloadRepresentation != null) {
                    throw new AxonConfigurationException("The method [%s] has multiple payload parameters".formatted(
                            executable));
                }
                expectedPayloadRepresentation = payloadParameterResolver.supportedPayloadType();
                if (payloadQualifiedNames.isEmpty()) {
                    sealedPayloadTypes = sealedPayloadTypesOf(executable, i, expectedPayloadRepresentation);
                }
            }
            parameterResolvers[i] = instance;
        }

        payloadQualifiedNames.addAll(sealedPayloadTypes.keySet());
        if (payloadQualifiedNames.isEmpty()) {
            // Let's find if we have a PayloadParameterResolver
            Arrays.stream(parameterResolvers)
                  .filter(p -> p instanceof PayloadParameterResolver)
                  .findFirst()
                  .map(prr -> messageTypeResolver.resolveOrThrow(prr.supportedPayloadType()))
                  .ifPresent(messageType -> payloadQualifiedNames.add(messageType.qualifiedName()));
        }

        creators.add(new ScannedEntityCreator(executable,
                                              parameterResolvers,
                                              payloadQualifiedNames,
                                              concreteIdType,
                                              expectedPayloadRepresentation,
                                              sealedPayloadTypes,
                                              hasMessageParameter,
                                              forced));
    }

    /**
     * Returns the types to convert the payload of an event to by the name of that event: the given {@code payloadType}
     * and its concrete subtypes, or an empty map when it is not sealed.
     */
    private Map<QualifiedName, ? extends Class<?>> sealedPayloadTypesOf(Executable executable,
                                                                        int parameterIndex,
                                                                        Class<?> payloadType) {
        Map<QualifiedName, ? extends Class<?>> payloadTypes;
        try {
            payloadTypes = SealedTypeNames.payloadTypesByName(payloadType, messageTypeResolver);
        } catch (IllegalArgumentException | AxonConfigurationException e) {
            throw new AxonConfigurationException(
                    "The @EntityCreator [%s] cannot create an entity from the sealed type [%s]: %s"
                            .formatted(executable, payloadType.getName(), e.getMessage()), e);
        }
        if (!payloadTypes.isEmpty() && TypeReflectionUtils.mayNarrowErasure(
                executable, executable.getParameters()[parameterIndex].getParameterizedType())) {
            throw new AxonConfigurationException(
                    ("The @EntityCreator [%s] cannot create an entity from the sealed type [%s] with a type argument or"
                            + " through a type variable that may narrow it, as its subtypes may not match. Declare the"
                            + " sealed type with unbounded wildcards only, or declare an @EntityCreator per subtype.")
                            .formatted(executable, payloadType.getName()));
        }
        return payloadTypes;
    }

    private Set<ScannedEntityCreator> getMethodsCompatibleWithIdAndNoMessage(ID id) {
        return creators.stream()
                       .filter(method -> method.supportsId(id))
                       .filter(ScannedEntityCreator::isWithoutPayload)
                       .collect(Collectors.toSet());
    }

    private Set<ScannedEntityCreator> getMethodsCompatibleWithIdAndMessage(ID id, EventMessage eventMessage) {
        return creators.stream()
                       .filter(creator -> creator.supportsId(id))
                       .filter(creator -> creator.hasPayload(eventMessage.type().qualifiedName()))
                       .collect(Collectors.toSet());
    }

    private ScannedEntityCreator findMostSpecificMethod(ID id,
                                                        @Nullable EventMessage eventMessage,
                                                        ProcessingContext context) {
        Set<ScannedEntityCreator> compatibleCreators;

        // If we have an EventMessage, methods taking the payload type of the event message have precedence
        if (eventMessage != null) {
            compatibleCreators = getMethodsCompatibleWithIdAndMessage(id, eventMessage);
            if (compatibleCreators.isEmpty()) {
                compatibleCreators = getMethodsCompatibleWithIdAndNoMessage(id);
            }
        } else {
            compatibleCreators = getMethodsCompatibleWithIdAndNoMessage(id);
        }
        if (compatibleCreators.isEmpty()) {
            if (eventMessage == null) {
                // No first event and no no-arg/id-based creator matched, so the entity does not exist yet.
                // Return no-op ScannedEntityCreator, which defaults to returning null for the entity creation.
                return new ScannedEntityCreator();
            }
            if (declaresStaticEventHandler) {
                // No @EntityCreator matched the first event, but a static event sourcing handler may create the
                // entity from it. Defer creation by returning a no-op that yields null.
                if (logger.isDebugEnabled()) {
                    logger.debug("No @EntityCreator matched id [{}] and event [{}]. "
                                         + "Deferring creation to static event sourcing handlers.",
                                 id, eventMessage.type());
                }
                return new ScannedEntityCreator();
            }
            StringBuilder message = new StringBuilder(
                    "No suitable @EntityCreator found for id: [%s] and event message [%s]. Candidates were:"
                            .formatted(id, ObjectUtils.getOrDefault(eventMessage, Message::type, "none")));
            creators.forEach(creator -> message.append("\n - ").append(creator));
            throw new AxonConfigurationException(message.toString());
        }
        Set<ScannedEntityCreator> matchingCreators = compatibleCreators
                .stream()
                .filter(e -> {
                    var convertedContext = e.mapContextWithMessageIfNecessary(context);
                    return e.parametersMatch(convertedContext);
                })
                .collect(Collectors.toSet());
        if (matchingCreators.isEmpty()) {
            // Create a message explaining which parameters could not be resolved of which candidate.
            StringBuilder message = new StringBuilder(
                    "No @EntityCreator matched for entity id: [%s] and event message [%s]. Candidates were:\n".formatted(
                            id,
                            eventMessage));
            for (ScannedEntityCreator compatibleCreator : compatibleCreators) {
                List<Integer> unresolvableParameterIndices = compatibleCreator
                        .getUnresolvableParameterIndices(context);
                message.append(" - [%s] could not resolve parameters indices: %s\n".formatted(compatibleCreator,
                                                                                              unresolvableParameterIndices));
            }
            message.append(
                    "\n\nPlease ensure that the parameters can be resolved by the ParameterResolverFactory implementations on the classpath.");
            throw new AxonConfigurationException(message.toString());
        }
        List<ScannedEntityCreator> candidates =
                matchingCreators.stream()
                                .filter(creator -> matchingCreators.stream().noneMatch(
                                        other -> creator.yieldsTo(other, eventMessage)
                                ))
                                .sorted(Comparator.comparingInt(ScannedEntityCreator::getParameterCount).reversed())
                                .toList();
        ScannedEntityCreator mostSpecific = candidates.getFirst();
        if (mostSpecific.matchesAsSubtype(eventMessage)) {
            List<String> ties = candidates.stream()
                                          .filter(c -> c.getParameterCount() == mostSpecific.getParameterCount())
                                          .map(ScannedEntityCreator::toString)
                                          .sorted()
                                          .toList();
            if (ties.size() > 1) {
                throw new AxonConfigurationException(
                        ("Several @EntityCreators with a sealed parameter match event message [%s], and none of them is"
                                + " more specific. Declare an @EntityCreator for this event itself. Candidates were:"
                                + "\n - %s").formatted(eventMessage.type(), String.join("\n - ", ties)));
            }
        }
        return mostSpecific;
    }

    @Nullable
    @Override
    public E create(ID id, @Nullable EventMessage firstEventMessage, ProcessingContext context) {
        ProcessingContext preparedContext = context.withResource(ID_KEY, id);
        if (firstEventMessage != null) {
            preparedContext = Message.addToContext(preparedContext, firstEventMessage);
        }
        E entity = findMostSpecificMethod(id, firstEventMessage, preparedContext)
                .invoke(id, firstEventMessage, preparedContext);
        if (entity != null && !types.contains(entity.getClass())) {
            throw new AxonConfigurationException(
                    ("The @EntityCreator for entity type [%s] returned an instance of [%s], which the entity model"
                            + " does not know, so its event handlers would never run. List the class in"
                            + " @EventSourcedEntity(concreteTypes = ...)%s.")
                            .formatted(entityType.getName(),
                                       entity.getClass().getName(),
                                       entityType.isSealed() ? "" : " or make the entity type sealed")
            );
        }
        return entity;
    }

    /**
     * Represents a scanned factory method, ready to be invoked. This class is immutable and thread-safe.
     */
    private class ScannedEntityCreator {

        private final Executable executable;
        private final ParameterResolver<?>[] parameterResolvers;
        private final List<QualifiedName> payloadQualifiedNames;
        private final @Nullable Class<?> concreteIdType;
        private final @Nullable Class<?> expectedPayloadRepresentation;
        private final Map<QualifiedName, ? extends Class<?>> sealedPayloadTypes;
        private final boolean hasMessageParameter;
        private final boolean forced;
        private final boolean noOp;

        /**
         * Constructs a no-op variant of the {@code ScannedEntityCreator}, enforcing {@code null} to be returned from
         * the {@link ScannedEntityCreator#invoke(Object, EventMessage, ProcessingContext)} operation.
         */
        @SuppressWarnings("DataFlowIssue")
        private ScannedEntityCreator() {
            this.executable = null;
            this.parameterResolvers = null;
            this.payloadQualifiedNames = null;
            this.concreteIdType = null;
            this.expectedPayloadRepresentation = null;
            this.sealedPayloadTypes = Map.of();
            this.hasMessageParameter = false;
            this.forced = false;
            this.noOp = true;
        }

        private ScannedEntityCreator(
                Executable executable,
                ParameterResolver<?>[] parameterResolvers,
                List<QualifiedName> payloadQualifiedNames,
                @Nullable Class<?> concreteIdType,
                @Nullable Class<?> expectedPayloadRepresentation,
                Map<QualifiedName, ? extends Class<?>> sealedPayloadTypes,
                boolean hasMessageParameter,
                boolean forced
        ) {
            ReflectionUtils.ensureAccessible(executable);
            this.executable = executable;
            this.parameterResolvers = parameterResolvers;
            this.payloadQualifiedNames = payloadQualifiedNames;
            this.concreteIdType = concreteIdType;
            this.expectedPayloadRepresentation = expectedPayloadRepresentation;
            this.sealedPayloadTypes = sealedPayloadTypes;
            this.hasMessageParameter = hasMessageParameter;
            this.forced = forced;
            this.noOp = false;
        }

        private @Nullable E invoke(ID id, @Nullable EventMessage firstEventMessage, ProcessingContext context) {
            if (noOp || (!forced && isNoArgOrIdBasedCreatorWithoutFirstEvent(firstEventMessage))) {
                return null;
            }

            ProcessingContext contextWithId = context.withResource(ID_KEY, id);
            ProcessingContext convertedContext = mapContextWithMessageIfNecessary(contextWithId);

            CompletableFuture<?>[] resolvedParams =
                    Arrays.stream(parameterResolvers)
                          .map(resolver -> tryResolveParameterValue(resolver, convertedContext))
                          .toArray(CompletableFuture[]::new);

            E entity = CompletableFuture.allOf(resolvedParams)
                                        .thenApply(v -> Arrays.stream(resolvedParams)
                                                              .map(CompletableFuture::resultNow)
                                                              .toArray())
                                        .thenApply(this::constructEntityWithArguments)
                                        .join();
            if (entity == null && firstEventMessage != null && !declaresStaticEventHandler) {
                // This creator accepted the first event but did not create the entity, and no static event sourcing
                // handler can create it instead.
                throw new EntityMissingAfterFirstEventException(id);
            }
            return entity;
        }

        private CompletableFuture<?> tryResolveParameterValue(
                ParameterResolver<?> parameterResolver,
                ProcessingContext context
        ) {
            try {
                return parameterResolver.resolveParameterValue(context);
            } catch (Exception e) {
                return CompletableFuture.failedFuture(e);
            }
        }

        /**
         * Returns {@code true} when this {@link EntityCreator} annotated {@link Executable} (a {@link Constructor} or a
         * static factory {@link java.lang.reflect.Method}) has no parameters beyond {@link InjectEntityId}-annotated
         * ones, and no {@code firstEventMessage} is present, indicating that the entity has never been created by an
         * event and therefore does not exist.
         * <p>
         * Concretely, this returns {@code true} when both conditions hold:
         * <ul>
         *   <li>every parameter resolver is an {@link IdTypeParameterResolver} (covers both zero-arg creators and
         *       creators whose only parameters are {@link InjectEntityId}-annotated)</li>
         *   <li>{@code firstEventMessage} is {@code null}</li>
         * </ul>
         * <p>
         * The {@link #invoke(Object, EventMessage, ProcessingContext)} operation ignores this outcome for
         * {@link ForcedEntityCreator}-annotated creators, since those are invoked regardless of whether a first event
         * is present.
         *
         * @param firstEventMessage the first {@link EventMessage}, if any, for the entity that is about to be
         *                          constructed
         * @return {@code true} when the creator requires no event to produce an entity but no event was supplied,
         * meaning the entity does not exist yet
         */
        private boolean isNoArgOrIdBasedCreatorWithoutFirstEvent(@Nullable EventMessage firstEventMessage) {
            return firstEventMessage == null
                    && Arrays.stream(parameterResolvers).allMatch(r -> r == idTypeParameterResolver);
        }

        private boolean supportsId(ID id) {
            return concreteIdType == null || concreteIdType.isAssignableFrom(id.getClass());
        }

        private int getParameterCount() {
            return parameterResolvers.length;
        }

        private boolean parametersMatch(ProcessingContext processingContext) {
            return Arrays.stream(parameterResolvers)
                         .allMatch(f -> f.matches(processingContext));
        }

        private boolean isWithoutPayload() {
            return payloadQualifiedNames.isEmpty() && !hasMessageParameter;
        }

        private boolean hasPayload(QualifiedName qualifiedName) {
            if (payloadQualifiedNames.isEmpty()) {
                // If we have no payload qualified names, we can only match if the method has a message parameter
                return hasMessageParameter;
            }
            return payloadQualifiedNames.contains(qualifiedName);
        }

        /**
         * Whether the {@code other} creator goes before this one for the given {@code event}, when both match it. A
         * creator that matches only because its parameter is sealed goes after any other creator, and after one with a
         * narrower sealed parameter.
         */
        private boolean yieldsTo(ScannedEntityCreator other, @Nullable Message event) {
            return matchesAsSubtype(event)
                    && (!other.matchesAsSubtype(event)
                    || (expectedPayloadRepresentation != other.expectedPayloadRepresentation
                    && expectedPayloadRepresentation.isAssignableFrom(other.expectedPayloadRepresentation)));
        }

        private boolean matchesAsSubtype(@Nullable Message event) {
            return event != null && payloadTypeFor(event) != expectedPayloadRepresentation;
        }

        private @Nullable Class<?> payloadTypeFor(Message event) {
            Class<?> sealedPayloadType = sealedPayloadTypes.get(event.type().qualifiedName());
            return sealedPayloadType != null ? sealedPayloadType : expectedPayloadRepresentation;
        }

        @SuppressWarnings("unchecked")
        private E constructEntityWithArguments(Object[] args) {
            try {
                return (E) switch (executable) {
                    case Constructor<?> c -> c.newInstance(args);
                    case Method method -> method.invoke(null, args);
                };
            } catch (Exception e) {
                throw new AxonConfigurationException("Failed to invoke entity initializer", e);
            }
        }

        private List<Integer> getUnresolvableParameterIndices(ProcessingContext processingContext) {
            return StreamSupport.stream(Arrays.spliterator(parameterResolvers), false)
                                .filter(p -> !p.matches(processingContext))
                                .map(p -> Arrays.asList(parameterResolvers).indexOf(p))
                                .collect(Collectors.toList());
        }

        @Override
        public String toString() {
            return ReflectionUtils.getMemberGenericString(executable);
        }

        public ProcessingContext mapContextWithMessageIfNecessary(ProcessingContext context) {
            Message eventMessage = Message.fromContext(context);
            if (eventMessage != null && expectedPayloadRepresentation != null) {
                var convertedEvent = eventMessage.withConvertedPayload(payloadTypeFor(eventMessage), converter);
                return Message.addToContext(context, convertedEvent);
            }
            return context;
        }
    }

    /**
     * Internal parameter resolver for the ID parameter on a {@link EntityCreator}. Will get the {@code ID_KEY} resource
     * from the context and return it as the parameter value.
     */
    private class IdTypeParameterResolver implements ParameterResolver<ID> {

        @Override
        public CompletableFuture<ID> resolveParameterValue(ProcessingContext processingContext) {
            return CompletableFuture.completedFuture(processingContext.getResource(ID_KEY));
        }

        @Override
        public boolean matches(ProcessingContext processingContext) {
            return processingContext.containsResource(ID_KEY);
        }
    }
}
