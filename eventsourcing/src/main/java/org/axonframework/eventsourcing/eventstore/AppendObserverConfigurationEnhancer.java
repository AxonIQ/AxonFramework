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

package org.axonframework.eventsourcing.eventstore;

import org.axonframework.common.annotation.Internal;
import org.axonframework.common.annotation.RegistrationScope;
import org.axonframework.common.configuration.ComponentRegistry;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.common.configuration.DecoratorOrder;

/**
 * A {@link ConfigurationEnhancer} that reports the outcome of every append to the configured {@link AppendObserver}, by
 * decorating the {@link EventStorageEngine}. Discovered automatically via ServiceLoader.
 * <p>
 * The engine is left as is when no {@code AppendObserver} is configured.
 *
 * @author Alexey Afanasyev
 * @since 5.5.0
 */
@Internal
@RegistrationScope("Register the decorator once at the root; do not re-invoke in child module registries. The "
        + "decorator is copied down and reaches module-built engines on its own, so re-invoking would report every "
        + "append of such an engine twice.")
public final class AppendObserverConfigurationEnhancer implements ConfigurationEnhancer {

    @Override
    public void enhance(ComponentRegistry registry) {
        registry.registerDecorator(
                EventStorageEngine.class,
                DecoratorOrder.MONITORING,
                (config, name, delegate) -> config
                        .getOptionalComponent(AppendObserver.class)
                        .<EventStorageEngine>map(observer -> new AppendObservingEventStorageEngine(delegate, observer))
                        .orElse(delegate)
        );
    }
}
