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

import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.extension.spring.authorization.SecuredMessageHandlerDefinition;
import org.axonframework.extension.springboot.SecurityProperties;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.queryhandling.QueryMessage;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Autoconfiguration class that registers the Spring Security support components: the
 * {@link SecuredMessageHandlerDefinition} enforcing {@code @Secured}, and the
 * {@link MessageAuthorizationDispatchInterceptor} carrying the authorities of the current {@code Authentication} in the
 * metadata of {@link CommandMessage commands} and {@link QueryMessage queries}. {@link EventMessage Events} do not get
 * the {@code authorities} <b>by default</b>, as they are (1) stored indefinitely and (2) the authorities are only valid
 * at the time of dispatching. Setting {@code axon.security.event-handler} to {@code true} adds them, as secured event
 * handlers need them. Declare a {@code MessageAuthorizationDispatchInterceptor<Message>} bean to add them to events
 * without securing event handlers.
 * <p>
 * Only triggered if the {@code org.springframework.security.access.annotation.Secured} class is on the classpath, and
 * unless {@code axon.security.enabled} is set to {@code false}. Disabling it registers neither component, so
 * {@code @Secured} is not enforced and no {@code authorities} are added to the metadata. The {@code username} is only
 * added to the metadata when {@code axon.security.include-username} is {@code true}. {@code @EventHandler} methods are
 * never secured, unless {@code axon.security.event-handler} is {@code true}.
 *
 * @author Roald Bankras
 * @author Steven van Beelen
 * @since 4.11.0
 */
@AutoConfiguration
@AutoConfigureBefore(InterceptorAutoConfiguration.class)
@ConditionalOnClass(name = "org.springframework.security.access.annotation.Secured")
@ConditionalOnProperty(prefix = "axon.security", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityAutoConfiguration {

    /**
     * Bean creation method constructing a {@link SecuredMessageHandlerDefinition} allowing for secured message
     * handlers. {@code @EventHandler} methods are only secured when {@code axon.security.event-handler} is
     * {@code true}.
     *
     * @param properties the security properties, deciding whether event handlers are secured
     * @return the {@link HandlerEnhancerDefinition} allowing for secured message handlers
     */
    @Bean
    public HandlerEnhancerDefinition securedMessageHandlerDefinition(SecurityProperties properties) {
        return new SecuredMessageHandlerDefinition(properties.isEventHandler());
    }

    /**
     * Registers a {@link MessageAuthorizationDispatchInterceptor} for {@link CommandMessage CommandMessages} and one
     * for {@link QueryMessage QueryMessages}, adding the {@code authorities} of the current {@code Authentication} to
     * dispatched messages. A third one is registered for {@link EventMessage EventMessages} when
     * {@code axon.security.event-handler} is {@code true}.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(MessageAuthorizationDispatchInterceptor.class)
    static class DispatchInterceptorConfiguration {

        /**
         * Bean creation method constructing a {@link MessageAuthorizationDispatchInterceptor} for
         * {@link CommandMessage CommandMessages}.
         *
         * @param properties the security properties, deciding whether the {@code username} is added too
         * @return the {@link MessageAuthorizationDispatchInterceptor} propagating the current authentication to
         * commands
         */
        @Bean
        public MessageAuthorizationDispatchInterceptor<CommandMessage> commandAuthorizationDispatchInterceptor(
                SecurityProperties properties
        ) {
            return new MessageAuthorizationDispatchInterceptor<>(properties.isIncludeUsername());
        }

        /**
         * Bean creation method constructing a {@link MessageAuthorizationDispatchInterceptor} for
         * {@link QueryMessage QueryMessages}.
         *
         * @param properties the security properties, deciding whether the {@code username} is added too
         * @return the {@link MessageAuthorizationDispatchInterceptor} propagating the current authentication to queries
         */
        @Bean
        public MessageAuthorizationDispatchInterceptor<QueryMessage> queryAuthorizationDispatchInterceptor(
                SecurityProperties properties
        ) {
            return new MessageAuthorizationDispatchInterceptor<>(properties.isIncludeUsername());
        }

        /**
         * Bean creation method constructing a {@link MessageAuthorizationDispatchInterceptor} for
         * {@link EventMessage EventMessages}. Only registered when {@code axon.security.event-handler} is {@code true},
         * so the secured event handlers find the {@code authorities} on the events they handle.
         *
         * @param properties the security properties, deciding whether the {@code username} is added too
         * @return the {@link MessageAuthorizationDispatchInterceptor} propagating the current authentication to events
         */
        @Bean
        @ConditionalOnProperty(prefix = "axon.security", name = "event-handler", havingValue = "true")
        public MessageAuthorizationDispatchInterceptor<EventMessage> eventAuthorizationDispatchInterceptor(
                SecurityProperties properties
        ) {
            return new MessageAuthorizationDispatchInterceptor<>(properties.isIncludeUsername());
        }
    }
}
