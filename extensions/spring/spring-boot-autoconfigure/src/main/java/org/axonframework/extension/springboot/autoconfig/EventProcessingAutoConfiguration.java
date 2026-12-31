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

import org.axonframework.extension.spring.config.DefaultProcessorModuleFactory;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.extension.spring.config.EventProcessorSettings;
import org.axonframework.extension.spring.config.ProcessorModuleFactory;
import org.axonframework.extension.springboot.EventProcessorProperties;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.util.List;
import java.util.Map;

/**
 * Auto configuration for event processors.
 *
 * @author Milan Savic
 * @author Simon Zambrovski
 * @since 4.0.0
 */
@AutoConfiguration
@EnableConfigurationProperties(EventProcessorProperties.class)
public class EventProcessingAutoConfiguration {

    /**
     * Constructs event processing settings.
     *
     * @param environment the Spring Boot environment
     * @param definitions the processor definitions, of which the mode decides the defaults of their processor
     * @return the event processor settings keyed by processor name
     * @see EventProcessorProperties#getProcessors(Environment)
     */
    @Bean
    public EventProcessorSettings.MapWrapper eventProcessorSettings(
            Environment environment,
            ObjectProvider<EventProcessorDefinition> definitions
    ) {
        Map<String, EventProcessorSettings> map = EventProcessorProperties.getProcessors(environment);
        // The mode of a definition is the most specific one, so it decides the defaults of its processor.
        definitions.orderedStream()
                   .filter(definition -> map.containsKey(definition.name()))
                   .filter(definition -> map.get(definition.name()).processorMode() != definition.mode())
                   .forEach(definition -> map.put(
                           definition.name(),
                           EventProcessorProperties.getProcessor(
                                   environment,
                                   definition.name(),
                                   EventProcessorProperties.Mode.valueOf(definition.mode().name())
                           )
                   ));
        // Set overall Processor default if absent
        map.putIfAbsent(
                EventProcessorSettings.DEFAULT,
                EventProcessorProperties.getDefaultProcessor(environment, EventProcessorProperties.Mode.POOLED)
        );
        // Set Processor type specific defaults if absent
        map.putIfAbsent(
                EventProcessorSettings.DEFAULT_POOLED,
                EventProcessorProperties.getDefaultProcessor(environment, EventProcessorProperties.Mode.POOLED)
        );
        map.putIfAbsent(
                EventProcessorSettings.DEFAULT_SUBSCRIBING,
                EventProcessorProperties.getDefaultProcessor(environment, EventProcessorProperties.Mode.SUBSCRIBING)
        );
        return new EventProcessorSettings.MapWrapper(map);
    }

    @ConditionalOnMissingBean
    @Bean
    ProcessorModuleFactory processorModuleFactory(
            List<EventProcessorDefinition> eventProcessorDefinitions,
            EventProcessorSettings.MapWrapper eventProcessorSettings,
            ListableBeanFactory beanFactory
    ) {
        return new DefaultProcessorModuleFactory(
                eventProcessorDefinitions, eventProcessorSettings.settings(), beanFactory
        );
    }
}
