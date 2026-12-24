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

import org.axonframework.common.annotation.Internal;
import org.axonframework.messaging.core.Context;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.jspecify.annotations.Nullable;

/**
 * Resource telling the repository, through the {@link ProcessingContext} an entity is loaded with, that this load asks
 * for the default state of an entity without events.
 * <p>
 * It names the entity it is meant for, as repositories and entity loaders may load other entities with the same
 * context.
 * <p>
 * Internal, as it only connects {@link InjectEntity#defaultState()} to the repository.
 *
 * @param entityType the type of the entity to provide the default state of
 * @param identifier the identifier of the entity to provide the default state of
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@Internal
public record DefaultStateRequest(Class<?> entityType, Object identifier) {

    private static final Context.ResourceKey<DefaultStateRequest> RESOURCE_KEY =
            Context.ResourceKey.withLabel("InjectEntity.defaultStateRequest");
    private static final DefaultStateRequest HANDLED = new DefaultStateRequest(Void.class, "handled");

    /**
     * Returns the request in the given {@code context} when it is meant for the given {@code identifier} of an entity
     * managed as the given {@code managedType}.
     * <p>
     * Checking the type or the identifier alone is enough to skip a request that is marked as handled. Checking both is
     * a defence against other loads with the same context. The repository already keeps the default state from those, by
     * marking the request as handled and by only showing a default state of the requested type.
     *
     * @param context     the context an entity is loaded with
     * @param managedType the type the entity is managed as, which may be a supertype of the requested type
     * @param identifier  the identifier of the entity being loaded
     * @return the matching request, or {@code null} when the load does not ask for the default state
     */
    public static @Nullable DefaultStateRequest find(ProcessingContext context,
                                                     Class<?> managedType,
                                                     Object identifier) {
        DefaultStateRequest request = context.getResource(RESOURCE_KEY);
        return request != null
                && managedType.isAssignableFrom(request.entityType())
                && request.identifier().equals(identifier) ? request : null;
    }

    /**
     * Returns a context based on the given {@code context} that carries this request.
     *
     * @param context the context to base the result on
     * @return a context carrying this request
     */
    public ProcessingContext addTo(ProcessingContext context) {
        return context.withResource(RESOURCE_KEY, this);
    }

    /**
     * Marks this request as handled in the given {@code context}, so that later loads with it do not find this request.
     *
     * @param context the context carrying this request
     */
    public void markHandled(ProcessingContext context) {
        context.putResource(RESOURCE_KEY, HANDLED);
    }
}
