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
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.common.configuration.Configuration;
import org.axonframework.common.nullability.NullabilityResolver;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.core.annotation.ParameterResolver;
import org.axonframework.messaging.core.annotation.ParameterResolverFactory;
import org.axonframework.modelling.EntityIdResolver;
import org.axonframework.modelling.PropertyBasedEntityIdResolver;
import org.axonframework.modelling.StateManager;
import org.axonframework.modelling.repository.ManagedEntity;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Executable;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Optional;

import static java.util.Objects.requireNonNull;
import static org.axonframework.common.ConstructorUtils.getConstructorFunctionWithZeroArguments;

/**
 * {@link ParameterResolverFactory} implementation that provides {@link ParameterResolver ParameterResolvers} for
 * parameters annotated with {@link InjectEntity}.
 * <p>
 * The parameter can either be a {@link ManagedEntity} or the entity itself, and the latter may optionally be wrapped in
 * an {@link Optional} (for example {@code Optional<MyEntity>}). The order of resolving the identity id is as specified
 * on the {@link InjectEntity} annotation.
 *
 * @author Mitchell Herrijgers
 * @author Steven van Beelen
 * @see InjectEntity
 * @since 5.0.0
 */
public class InjectEntityParameterResolverFactory implements ParameterResolverFactory {

    private final Configuration configuration;

    /**
     * Initialize the factory with the given {@code configuration}. The {@code configuration} should contain a
     * {@link org.axonframework.modelling.StateManager} to load entities from.
     * <p>
     * This constructor depends on the {@link Configuration} instead of the {@link StateManager} to prevent circular
     * dependencies during creation of message handlers. For example, if the repository uses an annotation-based event
     * state applier, it would construct methods, which would then require the {@link StateManager} to be created during
     * the construction of the parameter resolvers. This would lead to a circular dependency.
     *
     * @param configuration the {@link Configuration} to use for loading entities
     */
    public InjectEntityParameterResolverFactory(Configuration configuration) {
        this.configuration = requireNonNull(configuration, "The Configuration is required");
    }

    @Nullable
    @Override
    public ParameterResolver<?> createInstance(Executable executable,
                                               Parameter[] parameters,
                                               int parameterIndex) {
        Parameter parameter = parameters[parameterIndex];
        if (!parameter.isAnnotationPresent(InjectEntity.class)) {
            return null;
        }

        InjectEntity annotation = parameter.getAnnotation(InjectEntity.class);
        boolean isOptional = Optional.class.equals(parameter.getType());

        EntityTypeInfo entityTypeInfo = getEntityTypeInfo(isOptional, parameter, executable);
        EntityIdResolver<?> entityIdResolver = getEntityIdResolver(annotation);

        InjectEntityParameterResolver.MissingEntityStrategy strategy = missingEntityStrategyFor(isOptional, parameter);
        boolean createIfMissing = isCreateIfMissingCommandHandler(executable);
        if (createIfMissing && strategy != InjectEntityParameterResolver.MissingEntityStrategy.FAIL) {
            throw new AxonConfigurationException(
                    ("@CreateIfMissing on [%s] always provides the entity, so @InjectEntity parameter [%d] of type "
                            + "[%s] must not be @Nullable or Optional. Remove @CreateIfMissing to receive a missing "
                            + "entity as absent.").formatted(executable, parameterIndex,
                                                      parameter.getParameterizedType().getTypeName())
            );
        }
        return new InjectEntityParameterResolver(
                configuration,
                entityTypeInfo.entityClass(),
                entityIdResolver,
                entityTypeInfo.managedEntity(),
                strategy,
                createIfMissing
        );
    }

    /**
     * Checks whether the given {@code executable} is a command handler annotated with {@link CreateIfMissing}. Only
     * such a handler creates its missing {@link InjectEntity} entities; a marker anywhere else is rejected by the
     * {@link CreateIfMissingHandlerEnhancerDefinition}.
     *
     * @param executable the handler whose parameters are being resolved
     * @return whether the handler creates its missing injected entities
     */
    private static boolean isCreateIfMissingCommandHandler(Executable executable) {
        return AnnotationUtils.isAnnotationPresent(executable, CreateIfMissing.class)
                && AnnotationUtils.isAnnotationPresent(executable, CommandHandler.class);
    }

    /**
     * Decides how the resolver should react to a missing entity, based on how the {@code parameter} is declared.
     * <p>
     * An {@link Optional}-typed parameter resolves to {@link Optional#empty()}, a parameter declared as accepting
     * {@code null} resolves to {@code null}, and anything else fails the message being handled. Nullability is
     * determined through the {@link NullabilityResolver} chain, so languages that do not express it through a
     * runtime-visible annotation, such as Kotlin, are honored as well.
     * <p>
     * This only applies when resolving the entity itself. For a {@link ManagedEntity}-typed parameter,
     * {@link InjectEntityParameterResolver} always passes the wrapper through exactly as resolved, regardless of
     * nullability.
     *
     * @param isOptional whether the parameter is declared as an {@link Optional}
     * @param parameter  the {@link InjectEntity} annotated parameter being resolved
     * @return the strategy to apply when the entity to inject cannot be found
     */
    private static InjectEntityParameterResolver.MissingEntityStrategy missingEntityStrategyFor(boolean isOptional,
                                                                                                Parameter parameter) {
        if (isOptional) {
            return InjectEntityParameterResolver.MissingEntityStrategy.RESOLVE_OPTIONAL;
        }
        return NullabilityResolver.isNullable(parameter)
                ? InjectEntityParameterResolver.MissingEntityStrategy.RESOLVE_NULL
                : InjectEntityParameterResolver.MissingEntityStrategy.FAIL;
    }

    private static EntityTypeInfo getEntityTypeInfo(boolean isOptional, Parameter parameter, Executable executable) {
        Type entityType = getEntityType(isOptional, parameter, executable);
        if (entityType instanceof ParameterizedType parameterizedType
                && parameterizedType.getRawType() instanceof Class<?> rawType
                && ManagedEntity.class.isAssignableFrom(rawType)) {
            if (isOptional) {
                throw new AxonConfigurationException(
                        ("Cannot inject entity for parameter [%s] of [%s]: Optional<ManagedEntity<ID, MyEntity>> is "
                                + "not supported, since a ManagedEntity is always passed through as-is and never "
                                + "null. Use ManagedEntity<ID, MyEntity> instead.")
                                .formatted(parameter.getName(), executable)
                );
            }
            return new EntityTypeInfo((Class<?>) parameterizedType.getActualTypeArguments()[1], true);
        }
        if (entityType instanceof Class<?> entityClass) {
            if (ManagedEntity.class.isAssignableFrom(entityClass)) {
                throw new AxonConfigurationException(
                        ("Cannot inject entity for parameter [%s] of [%s]: a raw ManagedEntity does not specify its "
                                + "entity type. Use ManagedEntity<ID, MyEntity> instead.")
                                .formatted(parameter.getName(), executable)
                );
            }
            return new EntityTypeInfo(entityClass, false);
        }
        throw new AxonConfigurationException(
                "Cannot inject entity for parameter [%s] of [%s]: unsupported parameter type [%s]."
                        .formatted(parameter.getName(), executable, entityType)
        );
    }

    private static Type getEntityType(boolean isOptional, Parameter parameter, Executable executable) {
        Type type;
        if (isOptional) {
            Type parameterizedType = parameter.getParameterizedType();
            if (!(parameterizedType instanceof ParameterizedType)) {
                throw new AxonConfigurationException(
                        ("Cannot inject entity for parameter [%s] of [%s]: a raw Optional does not specify the "
                                + "entity type. Use Optional<MyEntity> instead.")
                                .formatted(parameter.getName(), executable)
                );
            }
            type = ReflectionUtils.unwrapIfType(parameterizedType, Optional.class);
        } else {
            type = parameter.getParameterizedType();
        }
        return type;
    }

    private static EntityIdResolver<?> getEntityIdResolver(InjectEntity annotation) {
        if (annotation.idProperty() != null && !annotation.idProperty().isEmpty()) {
            return new PropertyBasedEntityIdResolver(annotation.idProperty());
        }
        try {
            return getConstructorFunctionWithZeroArguments(annotation.idResolver()).get();
        } catch (Exception e) {
            throw new AxonConfigurationException(
                    "Failed to instantiate id resolver: " + annotation.idResolver().getName(), e
            );
        }
    }

    /**
     * The resolved entity type of an {@link InjectEntity} annotated parameter, and whether it should be loaded as a
     * {@link ManagedEntity}.
     *
     * @param entityClass   the type of the entity to load
     * @param managedEntity whether the entity should be loaded as a {@link ManagedEntity}
     */
    private record EntityTypeInfo(Class<?> entityClass, boolean managedEntity) {

    }
}
