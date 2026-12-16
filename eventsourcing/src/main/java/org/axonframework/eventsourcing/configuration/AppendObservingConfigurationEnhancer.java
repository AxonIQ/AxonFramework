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

package org.axonframework.eventsourcing.configuration;

import org.axonframework.common.annotation.RegistrationScope;
import org.axonframework.common.configuration.ComponentRegistry;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.eventsourcing.eventstore.AppendObserver;
import org.axonframework.eventsourcing.eventstore.AppendObservingEventStorageEngine;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;

/**
 * A {@link ConfigurationEnhancer} decorating every {@link EventStorageEngine} with an
 * {@link AppendObservingEventStorageEngine} when an {@link AppendObserver} component is registered.
 * <p>
 * Without an {@link AppendObserver} component the {@link EventStorageEngine} is left as is. Registered by the
 * {@link EventSourcingConfigurationDefaults}.
 *
 * @author Alexey Afanasyev
 * @since 5.5.0
 */
@RegistrationScope(scope = RegistrationScope.Scope.CURRENT)
public class AppendObservingConfigurationEnhancer implements ConfigurationEnhancer {

    @Override
    public void enhance(ComponentRegistry registry) {
        registry.registerDecorator(
                EventStorageEngine.class,
                AppendObservingEventStorageEngine.DECORATION_ORDER,
                (config, name, engine) -> config.getOptionalComponent(AppendObserver.class)
                                                .<EventStorageEngine>map(observer -> new AppendObservingEventStorageEngine(
                                                        engine, observer
                                                ))
                                                .orElse(engine)
        );
    }
}
