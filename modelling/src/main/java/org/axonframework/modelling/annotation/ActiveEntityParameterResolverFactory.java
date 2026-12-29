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

import org.axonframework.common.Priority;
import org.axonframework.common.annotation.AnnotationUtils;
import org.axonframework.common.annotation.Internal;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.annotation.ParameterResolver;
import org.axonframework.messaging.core.annotation.ParameterResolverFactory;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;

/**
 * A {@link ParameterResolverFactory} that creates an {@link ActiveEntityParameterResolver}, injecting the active,
 * possibly {@code null}, entity state into {@code static} {@code @EventHandler} (and meta-annotated, such as
 * {@code @EventSourcingHandler}) methods of an entity.
 * <p>
 * Such a static handler forms a functional evolve step. Like any message handler, it receives the event payload as its
 * first parameter. The current entity state is an additional parameter typed as the entity, and the handler returns
 * the next state:
 * <pre>{@code
 * @EventSourcingHandler
 * static Account on(Opened event, @Nullable Account state) {
 *     return new Account(event.accountId(), 0);
 * }
 * }</pre>
 * The state is {@code null} while the entity does not exist yet. The {@link AnnotationBasedEntityEvolvingComponent}
 * provides it while evolving the entity; outside of that, the resolver does not match and the handler is not invoked.
 * <p>
 * This factory is registered through the {@link java.util.ServiceLoader} mechanism, like other parameter resolver
 * factories. It only acts on parameters after the first one of {@code static} {@code @EventHandler} methods, when the
 * parameter is typed as the declaring entity type, one of its super types, or one of its subtypes. A handler whose
 * parameter is typed as a subtype only runs for entities of that subtype, and while the entity does not exist yet. It
 * never resolves parameters of instance handlers, command handlers, or other methods.
 * <p>
 * The first factory that accepts a parameter resolves it, so the priority is {@link Priority#LOWER}: a parameter of
 * the entity's type that another resolver can fill, such as a configuration component or a Spring bean, keeps getting
 * that value. It still comes before the {@link Priority#LAST} factories that accept any parameter, such as the test
 * fixtures' resource resolver, which would otherwise take the state parameter in tests.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@Internal
@Priority(Priority.LOWER)
public class ActiveEntityParameterResolverFactory implements ParameterResolverFactory {

    @Nullable
    @Override
    public ParameterResolver<?> createInstance(Executable executable, Parameter[] parameters, int parameterIndex) {
        if (parameterIndex == 0
                || !(executable instanceof Method method)
                || !Modifier.isStatic(method.getModifiers())
                || !AnnotationUtils.isAnnotationPresent(executable, EventHandler.class)) {
            return null;
        }
        Class<?> parameterType = parameters[parameterIndex].getType();
        return isEntityTyped(parameterType, method.getDeclaringClass())
                ? new ActiveEntityParameterResolver(parameterType)
                : null;
    }

    /**
     * Whether a parameter of the given {@code parameterType} on a handler of the given {@code declaringClass} receives
     * the active entity state.
     *
     * @param parameterType  the type of the parameter
     * @param declaringClass the class declaring the handler
     * @return whether the parameter receives the active entity state
     */
    static boolean isEntityTyped(Class<?> parameterType, Class<?> declaringClass) {
        if (parameterType == Object.class || Message.class.isAssignableFrom(parameterType)) {
            return false;
        }
        return parameterType.isAssignableFrom(declaringClass) || declaringClass.isAssignableFrom(parameterType);
    }
}
