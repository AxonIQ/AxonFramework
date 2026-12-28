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
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Autoconfiguration class that registers the Spring Security support components: the
 * {@link SecuredMessageHandlerDefinition} enforcing {@code @Secured}, and the
 * {@link MessageAuthorizationDispatchInterceptor} carrying the authorities of the current {@code Authentication} in the
 * metadata of every message.
 * <p>
 * Only triggered if the {@code org.springframework.security.access.annotation.Secured} class is on the classpath, and
 * unless {@code axon.security.enabled} is set to {@code false}. Disabling it registers neither component, so
 * {@code @Secured} is not enforced and no {@code authorities} are added to the metadata. The {@code username} is only
 * added to the metadata when {@code axon.security.include-username} is {@code true}.
 *
 * @author Roald Bankras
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
     * handlers.
     *
     * @return the {@link HandlerEnhancerDefinition} allowing for secured message handlers
     */
    @Bean
    public HandlerEnhancerDefinition securedMessageHandlerDefinition() {
        return new SecuredMessageHandlerDefinition();
    }

    /**
     * Bean creation method constructing a {@link MessageAuthorizationDispatchInterceptor} for all {@link Message}
     * types, adding the {@code authorities} of the current {@code Authentication} to dispatched messages.
     * <p>
     * Backs off when the application declares a {@code MessageAuthorizationDispatchInterceptor} itself.
     *
     * @param properties the security properties, deciding whether the {@code username} is added too
     * @return the {@link MessageAuthorizationDispatchInterceptor} propagating the current authentication
     */
    @Bean
    @ConditionalOnMissingBean(MessageAuthorizationDispatchInterceptor.class)
    public MessageAuthorizationDispatchInterceptor<Message> messageAuthorizationDispatchInterceptor(
            SecurityProperties properties
    ) {
        return new MessageAuthorizationDispatchInterceptor<>(properties.isIncludeUsername());
    }
}
