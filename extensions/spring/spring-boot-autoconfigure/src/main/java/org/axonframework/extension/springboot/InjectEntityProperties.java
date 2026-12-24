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

package org.axonframework.extension.springboot;

import org.axonframework.modelling.annotation.DefaultState;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Properties for {@link org.axonframework.modelling.annotation.InjectEntity} parameters.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@ConfigurationProperties("axon.inject-entity")
public class InjectEntityProperties {

    /**
     * Whether parameters that cannot express a missing entity receive the entity's default state when the entity has
     * no events, unless the annotation itself says otherwise. Either {@code enabled} or {@code disabled}. Defaults to
     * {@code disabled}.
     */
    private DefaultState defaultState = DefaultState.DISABLED;

    /**
     * Returns the application-wide default for
     * {@link org.axonframework.modelling.annotation.InjectEntity#defaultState()}. Defaults to
     * {@link DefaultState#DISABLED}.
     *
     * @return the application-wide default state setting
     */
    public DefaultState getDefaultState() {
        return defaultState;
    }

    /**
     * Sets the application-wide default for
     * {@link org.axonframework.modelling.annotation.InjectEntity#defaultState()}.
     *
     * @param defaultState the application-wide default state setting, either {@link DefaultState#ENABLED} or
     *                     {@link DefaultState#DISABLED}
     */
    public void setDefaultState(DefaultState defaultState) {
        this.defaultState = defaultState;
    }
}
