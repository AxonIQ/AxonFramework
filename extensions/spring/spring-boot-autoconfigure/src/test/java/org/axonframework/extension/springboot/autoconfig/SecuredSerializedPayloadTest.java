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

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.configuration.Module;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine;
import org.axonframework.extension.spring.authorization.MessageAuthorizationHandlerInterceptor;
import org.axonframework.extension.spring.authorization.UnauthorizedMessageException;
import org.axonframework.messaging.commandhandling.CommandBus;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.commandhandling.GenericCommandResultMessage;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.messaging.core.GenericMessage;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.queryhandling.GenericQueryMessage;
import org.axonframework.messaging.queryhandling.QueryBus;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;
import org.springframework.security.access.annotation.Secured;
import org.springframework.test.context.ContextConfiguration;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test class validating that a {@link Secured} annotation on a payload class is enforced for a message whose payload
 * arrives serialized, as a {@code byte[]}.
 * <p>
 * A command or query routed through Axon Server reaches the local bus with a {@code byte[]} payload and a
 * {@link MessageType} naming the payload class (see {@code CommandConverter#convertCommand} in the Axon Server
 * connector). The tests build that same message and dispatch it on the bus of a Spring Boot application that declares
 * the {@link MessageAuthorizationHandlerInterceptor} bean, as the reference guide describes.
 */
class SecuredSerializedPayloadTest {

    private static final Map<String, String> USER = Map.of("authorities", "ROLE_USER");
    private static final Map<String, String> ADMIN = Map.of("authorities", "ROLE_ADMIN");
    private static final byte[] ACCOUNT_JSON = "{\"accountId\":\"a-1\"}".getBytes(StandardCharsets.UTF_8);

    private final ApplicationContextRunner testApplicationContext =
            new ApplicationContextRunner().withUserConfiguration(TestContext.class);

    @Nested
    class Commands {

        @Test
        void typedPayloadWithoutRequiredAuthorityIsRejected() {
            testApplicationContext.run(context -> {
                // when
                CompletableFuture<?> result = dispatch(context.getBean(CommandBus.class),
                                                       DeleteAccount.class, new DeleteAccount("a-1"), USER);

                // then
                assertRejected(result);
                assertThat(context.getBean(Handlers.class).handled).isEmpty();
            });
        }

        @Test
        void serializedPayloadWithRequiredAuthorityReachesTheHandler() {
            testApplicationContext.run(context -> {
                // when
                dispatch(context.getBean(CommandBus.class), DeleteAccount.class, ACCOUNT_JSON, ADMIN)
                        .orTimeout(5, TimeUnit.SECONDS).join();

                // then the byte[] message is routed and converted, so the tests below compare like with like
                assertThat(context.getBean(Handlers.class).handled).containsExactly(new DeleteAccount("a-1"));
            });
        }

        @Test
        void serializedPayloadWithoutRequiredAuthorityIsRejected() {
            testApplicationContext.run(context -> {
                // when
                CompletableFuture<?> result = dispatch(context.getBean(CommandBus.class),
                                                       DeleteAccount.class, ACCOUNT_JSON, USER);

                // then
                assertRejected(result);
                assertThat(context.getBean(Handlers.class).handled).isEmpty();
            });
        }

        @Test
        void serializedPayloadIsRejectedWhenOnlyTheMethodLevelAuthorityMatches() {
            testApplicationContext.run(context -> {
                // when the handler method asks ROLE_USER, the payload class asks ROLE_ADMIN
                CompletableFuture<?> result = dispatch(context.getBean(CommandBus.class),
                                                       ArchiveAccount.class, ACCOUNT_JSON, USER);

                // then
                assertRejected(result);
                assertThat(context.getBean(Handlers.class).handled).isEmpty();
            });
        }

        @Test
        void serializedPayloadWithoutRequiredAuthorityIsRejectedForHandlerUsingCustomCommandName() {
            testApplicationContext.run(context -> {
                // given a handler registered under a name that differs from what the payload class resolves to
                MessageTypeResolver resolver =
                        context.getBean(AxonConfiguration.class).getComponent(MessageTypeResolver.class);
                assertThat(resolver.resolveOrThrow(RenamedDelete.class).qualifiedName())
                        .isNotEqualTo(new QualifiedName("custom.delete"));

                // when
                CompletableFuture<?> result = context.getBean(CommandBus.class).dispatch(
                        new GenericCommandMessage(new MessageType("custom.delete"), ACCOUNT_JSON, USER), null
                );

                // then
                assertRejected(result);
                assertThat(context.getBean(Handlers.class).handled).isEmpty();
            });
        }

        @Test
        void annotatedCommandNameIsWhatTheResolverAndTheBusUse() {
            testApplicationContext.run(context -> {
                MessageTypeResolver resolver =
                        context.getBean(AxonConfiguration.class).getComponent(MessageTypeResolver.class);

                // then a name derived from the class name alone would not match the message name
                assertThat(resolver.resolveOrThrow(NamedDelete.class).qualifiedName())
                        .isEqualTo(new QualifiedName("bank", "delete-account"))
                        .isNotEqualTo(new QualifiedName(NamedDelete.class));
            });
        }

        @Test
        void typedPayloadOfSubtypeIsRejectedForHandlerDeclaringTheInterface() {
            testApplicationContext.run(context -> {
                // when
                CompletableFuture<?> result = context.getBean(CommandBus.class).dispatch(
                        new GenericCommandMessage(new MessageType("account.close"), new CloseAccount("a-1"), USER),
                        null
                );

                // then
                assertRejected(result);
                assertThat(context.getBean(Handlers.class).handled).isEmpty();
            });
        }

        @Test
        void lambdaHandlerGetsSerializedPayloadWithoutPayloadCheck() {
            testApplicationContext.run(context -> {
                // when
                dispatch(context.getBean(CommandBus.class), LambdaDelete.class, ACCOUNT_JSON, USER)
                        .orTimeout(5, TimeUnit.SECONDS).join();

                // then the lambda ran: nothing on the local side knows the payload class of this message
                assertThat(context.getBean(Handlers.class).handled).containsExactly("lambda");
            });
        }
    }

    @Nested
    class Queries {

        @Test
        void typedPayloadWithoutRequiredAuthorityIsRejected() {
            testApplicationContext.run(context -> {
                // when
                CompletableFuture<?> result = query(context.getBean(QueryBus.class), new FindBalance("a-1"), USER);

                // then
                assertRejected(result);
                assertThat(context.getBean(Handlers.class).handled).isEmpty();
            });
        }

        @Test
        void serializedPayloadWithRequiredAuthorityReachesTheHandler() {
            testApplicationContext.run(context -> {
                // when
                query(context.getBean(QueryBus.class), ACCOUNT_JSON, ADMIN).orTimeout(5, TimeUnit.SECONDS).join();

                // then
                assertThat(context.getBean(Handlers.class).handled).containsExactly(new FindBalance("a-1"));
            });
        }

        @Test
        void serializedPayloadWithoutRequiredAuthorityIsRejected() {
            testApplicationContext.run(context -> {
                // when
                CompletableFuture<?> result = query(context.getBean(QueryBus.class), ACCOUNT_JSON, USER);

                // then
                assertRejected(result);
                assertThat(context.getBean(Handlers.class).handled).isEmpty();
            });
        }

        private static CompletableFuture<?> query(QueryBus queryBus, Object payload, Map<String, String> metadata) {
            return queryBus.query(new GenericQueryMessage(
                    new GenericMessage(new MessageType(FindBalance.class), payload, metadata)
            ), null).first().asCompletableFuture();
        }
    }

    @Nested
    class WithoutMessageAuthorizationHandlerInterceptorBean {

        private final ApplicationContextRunner withoutInterceptor =
                new ApplicationContextRunner().withUserConfiguration(NoPayloadInterceptorContext.class);

        @Test
        void payloadAnnotationIsNotEnforcedForTypedOrSerializedPayload() {
            withoutInterceptor.run(context -> {
                // when
                CommandBus commandBus = context.getBean(CommandBus.class);
                dispatch(commandBus, DeleteAccount.class, new DeleteAccount("a-1"), USER)
                        .orTimeout(5, TimeUnit.SECONDS).join();
                dispatch(commandBus, DeleteAccount.class, ACCOUNT_JSON, USER).orTimeout(5, TimeUnit.SECONDS).join();

                // then both ran: the payload annotation alone, without the interceptor bean, changes nothing
                assertThat(context.getBean(Handlers.class).handled)
                        .containsExactly(new DeleteAccount("a-1"), new DeleteAccount("a-1"));
            });
        }
    }

    private static CompletableFuture<?> dispatch(CommandBus commandBus,
                                                 Class<?> payloadClass,
                                                 Object payload,
                                                 Map<String, String> metadata) {
        return commandBus.dispatch(new GenericCommandMessage(new MessageType(payloadClass), payload, metadata), null);
    }

    private static void assertRejected(CompletableFuture<?> result) {
        assertThatThrownBy(() -> result.orTimeout(5, TimeUnit.SECONDS).join())
                .hasRootCauseInstanceOf(UnauthorizedMessageException.class);
    }

    @ContextConfiguration
    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    private static class TestContext {

        @Bean
        public MessageAuthorizationHandlerInterceptor<Message> authorizationHandlerInterceptor() {
            return new MessageAuthorizationHandlerInterceptor<>();
        }

        @Bean
        public EventStorageEngine eventStorageEngine() {
            return new InMemoryEventStorageEngine();
        }

        @Bean
        public Handlers handlers() {
            return new Handlers();
        }

        @Bean
        public Module lambdaCommandHandlingModule(Handlers handlers) {
            return CommandHandlingModule.named("lambda-handlers")
                                        .commandHandlers()
                                        .commandHandler(new QualifiedName(LambdaDelete.class), (command, ctx) -> {
                                            handlers.handled.add("lambda");
                                            return MessageStream.just(new GenericCommandResultMessage(
                                                    new MessageType("ok"), "ok"
                                            ));
                                        })
                                        .build();
        }
    }

    @ContextConfiguration
    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    private static class NoPayloadInterceptorContext {

        @Bean
        public EventStorageEngine eventStorageEngine() {
            return new InMemoryEventStorageEngine();
        }

        @Bean
        public Handlers handlers() {
            return new Handlers();
        }
    }

    static class Handlers {

        private final List<Object> handled = new CopyOnWriteArrayList<>();

        @CommandHandler
        public void handle(DeleteAccount command) {
            handled.add(command);
        }

        @Secured("ROLE_USER")
        @CommandHandler
        public void handle(ArchiveAccount command) {
            handled.add(command);
        }

        @CommandHandler(commandName = "custom.delete")
        public void handle(RenamedDelete command) {
            handled.add(command);
        }

        @CommandHandler(commandName = "account.close")
        public void handle(AccountCommand command) {
            handled.add(command);
        }

        @QueryHandler
        public Integer handle(FindBalance query) {
            handled.add(query);
            return 42;
        }
    }

    @Secured("ROLE_ADMIN")
    record DeleteAccount(String accountId) {

    }

    @Secured("ROLE_ADMIN")
    record ArchiveAccount(String accountId) {

    }

    @Secured("ROLE_ADMIN")
    record RenamedDelete(String accountId) {

    }

    @Secured("ROLE_ADMIN")
    @Command(namespace = "bank", name = "delete-account")
    record NamedDelete(String accountId) {

    }

    interface AccountCommand {

    }

    @Secured("ROLE_ADMIN")
    record CloseAccount(String accountId) implements AccountCommand {

    }

    @Secured("ROLE_ADMIN")
    record LambdaDelete(String accountId) {

    }

    @Secured("ROLE_ADMIN")
    record FindBalance(String accountId) {

    }
}
