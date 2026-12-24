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

/**
 * Whether an {@link InjectEntity} parameter receives the entity's default state when the entity has no events.
 * <p>
 * The default state is the instance built by the entity's no-argument or identifier-based creator. An entity that can
 * only be created from its first event has no default state, so this setting has no effect on it.
 * <p>
 * Used in two places:
 * <ol>
 *     <li>On a single parameter, through {@link InjectEntity#defaultState()}.</li>
 *     <li>As the application-wide default for parameters left at {@link #INHERIT}, by registering {@link #ENABLED} or
 *     {@link #DISABLED} as a component on the application's configurer:
 *     <pre>{@code
 * EventSourcingConfigurer.create()
 *                        .componentRegistry(registry -> registry.registerComponent(
 *                                DefaultState.class, config -> DefaultState.ENABLED
 *                        ));
 *     }</pre>
 *     Without such a component, the application-wide default is {@link #DISABLED}. In Spring Boot, the
 *     {@code axon.inject-entity.default-state} property provides it, unless there is a component or a bean of this
 *     type.</li>
 * </ol>
 *
 * @author Mateusz Nowak
 * @see InjectEntity#defaultState()
 * @since 5.5.0
 */
public enum DefaultState {

    /**
     * Follow the application-wide default. Only valid on {@link InjectEntity#defaultState()}, as there is nothing for
     * the application-wide default to inherit from.
     */
    INHERIT,

    /**
     * Inject the default state of an entity without events.
     * <p>
     * On a parameter, this holds for every supported parameter type. As the application-wide default, it only replaces
     * the {@link org.axonframework.modelling.repository.EntityNotFoundException}: parameters that can express a
     * missing entity, being nullable, {@link java.util.Optional}, and
     * {@link org.axonframework.modelling.repository.ManagedEntity} parameters, still receive it as missing.
     */
    ENABLED,

    /**
     * Do not inject the default state, but treat an entity without events as missing.
     * <p>
     * This only switches off {@link #ENABLED}. An entity that is built regardless of events, as with a
     * {@code @ForcedEntityCreator}, is still injected.
     */
    DISABLED
}
