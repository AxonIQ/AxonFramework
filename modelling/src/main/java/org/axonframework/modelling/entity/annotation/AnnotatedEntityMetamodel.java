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

package org.axonframework.modelling.entity.annotation;

import org.axonframework.common.Assert;
import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.ReflectionUtils;
import org.axonframework.common.StringUtils;
import org.axonframework.common.annotation.Internal;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.common.infra.DescribableComponent;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.CommandResultMessage;
import org.axonframework.messaging.commandhandling.GenericCommandResultMessage;
import org.axonframework.messaging.commandhandling.NoHandlerForCommandException;
import org.axonframework.messaging.commandhandling.annotation.CommandHandlingMember;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.annotation.AnnotatedHandlerInspector;
import org.axonframework.messaging.core.annotation.HandlerDefinition;
import org.axonframework.messaging.core.annotation.MessageHandlingMember;
import org.axonframework.messaging.core.annotation.ParameterResolverFactory;
import org.axonframework.messaging.core.conversion.MessageConverter;
import org.axonframework.messaging.core.interception.annotation.ChainedMessageHandlerInterceptorMember;
import org.axonframework.messaging.core.interception.annotation.MessageHandlerInterceptorMemberChain;
import org.axonframework.messaging.core.interception.annotation.NoMoreInterceptors;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandlingMember;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.axonframework.modelling.annotation.AnnotationBasedEntityEvolvingComponent;
import org.axonframework.modelling.annotation.CreateIfMissing;
import org.axonframework.modelling.entity.ConcreteEntityMetamodel;
import org.axonframework.modelling.entity.EntityCommandHandlerInterceptorChain;
import org.axonframework.modelling.entity.EntityMetamodel;
import org.axonframework.modelling.entity.EntityMetamodelBuilder;
import org.axonframework.modelling.entity.PolymorphicEntityMetamodel;
import org.axonframework.modelling.entity.child.EntityChildMetamodel;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Stream;

import static java.util.Objects.requireNonNull;
import static org.axonframework.common.ReflectionUtils.collectMethodsAndFields;
import static org.axonframework.common.ReflectionUtils.collectSealedHierarchyIfSealed;
import static org.axonframework.common.annotation.AnnotationUtils.isAnnotationPresent;
import static org.axonframework.common.annotation.AnnotationUtils.isAnnotatedWith;
import static org.axonframework.messaging.core.annotation.AnnotatedHandlerInspector.inspectType;

/**
 * An {@link EntityMetamodel} implementation that uses reflection to inspect the entity. It will detect annotated
 * command- and event-handling methods, as well as child entities annotated with {@link EntityMember}. Everything that
 * is discovered is then registered to a delegate {@link EntityMetamodel}, so that essentially a declared metamodel is
 * built of which it's structure is clearly defined.
 * <p>
 * Besides normal {@link EntityMetamodel} operations, this metamodel also provides a means to
 * {@link #getExpectedRepresentation(QualifiedName) get the expected representation} of a command or event handler based
 * on the {@link QualifiedName} of the message type. This is useful for determining the payload type of a command or
 * event handler when multiple handlers are present for the same message type.
 * <p>
 * NOTE: This class is a complete rewrite of the pre-5.0.0
 * {@code org.axonframework.modelling.command.inspection.AnnotatedAggregateMetaModelFactory}. Both scan the class for
 * annotated methods and fields, but the AnnotatedEntityModel dropped aggregate versioning (conflict resolution), no
 * longer required an id in the entity, and creates a declarative metamodel instead of relying on reflection at
 * runtime.
 * <p>
 * This class is marked {@link Internal} because it is an annotation-scanning implementation detail: it is built by the
 * framework from the entity class and exposes reflection-specific behavior (such as
 * {@link #getExpectedRepresentation(QualifiedName)}) that is not part of the {@link EntityMetamodel} contract. Users
 * should interact with entities through the {@code EntityMetamodel} interface, which can be freely decorated or
 * replaced, rather than depending on this concrete type.
 *
 * @param <E> The type of entity this metamodel describes.
 * @author Mitchell Herrijgers
 * @author Allard Buijze
 * @since 3.1.0
 */
@Internal
public class AnnotatedEntityMetamodel<E> implements EntityMetamodel<E>, DescribableComponent {

    private static final Logger logger = LoggerFactory.getLogger(AnnotatedEntityMetamodel.class);

    private final Class<E> entityType;
    private final EntityMetamodel<E> delegateMetamodel;
    private final ParameterResolverFactory parameterResolverFactory;
    private final HandlerDefinition handlerDefinition;
    private final MessageTypeResolver messageTypeResolver;
    private final MessageConverter messageConverter;
    private final EventConverter eventConverter;
    private final Map<QualifiedName, Class<?>> payloadTypes = new HashMap<>();
    private final List<AnnotatedEntityMetamodel<?>> concreteMetamodels = new LinkedList<>();
    private final List<AnnotatedEntityMetamodel<?>> childMetamodels = new LinkedList<>();
    private final List<QualifiedName> commandsToSkip;
    private final @Nullable Class<?> polymorphicSuperType;
    private final Set<Class<?>> evolvableTypes;
    private final Set<QualifiedName> createIfMissingCommands = new HashSet<>();

    /**
     * Instantiate an annotated {@link EntityMetamodel} of a concrete entity type.
     *
     * @param <E>                      the type of entity this metamodel describes
     * @param entityType               the concrete entity type this metamodel describes
     * @param parameterResolverFactory the {@link ParameterResolverFactory} to use for resolving parameters
     * @param handlerDefinition        the {@link HandlerDefinition} to use for creating handlers from annotated
     *                                 methods
     * @param messageTypeResolver      the {@link MessageTypeResolver} to use for resolving message types from payload
     *                                 classes
     * @param messageConverter         the converter used to convert the {@link CommandMessage#payload()} to the desired
     *                                 format
     * @param eventConverter           the converter used to convert the {@link EventMessage#payload()} to the desired
     *                                 format
     * @return an annotated {@link EntityMetamodel} backed by a {@link ConcreteEntityMetamodel} for the given entity
     * type
     */
    public static <E> AnnotatedEntityMetamodel<E> forConcreteType(
            Class<E> entityType,
            ParameterResolverFactory parameterResolverFactory,
            HandlerDefinition handlerDefinition,
            MessageTypeResolver messageTypeResolver,
            MessageConverter messageConverter,
            EventConverter eventConverter
    ) {
        return new AnnotatedEntityMetamodel<>(
                entityType, Set.of(), parameterResolverFactory, handlerDefinition, messageTypeResolver,
                messageConverter, eventConverter, List.of(), null, Set.<Class<?>>of(entityType)
        );
    }

    /**
     * Instantiate an annotated {@link EntityMetamodel} of a polymorphic sealed entity type. At least one concrete type
     * must exist, as this metamodel is meant to describe a polymorphic entity type with multiple concrete
     * implementations.
     *
     * @param <E>                      the type of the polymorphic entity
     * @param entityType               the polymorphic sealed entity type this metamodel describes
     * @param parameterResolverFactory the {@link ParameterResolverFactory} to use for resolving parameters
     * @param handlerDefinition        the {@link HandlerDefinition} to use for creating handlers from annotated
     *                                 methods
     * @param messageTypeResolver      the {@link MessageTypeResolver} to use for resolving message types from payload
     *                                 classes
     * @param messageConverter         the converter used to convert the {@link CommandMessage#payload()} to the desired
     *                                 format
     * @param eventConverter           the event converter used to convert the {@link EventMessage#payload()} to the
     *                                 desired format
     * @return an annotated {@link EntityMetamodel} backed by a {@link PolymorphicEntityMetamodel} for the given entity
     * type
     * @see AnnotatedEntityMetamodel#forPolymorphicType(Class, Set, ParameterResolverFactory, HandlerDefinition, MessageTypeResolver, MessageConverter, EventConverter)
     */
    public static <E> AnnotatedEntityMetamodel<E> forPolymorphicSealedType(
            Class<E> entityType,
            ParameterResolverFactory parameterResolverFactory,
            HandlerDefinition handlerDefinition, MessageTypeResolver messageTypeResolver,
            MessageConverter messageConverter,
            EventConverter eventConverter
    ) {
        Assert.isTrue(entityType.isSealed(), () -> "The entity type [" + entityType + "] is not sealed.");
        return forPolymorphicType(entityType,
                                  collectSealedHierarchyIfSealed(entityType),
                                  parameterResolverFactory,
                                  handlerDefinition, messageTypeResolver,
                                  messageConverter,
                                  eventConverter
        );
    }

    /**
     * Instantiate an annotated {@link EntityMetamodel} of a polymorphic entity type. At least one concrete type must be
     * supplied, as this metamodel is meant to describe a polymorphic entity type with multiple concrete
     * implementations.
     *
     * @param <E>                      the type of the polymorphic entity
     * @param entityType               the polymorphic entity type this metamodel describes
     * @param concreteTypes            the concrete types of the polymorphic entity type
     * @param parameterResolverFactory the {@link ParameterResolverFactory} to use for resolving parameters
     * @param handlerDefinition        the {@link HandlerDefinition} to use for creating handlers from annotated
     *                                 methods
     * @param messageTypeResolver      the {@link MessageTypeResolver} to use for resolving message types from payload
     *                                 classes
     * @param messageConverter         the converter used to convert the {@link CommandMessage#payload()} to the desired
     *                                 format
     * @param eventConverter           the event converter used to convert the {@link EventMessage#payload()} to the
     *                                 desired format
     * @return an annotated {@link EntityMetamodel} backed by a {@link PolymorphicEntityMetamodel} for the given entity
     * type
     */
    public static <E> AnnotatedEntityMetamodel<E> forPolymorphicType(
            Class<E> entityType,
            Set<Class<? extends E>> concreteTypes,
            ParameterResolverFactory parameterResolverFactory,
            HandlerDefinition handlerDefinition, MessageTypeResolver messageTypeResolver,
            MessageConverter messageConverter,
            EventConverter eventConverter
    ) {
        requireNonNull(concreteTypes, "The concreteTypes may not be null.");
        Assert.isTrue(!concreteTypes.isEmpty(),
                      () -> "The concreteTypes set must not be empty for a polymorphic entity type.");
        Set<Class<?>> evolvableTypes = new HashSet<>(concreteTypes);
        evolvableTypes.add(entityType);
        return new AnnotatedEntityMetamodel<>(
                entityType, concreteTypes, parameterResolverFactory, handlerDefinition, messageTypeResolver,
                messageConverter, eventConverter, List.of(), null, evolvableTypes
        );
    }

    /**
     * Instantiate an annotated {@link EntityMetamodel} of an entity type.
     * <p>
     * If the supplied {@code concreteTypes} is not empty, the entity type is considered polymorphic and will be a
     * {@link PolymorphicEntityMetamodel}. If the entity type is sealed, all concrete types in the sealed hierarchy will
     * be automatically discovered and their event handlers will be registered. If no concrete types are supplied, the
     * entity type is considered concrete and will be a {@link ConcreteEntityMetamodel}.
     *
     * @param entityType               the concrete entity type this metamodel describes
     * @param concreteTypes            the concrete types of the polymorphic entity type
     * @param parameterResolverFactory the {@link ParameterResolverFactory} to use for resolving parameters
     * @param handlerDefinition        the {@link HandlerDefinition} to use for creating handlers from annotated
     *                                 methods
     * @param messageTypeResolver      the {@link MessageTypeResolver} to use for resolving message types from payload
     *                                 classes
     * @param eventConverter           the converter used to convert the {@link EventMessage#payload()} to the desired
     *                                 format
     * @param commandsToSkip           the creational commands to skip when initializing the metamodel. This prevents a
     *                                 concrete implementation from re-registering a creational command handler already
     *                                 registered by the polymorphic super type, which
     *                                 {@link PolymorphicEntityMetamodel} would otherwise reject as a clash between
     *                                 concrete types. Instance command handlers are never skipped: each concrete type
     *                                 re-registers any it inherits, so that its own command handler interceptors still
     *                                 apply when it handles the command directly
     * @param polymorphicSuperType     the polymorphic super type this metamodel is a concrete type of, or {@code null}
     *                                 when it is not a polymorphic entity. Used to ensure registered interceptors
     *                                 aren't added on both the parent and the child entity
     * @param evolvableTypes           the entity type and registered concrete types that a handler may return
     */
    private AnnotatedEntityMetamodel(
            Class<E> entityType,
            Set<Class<? extends E>> concreteTypes,
            ParameterResolverFactory parameterResolverFactory,
            HandlerDefinition handlerDefinition, MessageTypeResolver messageTypeResolver,
            MessageConverter messageConverter,
            EventConverter eventConverter,
            List<QualifiedName> commandsToSkip,
            @Nullable Class<?> polymorphicSuperType,
            Set<Class<?>> evolvableTypes
    ) {
        this.commandsToSkip = requireNonNull(commandsToSkip, "The commandsToSkip may not be null.");
        this.polymorphicSuperType = polymorphicSuperType;
        this.evolvableTypes = Set.copyOf(requireNonNull(evolvableTypes, "The evolvableTypes may not be null."));
        this.entityType = requireNonNull(entityType, "The entityType may not be null.");
        this.parameterResolverFactory = requireNonNull(parameterResolverFactory,
                                                       "The parameterResolverFactory may not be null.");
        this.handlerDefinition = requireNonNull(handlerDefinition, "The handlerDefinition may not be null.");
        this.messageTypeResolver = requireNonNull(messageTypeResolver, "The messageTypeResolver may not be null.");
        this.messageConverter = requireNonNull(messageConverter, "The MessageConverter may not be null.");
        this.eventConverter = requireNonNull(eventConverter, "The EventConverter may not be null.");
        requireNonNull(concreteTypes, "The concreteTypes may not be null.");
        if (!concreteTypes.isEmpty()) {
            this.delegateMetamodel = initializePolymorphicMetamodel(entityType, concreteTypes);
        } else {
            this.delegateMetamodel = initializeConcreteModel(entityType);
        }
        concreteMetamodels.forEach(concrete -> createIfMissingCommands.addAll(concrete.createIfMissingCommands));
        validateCreateIfMissingCommands();
    }

    /**
     * Rejects a {@link CreateIfMissing} marker that can never take effect: on a child entity, which is only reached
     * through an existing parent, or on a handler whose command also has a creational command handler, which handles the
     * command whenever the entity does not exist. Also rejects a marker that one concrete type of a polymorphic entity
     * sets and another one omits for the same command, as the entity is created before its concrete type is known.
     */
    private void validateCreateIfMissingCommands() {
        for (AnnotatedEntityMetamodel<?> child : childMetamodels) {
            if (!child.createIfMissingCommands.isEmpty()) {
                throw new AxonConfigurationException(
                        ("@CreateIfMissing on the command handlers for %s of child entity [%s] has no effect, as a"
                                + " child entity is only reached through an existing parent [%s].")
                                .formatted(child.createIfMissingCommands, child.entityType.getName(),
                                           entityType.getName()));
            }
        }
        for (AnnotatedEntityMetamodel<?> concrete : concreteMetamodels) {
            Set<QualifiedName> unmarked = new HashSet<>(createIfMissingCommands);
            unmarked.retainAll(concrete.supportedInstanceCommands());
            unmarked.removeAll(concrete.createIfMissingCommands);
            if (!unmarked.isEmpty()) {
                throw new AxonConfigurationException(
                        ("@CreateIfMissing on the instance command handlers for %s of entity [%s] must be on every"
                                + " concrete type handling them, but [%s] handles them without it.")
                                .formatted(unmarked, entityType.getName(), concrete.entityType.getName()));
            }
        }
        Set<QualifiedName> alsoCreational = new HashSet<>(createIfMissingCommands);
        alsoCreational.retainAll(delegateMetamodel.supportedCreationalCommands());
        if (!alsoCreational.isEmpty()) {
            throw new AxonConfigurationException(
                    ("@CreateIfMissing on the instance command handlers for %s of entity [%s] has no effect, as the"
                            + " creational command handler for the same command handles it when the entity does not"
                            + " exist.").formatted(alsoCreational, entityType.getName()));
        }
    }

    private EntityMetamodel<E> initializeConcreteModel(Class<E> entityType) {
        EntityMetamodelBuilder<E> builder = EntityMetamodel.forEntityType(entityType);
        AnnotatedHandlerInspector<E> inspected = inspectType(
                entityType, messageTypeResolver, parameterResolverFactory, handlerDefinition
        );
        // A handler of a concrete type may move the entity to a sibling type, as in a sealed state machine, so the
        // evolver accepts any type of the polymorphic hierarchy instead of dropping the result. The cast is safe
        // because concrete metamodels are only reached through the PolymorphicEntityMetamodel of the super type.
        //noinspection unchecked
        Class<E> evolvedType = polymorphicSuperType != null ? (Class<E>) polymorphicSuperType : entityType;
        @SuppressWarnings("unchecked")
        Set<Class<? extends E>> evolvableTypes = (Set<Class<? extends E>>) (Set<?>) this.evolvableTypes;
        builder.entityEvolver(new AnnotationBasedEntityEvolvingComponent<>(
                evolvedType, inspected, eventConverter, messageTypeResolver, evolvableTypes
        ));
        initializeDetectedHandlers(builder, inspected);
        registerCommandInterceptors(builder, inspected);
        initializeChildren(builder);
        return builder.build();
    }

    private EntityMetamodel<E> initializePolymorphicMetamodel(Class<E> entityType,
                                                              Set<Class<? extends E>> concreteTypes) {
        // #3784: inspection of concrete (sub) types does not work with EntityMembers, that's why we need to
        // differentiate here.
        var hasMemberEntities = hasEntityMembers(entityType) || concreteTypes.stream()
                                                                             .anyMatch(this::hasEntityMembers);
        AnnotatedHandlerInspector<E> inspected = inspectType(
                entityType,
                messageTypeResolver,
                parameterResolverFactory,
                handlerDefinition,
                hasMemberEntities ? Collections.emptySet() : concreteTypes
        );

        // The super type metamodel evolves nothing: every concrete metamodel already holds the inherited event
        // handlers and child entities, so evolving through both would apply each event twice.
        var builder = PolymorphicEntityMetamodel.forSuperType(entityType);
        // Creational commands present on the super type must not be re-registered on a concrete type: see
        // initializeDetectedHandlers and the commandsToSkip javadoc for why.
        List<QualifiedName> registeredCreationalCommands = initializeDetectedHandlers(builder, inspected);
        registerCommandInterceptors(builder, inspected);
        concreteTypes.forEach(concreteType -> {
            AnnotatedEntityMetamodel<? extends E> createdConcreteEntityModel = new AnnotatedEntityMetamodel<>(
                    concreteType, Set.of(), parameterResolverFactory, handlerDefinition, messageTypeResolver,
                    messageConverter, eventConverter, registeredCreationalCommands, entityType, this.evolvableTypes
            );
            concreteMetamodels.add(createdConcreteEntityModel);
            builder.addConcreteType(createdConcreteEntityModel);
        });
        return builder.build();
    }

    private boolean hasEntityMembers(Class<?> type) {
        return !ReflectionUtils.collectMatchingMethodsAndFields(type, isAnnotatedWith(EntityMember.class)).isEmpty();
    }

    private List<QualifiedName> initializeDetectedHandlers(
            EntityMetamodelBuilder<E> builder, AnnotatedHandlerInspector<E> inspected
    ) {
        List<QualifiedName> registeredCreationalCommands = new LinkedList<>();
        Stream.concat(inspected.getUniqueHandlers(entityType, CommandMessage.class).stream(),
                      inspected.getUniqueHandlers(entityType, EventMessage.class).stream())
              .filter(h -> h.unwrap(Method.class).map(m -> !Modifier.isAbstract(m.getModifiers())).orElse(false))
              .forEach(handler -> {
                     QualifiedName qualifiedName = qualifiedNameFor(handler);
                     if (isCreationalCommandHandler(handler) && commandsToSkip.contains(qualifiedName)) {
                         // Only creational handlers are skipped: a concrete type re-registering a creational
                         // command already registered by the polymorphic super type would otherwise make
                         // PolymorphicEntityMetamodelBuilder#addConcreteType reject it as a clashing creational
                         // command. Instance commands have no such clash check, and inherited (non-overridden)
                         // instance handlers must be re-registered here so this concrete type's own interceptors
                         // (annotated or declarative) still wrap them when this concrete metamodel handles the
                         // command directly, instead of only the super type's.
                         logger.debug(
                                 "Skipping registration of creational command handler for [{}] on [{}] "
                                         + "(already registered by parent)",
                                 qualifiedName,
                                 entityType);
                         return;
                     }
                     addPayloadTypeFromHandler(qualifiedName, handler);
                     addCommandHandlerToModel(builder, handler, qualifiedName, registeredCreationalCommands);
                 });
        return registeredCreationalCommands;
    }

    private QualifiedName qualifiedNameFor(MessageHandlingMember<? super E> handler) {
        Optional<String> commandName = handler.unwrap(CommandHandlingMember.class)
                                              .map(CommandHandlingMember::commandName);
        if (commandName.isEmpty()) {
            return EventHandlingMember.qualifiedNameOf(handler, messageTypeResolver);
        }
        return commandName.filter(StringUtils::nonEmpty) // Empty to fall back to the MessageTypeResolver.
                          .map(QualifiedName::new)
                          .orElseGet(() -> messageTypeResolver.resolveOrThrow(handler.payloadType())
                                                              .qualifiedName());
    }

    private boolean isCreationalCommandHandler(MessageHandlingMember<? super E> handler) {
        return handler instanceof CommandHandlingMember<? super E> commandMember && commandMember.isFactoryHandler();
    }

    private void addCommandHandlerToModel(EntityMetamodelBuilder<E> builder,
                                          MessageHandlingMember<? super E> handler,
                                          QualifiedName qualifiedName,
                                          List<QualifiedName> registeredCreationalCommands
    ) {
        if (!(handler instanceof CommandHandlingMember<? super E> commandMember)) {
            return;
        }
        if (commandMember.isFactoryHandler()) {
            registeredCreationalCommands.add(qualifiedName);
            logger.debug("Registered creational command handler for [{}] on [{}]", qualifiedName, entityType);
            builder.creationalCommandHandler(qualifiedName, ((command, context) -> handler
                    .handle(command, context, null)
                    .<CommandResultMessage>mapMessage(GenericCommandResultMessage::new)
                    .first()));
        } else {
            logger.debug("Registered instance command handler for [{}] on [{}]", qualifiedName, entityType);
            if (handler.unwrap(Method.class).filter(m -> isAnnotationPresent(m, CreateIfMissing.class)).isPresent()) {
                createIfMissingCommands.add(qualifiedName);
            }
            builder.instanceCommandHandler(qualifiedName, ((command, entity, context) -> handler
                    .handle(command, context, entity)
                    .<CommandResultMessage>mapMessage(GenericCommandResultMessage::new)
                    .first()));
        }
    }

    /**
     * Bridges annotated {@code @CommandHandlerInterceptor}/{@code @MessageHandlerInterceptor} methods detected by the
     * given {@code inspected} inspector into a single {@link org.axonframework.modelling.entity.EntityCommandHandlerInterceptor}
     * registered on the declarative {@code builder}. This is the only entry point annotated interceptors have into
     * entity command dispatch: ordering, before/surround-style handling, and comparator-based ordering between
     * multiple annotated interceptor methods are all delegated to the existing
     * {@link AnnotatedHandlerInspector#chainedInterceptor(Class)} machinery, which already backs
     * {@code AnnotatedCommandHandlingComponent} for top-level annotated components.
     * <p>
     * Two chains are composed, since a creational command is handled without an entity instance. Instance methods
     * require a target to be invoked on, so only {@code static} interceptor methods take part when there is no entity
     * yet; every interceptor method takes part once an instance exists. Both chains are composed once, as the set of
     * annotated interceptor methods is fixed after inspection.
     */
    private void registerCommandInterceptors(EntityMetamodelBuilder<E> builder, AnnotatedHandlerInspector<E> inspected) {
        SortedSet<MessageHandlingMember<? super E>> allInterceptors =
                inspected.getAllInterceptors().getOrDefault(entityType, Collections.emptySortedSet());
        SortedSet<MessageHandlingMember<? super E>> interceptors = polymorphicSuperType == null
                ? allInterceptors
                : withoutSuperTypeInterceptors(allInterceptors, polymorphicSuperType);
        if (interceptors.isEmpty()) {
            return;
        }
        MessageHandlerInterceptorMemberChain<E> instanceChain = polymorphicSuperType == null
                ? inspected.chainedInterceptor(entityType)
                : new ChainedMessageHandlerInterceptorMember<>(interceptors.iterator());
        MessageHandlerInterceptorMemberChain<E> creationalChain = staticInterceptorChain(interceptors);
        builder.commandHandlerInterceptor((command, entity, context, chain) ->
                (entity == null ? creationalChain : instanceChain)
                        .handle(command, context, entity, new EntityDispatchHandlingMember<>(chain))
                        .mapMessage(this::asCommandResultMessage)
                        .first()
                        .cast()
        );
    }

    /**
     * Removes the interceptors declared on the {@link #polymorphicSuperType} (or any type above it) from the given
     * {@code interceptors}.
     * <p>
     * A concrete type inherits those through inspection, yet the {@link PolymorphicEntityMetamodel} already wraps every
     * command of the polymorphic entity in them. Keeping them would invoke each of them twice for commands handled by
     * this concrete type.
     */
    private SortedSet<MessageHandlingMember<? super E>> withoutSuperTypeInterceptors(
            SortedSet<MessageHandlingMember<? super E>> interceptors,
            Class<?> superType
    ) {
        SortedSet<MessageHandlingMember<? super E>> own = new TreeSet<>(interceptors.comparator());
        interceptors.stream()
                    .filter(interceptor -> !isDeclaredOn(superType, interceptor))
                    .forEach(own::add);
        return own;
    }

    private boolean isDeclaredOn(Class<?> superType, MessageHandlingMember<? super E> member) {
        return member.unwrap(Method.class)
                     .map(method -> method.getDeclaringClass().isAssignableFrom(superType))
                     .orElse(false);
    }

    /**
     * Composes a chain containing only the {@code static} members of the given {@code interceptors}, preserving their
     * relative order. This is the chain used for creational commands, for which no entity instance exists to invoke
     * instance methods on.
     * <p>
     * Every interceptor left out is logged at debug level, so that an interceptor which unexpectedly does not guard a
     * creational command can be traced back to it being declared as an instance method.
     */
    private MessageHandlerInterceptorMemberChain<E> staticInterceptorChain(
            SortedSet<MessageHandlingMember<? super E>> interceptors
    ) {
        if (logger.isDebugEnabled()) {
            interceptors.stream()
                        .filter(interceptor -> !isStaticMember(interceptor))
                        .forEach(interceptor -> logger.debug(
                                "Excluded instance interceptor [{}] from creational command dispatch on [{}]. "
                                        + "Declare it static for it to guard creational commands as well.",
                                interceptor.signature(), entityType));
        }
        List<MessageHandlingMember<? super E>> staticInterceptors = interceptors.stream()
                                                                               .filter(this::isStaticMember)
                                                                               .toList();
        return staticInterceptors.isEmpty()
                ? NoMoreInterceptors.instance()
                : new ChainedMessageHandlerInterceptorMember<>(staticInterceptors.iterator());
    }

    private boolean isStaticMember(MessageHandlingMember<? super E> member) {
        return member.unwrap(Method.class)
                     .map(method -> Modifier.isStatic(method.getModifiers()))
                     .orElse(false);
    }

    private CommandResultMessage asCommandResultMessage(Message result) {
        return result instanceof CommandResultMessage commandResultMessage
                ? commandResultMessage
                : new GenericCommandResultMessage(result);
    }

    /**
     * Bridges an entity's own {@link EntityCommandHandlerInterceptorChain} into the {@link MessageHandlingMember}
     * shape that a {@link MessageHandlerInterceptorMemberChain} expects as its terminal: once every annotated
     * interceptor has run (or short-circuited), the chain invokes this member, which simply proceeds the entity's own
     * dispatch chain, passing the {@code target} threaded through the reflection-side chain along as the entity.
     */
    private static final class EntityDispatchHandlingMember<E> implements MessageHandlingMember<E> {

        private final EntityCommandHandlerInterceptorChain<E> chain;

        private EntityDispatchHandlingMember(EntityCommandHandlerInterceptorChain<E> chain) {
            this.chain = chain;
        }

        @Override
        public Class<?> payloadType() {
            return Object.class;
        }

        @Override
        public boolean canHandle(Message message, ProcessingContext context) {
            return true;
        }

        @Override
        public boolean canHandleMessageType(Class<? extends Message> messageType) {
            return true;
        }

        @Override
        public <HT> Optional<HT> unwrap(Class<HT> handlerType) {
            return Optional.empty();
        }

        @Override
        public MessageStream<?> handle(Message message, ProcessingContext context, @Nullable E target) {
            return chain.proceed((CommandMessage) message, target, context);
        }
    }

    private void addPayloadTypeFromHandler(QualifiedName qualifiedName, MessageHandlingMember<?> handler) {
        if (payloadTypes.containsKey(qualifiedName) && !payloadTypes.get(qualifiedName).equals(handler.payloadType())) {
            throw new AxonConfigurationException(
                    "The scanned message handler methods expect different payload types for the same message type. "
                            + "Message of qualified name [" + qualifiedName + "] declares both ["
                            + payloadTypes.get(qualifiedName) + "] and [" + handler.payloadType()
                            + "] as wanted representations");
        }
        logger.debug("Discovered payload type [{}] for message type [{}] on entity [{}]",
                     handler.payloadType().getName(),
                     qualifiedName,
                     entityType);
        payloadTypes.put(qualifiedName, handler.payloadType());
    }

    /**
     * Returns the {@link Class} of the expected representation for handlers of the given {@code qualifiedName}.
     *
     * @param qualifiedName The {@link QualifiedName} of the handler to look for.
     * @return The {@link Class} of the expected representation for handlers of the given {@code qualifiedName}, or
     * {@code null} if no such representation is found.
     */
    @Nullable
    public Class<?> getExpectedRepresentation(QualifiedName qualifiedName) {
        if (payloadTypes.containsKey(qualifiedName)) {
            return payloadTypes.get(qualifiedName);
        }
        for (AnnotatedEntityMetamodel<?> concreteMetamodel : concreteMetamodels) {
            Class<?> payloadType = concreteMetamodel.getExpectedRepresentation(qualifiedName);
            if (payloadType != null) {
                return payloadType;
            }
        }
        for (AnnotatedEntityMetamodel<?> child : childMetamodels) {
            Class<?> payloadType = child.getExpectedRepresentation(qualifiedName);
            if (payloadType != null) {
                return payloadType;
            }
        }
        return null;
    }

    private void initializeChildren(EntityMetamodelBuilder<E> builder) {
        ServiceLoader<EntityChildModelDefinition> childEntityDefinitions =
                ServiceLoader.load(EntityChildModelDefinition.class, entityType.getClassLoader());

        collectMethodsAndFields(entityType).forEach(
                it -> createOptionalChildForMember(builder, it, childEntityDefinitions)
        );
    }

    private void createOptionalChildForMember(EntityMetamodelBuilder<E> builder,
                                              Member field,
                                              ServiceLoader<EntityChildModelDefinition> childEntityDefinitions) {
        List<EntityChildMetamodel<Object, E>> createdChildModels = childEntityDefinitions
                .stream()
                .map(ServiceLoader.Provider::get)
                .map(d -> d.createChildDefinition(entityType, this::createChildEntityModel, field))
                .filter(Optional::isPresent)
                .map(Optional::get)
                .toList();
        if (createdChildModels.size() > 1) {
            throw new IllegalStateException("Multiple child entity definitions found for member [" + field
                                                    + "] of entity type [" + entityType + "]. Please ensure only one "
                                                    + "definition is present for this member. Found definitions: "
                                                    + createdChildModels);
        }
        if (createdChildModels.size() == 1) {
            var child = createdChildModels.getFirst();
            if (child.entityMetamodel() instanceof AnnotatedEntityMetamodel<?> annotatedChild) {
                this.childMetamodels.add(annotatedChild);
            }
            logger.debug("Discovered child entity [{}] for member [{}] on entity [{}]",
                         child.entityMetamodel().entityType().getName(),
                         field.getName(),
                         entityType);
            builder.addChild(child);
        }
    }

    /**
     * This is the {@link AnnotatedEntityMetamodelFactory} method to create a child {@code AnnotatedEntityMetamodel} for
     * the given {@code clazz}, while using the same resources as its parent metamodel (this instance).
     *
     * @param clazz the class of the child entity to create a metamodel for
     * @param <C>   the type of the child entity to create a metamodel for
     * @return an {@code AnnotatedEntityMetamodel} for the given {@code clazz}, using the same
     * {@link ParameterResolverFactory} and {@link MessageTypeResolver} as this instance
     */
    private <C> AnnotatedEntityMetamodel<C> createChildEntityModel(Class<C> clazz) {
        logger.debug("Creating child entity metamodel for class: {}", clazz);
        return new AnnotatedEntityMetamodel<>(
                clazz, Set.of(), parameterResolverFactory, handlerDefinition, messageTypeResolver, messageConverter,
                eventConverter, List.of(), null, Set.<Class<?>>of(clazz)
        );
    }

    @Override
    public Set<QualifiedName> supportedCommands() {
        return Collections.unmodifiableSet(delegateMetamodel.supportedCommands());
    }

    @Override
    public Set<QualifiedName> supportedCreationalCommands() {
        return Collections.unmodifiableSet(delegateMetamodel.supportedCreationalCommands());
    }

    @Override
    public Set<QualifiedName> supportedInstanceCommands() {
        return Collections.unmodifiableSet(delegateMetamodel.supportedInstanceCommands());
    }

    @Override
    public Set<QualifiedName> createIfMissingCommands() {
        return Collections.unmodifiableSet(createIfMissingCommands);
    }

    @Override
    public MessageStream.Single<CommandResultMessage> handleCreate(CommandMessage message,
                                                                   ProcessingContext context) {
        MessageType type = message.type();
        if (logger.isDebugEnabled()) {
            logger.debug("Handling creation command: {} for type: {}", type, entityType());
        }
        Class<?> expectedRepresentation = getExpectedRepresentation(type.qualifiedName());
        if (expectedRepresentation == null) {
            return MessageStream.failed(new NoHandlerForCommandException(message, entityType()));
        }
        CommandMessage convertedMessage = message.withConvertedPayload(expectedRepresentation, messageConverter);
        return delegateMetamodel.handleCreate(convertedMessage, context);
    }

    @Override
    public MessageStream.Single<CommandResultMessage> handleInstance(CommandMessage message,
                                                                     E entity,
                                                                     ProcessingContext context) {
        MessageType type = message.type();
        if (logger.isDebugEnabled()) {
            logger.debug("Handling instance command: {} for entity: {} of type: {}",
                         type, entity, entityType());
        }
        Class<?> expectedRepresentation = getExpectedRepresentation(type.qualifiedName());
        if (expectedRepresentation == null) {
            return MessageStream.failed(new NoHandlerForCommandException(message, entityType()));
        }
        CommandMessage convertedMessage = message.withConvertedPayload(expectedRepresentation, messageConverter);
        return delegateMetamodel.handleInstance(convertedMessage, entity, context);
    }

    @Override
    public void describeTo(ComponentDescriptor descriptor) {
        logger.debug("Describing entity metamodel to descriptor for entity type: {}", entityType());
        descriptor.describeWrapperOf(delegateMetamodel);
        descriptor.describeProperty("entityType", entityType());
    }

    @Nullable
    @Override
    public E evolve(@Nullable E entity, EventMessage event, ProcessingContext context) {
        logger.debug("Evolving entity: {} with event: {} for entity type: {}", entity, event.type(), entityType());
        return delegateMetamodel.evolve(entity, event, context);
    }

    @Override
    public Class<E> entityType() {
        return entityType;
    }

    /**
     * Returns the {@link MessageConverter} configured in this {@link EntityMetamodel} implementation.
     *
     * @return The {@link MessageConverter} configured in this {@link EntityMetamodel} implementation.
     */
    MessageConverter messageConverter() {
        return messageConverter;
    }
}
