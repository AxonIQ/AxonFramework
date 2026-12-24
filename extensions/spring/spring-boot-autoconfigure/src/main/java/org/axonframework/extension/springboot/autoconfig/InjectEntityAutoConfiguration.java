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

package org.axonframework.extension.springboot.autoconfig;

import org.axonframework.common.configuration.ComponentRegistry;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.extension.springboot.InjectEntityProperties;
import org.axonframework.modelling.annotation.DefaultState;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Autoconfiguration translating the {@code axon.inject-entity.*} properties into the {@link DefaultState} component
 * that {@link org.axonframework.modelling.annotation.InjectEntity} parameters follow by default.
 *
 * @author Mateusz Nowak
 * @since 5.5.0
 */
@AutoConfiguration
@EnableConfigurationProperties(InjectEntityProperties.class)
public class InjectEntityAutoConfiguration {

    /**
     * Constructs a {@link ConfigurationEnhancer} registering the {@link DefaultState} from the given
     * {@code properties}, unless there is a {@link DefaultState} bean or component already. Only constructed when the
     * property is set.
     *
     * @param properties the bound {@link InjectEntityProperties}
     * @return a {@link ConfigurationEnhancer} registering the application-wide {@link DefaultState}
     */
    @Bean
    @ConditionalOnProperty("axon.inject-entity.default-state")
    public ConfigurationEnhancer injectEntityConfigurationEnhancer(InjectEntityProperties properties) {
        return new ConfigurationEnhancer() {
            @Override
            public void enhance(ComponentRegistry registry) {
                registry.registerIfNotPresent(DefaultState.class, c -> properties.getDefaultState());
            }

            @Override
            public int order() {
                // The registry rejects overrides, so an enhancer registering its own DefaultState has to run first.
                return Integer.MAX_VALUE;
            }
        };
    }
}
