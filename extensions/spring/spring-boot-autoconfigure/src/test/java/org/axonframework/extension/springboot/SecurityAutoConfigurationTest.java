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
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.queryhandling.QueryMessage;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.core.ResolvableType;
import org.springframework.jmx.support.RegistrationPolicy;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;

class SecurityAutoConfigurationTest {

    @Test
    void securitySupportIsNotRegisteredWhenDisabled() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class)
                .withPropertyValues("axon.security.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(MessageAuthorizationDispatchInterceptor.class);
                    assertThat(context).doesNotHaveBean(SecuredMessageHandlerDefinition.class);
                });
    }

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
    void eventHandlersAreOnlySecuredWhenEnabledThroughProperty() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class)
                .run(context -> assertThat(securedEventHandlers(context.getBean(SecuredMessageHandlerDefinition.class)))
                        .isFalse());

        new ApplicationContextRunner()
                .withUserConfiguration(Context.class)
                .withPropertyValues("axon.security.event-handler=true")
                .run(context -> assertThat(securedEventHandlers(context.getBean(SecuredMessageHandlerDefinition.class)))
                        .isTrue());
    }

    private static boolean securedEventHandlers(SecuredMessageHandlerDefinition definition) {
        return (boolean) ReflectionTestUtils.getField(definition, "securedEventHandlers");
    }

    @Test
    void handlerEnhancerDefinitionIsNotRegisteredWithoutSecuredAnnotation() {
        new ApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("org.springframework.security.access.annotation.Secured"))
                .withUserConfiguration(Context.class)
                .run(context -> assertFalse(context.containsBean("securedMessageHandlerDefinition")));
    }

    @Test
    void dispatchInterceptorsAreRegisteredForCommandsAndQueriesOnly() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class)
                .run(context -> {
                    assertThat(context.getBeanNamesForType(interceptorFor(CommandMessage.class)))
                            .containsExactly("commandAuthorizationDispatchInterceptor");
                    assertThat(context.getBeanNamesForType(interceptorFor(QueryMessage.class)))
                            .containsExactly("queryAuthorizationDispatchInterceptor");
                    assertThat(context.getBeanNamesForType(interceptorFor(EventMessage.class))).isEmpty();
                });
    }

    @Test
    void eventDispatchInterceptorIsRegisteredWhenEventHandlersAreSecured() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class)
                .withPropertyValues("axon.security.event-handler=true")
                .run(context -> assertThat(context.getBeanNamesForType(interceptorFor(EventMessage.class)))
                        .containsExactly("eventAuthorizationDispatchInterceptor"));
    }

    @Test
    void eventDispatchInterceptorBacksOffForUserDefinedInterceptorWhenEventHandlersAreSecured() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class, CustomInterceptorContext.class)
                .withPropertyValues("axon.security.event-handler=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(MessageAuthorizationDispatchInterceptor.class);
                    assertThat(context).hasBean("customInterceptor");
                });
    }

    @Test
    void genericDispatchInterceptorOfApplicationReplacesTheCommandAndQueryInterceptors() {
        new ApplicationContextRunner()
                .withUserConfiguration(Context.class, CustomInterceptorContext.class)
                .run(context -> {
                    assertThat(context.getBeanNamesForType(interceptorFor(Message.class)))
                            .containsExactly("customInterceptor");
                    assertThat(context.getBeanNamesForType(interceptorFor(CommandMessage.class))).isEmpty();
                    assertThat(context.getBeanNamesForType(interceptorFor(QueryMessage.class))).isEmpty();
                });
    }

    private static ResolvableType interceptorFor(Class<? extends Message> messageType) {
        return ResolvableType.forClassWithGenerics(MessageAuthorizationDispatchInterceptor.class, messageType);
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
                    assertThat(context).doesNotHaveBean("commandAuthorizationDispatchInterceptor");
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

    @EnableAutoConfiguration
    @ContextConfiguration
    public static class Context {

    }
}
