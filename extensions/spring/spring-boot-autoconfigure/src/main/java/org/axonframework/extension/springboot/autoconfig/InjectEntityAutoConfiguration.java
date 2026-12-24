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

import org.axonframework.extension.springboot.InjectEntityProperties;
import org.axonframework.modelling.annotation.DefaultState;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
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
     * Constructs the application-wide {@link DefaultState} from the given {@code properties}, unless there is a
     * {@link DefaultState} bean already. Only constructed when the property is set.
     * <p>
     * A {@link DefaultState} that a {@link org.axonframework.common.configuration.ConfigurationEnhancer} registers with
     * {@code registerComponent} takes precedence over this bean.
     *
     * @param properties the bound {@link InjectEntityProperties}
     * @return the application-wide {@link DefaultState}
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty("axon.inject-entity.default-state")
    public DefaultState injectEntityDefaultState(InjectEntityProperties properties) {
        return properties.getDefaultState();
    }
}
