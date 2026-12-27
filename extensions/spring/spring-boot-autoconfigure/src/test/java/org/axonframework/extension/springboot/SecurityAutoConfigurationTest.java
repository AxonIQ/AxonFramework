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
import org.axonframework.messaging.core.MessageDispatchInterceptor;
import org.axonframework.messaging.core.MessageDispatchInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.annotation.HandlerEnhancerDefinition;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.jspecify.annotations.Nullable;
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

import java.util.Map;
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

    @Nested
    class EndToEnd {

        @AfterEach
        void clearSecurityContext() {
            SecurityContextHolder.clearContext();
            SecuredHandler.handled.set(null);
        }

        @Test
        void commandWithSecuredPayloadIsHandledWithMatchingAuthority() {
            // given
            SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("alice", "credentials", "ROLE_ADMIN"));

            new ApplicationContextRunner()
                    .withUserConfiguration(HandlingContext.class)
                    .withPropertyValues("axon.eventstorage.jpa.polling-interval:0")
                    .run(context -> {
                        // when
                        context.getBean(CommandGateway.class).sendAndWait(new SecuredCommand("id"));

                        // then
                        assertThat(SecuredHandler.handled.get()).isEqualTo("id");
                    });
        }

        @Test
        void commandWithSecuredPayloadIsRejectedWithoutAuthentication() {
            new ApplicationContextRunner()
                    .withUserConfiguration(HandlingContext.class)
                    .withPropertyValues("axon.eventstorage.jpa.polling-interval:0")
                    .run(context -> {
                        // when / then
                        assertThatThrownBy(() -> context.getBean(CommandGateway.class)
                                                        .sendAndWait(new SecuredCommand("id")))
                                .isInstanceOf(UnauthorizedMessageException.class);
                        assertThat(SecuredHandler.handled.get()).isNull();
                    });
        }

        @Test
        void authoritiesSetByAnInterceptorOfTheApplicationAreKept() {
            // given
            SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("alice", "credentials", "SCOPE_openid"));

            new ApplicationContextRunner()
                    .withUserConfiguration(HandlingContext.class, MappingInterceptorContext.class)
                    .withPropertyValues("axon.eventstorage.jpa.polling-interval:0")
                    .run(context -> {
                        // when
                        context.getBean(CommandGateway.class).sendAndWait(new SecuredCommand("id"));

                        // then
                        assertThat(SecuredHandler.metadata.get()).containsEntry("authorities", "ROLE_ADMIN");
                    });
        }

        @Test
        void usernameIsOnlyAddedWhenEnabledThroughProperty() {
            // given
            SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("alice", "credentials", "ROLE_ADMIN"));

            new ApplicationContextRunner()
                    .withUserConfiguration(HandlingContext.class)
                    .withPropertyValues("axon.eventstorage.jpa.polling-interval:0")
                    .run(context -> {
                        // when
                        context.getBean(CommandGateway.class).sendAndWait(new SecuredCommand("id"));

                        // then
                        assertThat(SecuredHandler.metadata.get()).doesNotContainKey("username");
                    });

            new ApplicationContextRunner()
                    .withUserConfiguration(HandlingContext.class)
                    .withPropertyValues("axon.eventstorage.jpa.polling-interval:0",
                                        "axon.security.include-username:true")
                    .run(context -> {
                        // when
                        context.getBean(CommandGateway.class).sendAndWait(new SecuredCommand("id"));

                        // then
                        assertThat(SecuredHandler.metadata.get()).containsEntry("username", "alice");
                    });
        }
    }

    @Secured("ROLE_ADMIN")
    record SecuredCommand(String id) {

    }

    static class SecuredHandler {

        static final AtomicReference<String> handled = new AtomicReference<>();
        static final AtomicReference<Metadata> metadata = new AtomicReference<>();

        @CommandHandler
        void handle(SecuredCommand command, CommandMessage message) {
            handled.set(command.id());
            metadata.set(message.metadata());
        }
    }

    @EnableAutoConfiguration
    @ContextConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    public static class HandlingContext {

        @Bean
        TokenStore tokenStore() {
            return new InMemoryTokenStore();
        }

        @Bean
        SecuredHandler securedHandler() {
            return new SecuredHandler();
        }
    }

    public static class CustomInterceptorContext {

        @Bean
        MessageAuthorizationDispatchInterceptor<Message> customInterceptor() {
            return new MessageAuthorizationDispatchInterceptor<>(true);
        }
    }

    public static class MappingInterceptorContext {

        @Bean
        MessageDispatchInterceptor<Message> mapsScopesToRoles() {
            return new MessageDispatchInterceptor<>() {
                @Override
                public MessageStream<?> interceptOnDispatch(Message message,
                                                            @Nullable ProcessingContext context,
                                                            MessageDispatchInterceptorChain<Message> chain) {
                    return chain.proceed(message.andMetadata(Map.of("authorities", "ROLE_ADMIN")), context);
                }
            };
        }
    }

    @EnableAutoConfiguration
    @ContextConfiguration
    public static class Context {

    }
}
