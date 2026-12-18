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

import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.extension.spring.authorization.SecuredMessageHandlerDefinition;
import org.axonframework.extension.spring.authorization.UnauthorizedMessageException;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ContextConfiguration;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;

class SecurityAutoConfigurationTest {

    @Test
    void handlerEnhancerDefinitionIsRegistered() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class)
                .run(context -> {
                    assertNotNull(context);

                    assertTrue(context.containsBean("securedMessageHandlerDefinition"));
                    assertTrue(context.getBeansOfType(HandlerEnhancerDefinition.class)
                                      .containsKey("securedMessageHandlerDefinition"));
                    assertFalse(context.getBeansOfType(SecuredMessageHandlerDefinition.class).isEmpty());
                });
    }

    @Test
    void handlerEnhancerDefinitionIsNotRegisteredWithoutSecuredAnnotation() {
        new ApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("org.springframework.security.access.annotation.Secured"))
                .withUserConfiguration(Context.class)
                .run(context -> assertFalse(context.containsBean("securedMessageHandlerDefinition")));
    }

    @Test
    void dispatchInterceptorIsRegistered() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class)
                .run(context -> assertThat(context).hasSingleBean(MessageAuthorizationDispatchInterceptor.class));
    }

    @Test
    void dispatchInterceptorIsNotRegisteredWithoutSecuredAnnotation() {
        new ApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("org.springframework.security.access.annotation.Secured"))
                .withUserConfiguration(Context.class)
                .run(context -> assertThat(context).doesNotHaveBean(MessageAuthorizationDispatchInterceptor.class));
    }

    @Test
    void dispatchInterceptorBacksOffForUserDefinedInterceptor() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class, CustomInterceptorContext.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(MessageAuthorizationDispatchInterceptor.class);
                    assertThat(context).hasBean("customInterceptor");
                });
    }

    @EnableAutoConfiguration
    @ContextConfiguration
    public static class Context {

    }
}
