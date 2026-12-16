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

import org.axonframework.common.configuration.Module;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.EventSourcingHandler;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine;
import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ContextConfiguration;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

/**
 * Test class validating that a class-level {@link Secured} annotation on an {@link EventSourcedEntity} restricts who
 * may send commands to it, without restricting which stored events can evolve it.
 * <p>
 * The application is wired the way the reference guide describes it: Spring Boot registers the
 * {@link org.axonframework.extension.spring.authorization.SecuredMessageHandlerDefinition} and the application
 * declares a {@link MessageAuthorizationDispatchInterceptor} bean.
 */
class SecuredEventSourcedEntityTest {

    private final ApplicationContextRunner testApplicationContext =
            new ApplicationContextRunner().withUserConfiguration(TestContext.class)
                                          .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void commandAllowedByMethodLevelAnnotationAppliesItsOwnEvent() {
        testApplicationContext.run(context -> {
            CommandGateway commandGateway = context.getBean(CommandGateway.class);
            // given
            authenticate("alice", "ROLE_USER");
            commandGateway.sendAndWait(new OpenAccount("account-1"));

            // when
            authenticate("bob", "ROLE_ADMIN");

            // then the AccountClosed event carries only ROLE_ADMIN, and the entity must still apply it
            assertThatCode(() -> commandGateway.send(new CloseAccount("account-1"))
                                               .getResultMessage()
                                               .orTimeout(5, TimeUnit.SECONDS)
                                               .join())
                    .doesNotThrowAnyException();
        });
    }

    @Test
    void entityStillLoadsWhenStoredEventCarriesNoAuthorities() {
        testApplicationContext.run(context -> {
            CommandGateway commandGateway = context.getBean(CommandGateway.class);
            // given
            authenticate("alice", "ROLE_USER");
            commandGateway.sendAndWait(new OpenAccount("account-1"));
            // an event published without an Authentication, for example by a scheduled job or before the
            // dispatch interceptor bean was declared, carries no authorities metadata
            SecurityContextHolder.clearContext();
            context.getBean(EventGateway.class)
                   .publish(List.of(new AccountFrozen("account-1")))
                   .orTimeout(5, TimeUnit.SECONDS)
                   .join();

            // when
            authenticate("alice", "ROLE_USER");

            // then
            assertThatCode(() -> commandGateway.send(new Deposit("account-1", 10))
                                               .getResultMessage()
                                               .orTimeout(5, TimeUnit.SECONDS)
                                               .join())
                    .doesNotThrowAnyException();
        });
    }

    @Test
    void documentedDispatchInterceptorBeanStoresUsernameAndAuthoritiesInEvents() {
        testApplicationContext.run(context -> {
            // given
            authenticate("alice", "ROLE_USER");

            // when
            context.getBean(CommandGateway.class).sendAndWait(new OpenAccount("account-1"));

            // then no correlation data provider is configured, yet the stored event carries both keys
            RecordingEventHandler recorder = context.getBean(RecordingEventHandler.class);
            await().atMost(Duration.ofSeconds(5)).until(() -> !recorder.metadata.isEmpty());
            System.out.println("PROBE stored AccountOpened metadata: " + recorder.metadata.getFirst());
            assertThat(recorder.metadata.getFirst()).containsEntry("username", "alice")
                                                    .containsEntry("authorities", "ROLE_USER");
        });
    }

    private static void authenticate(String name, String... authorities) {
        SecurityContextHolder.getContext()
                             .setAuthentication(new TestingAuthenticationToken(name, "credentials", authorities));
    }

    @ContextConfiguration
    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    private static class TestContext {

        /** Uses the converter constructor so the same test compiles against main, where it is the only one. */
        @SuppressWarnings("removal")
        @Bean
        public MessageAuthorizationDispatchInterceptor<Message> authorizationDispatchInterceptor() {
            return new MessageAuthorizationDispatchInterceptor<>(
                    new org.axonframework.conversion.jackson.JacksonConverter()
            );
        }

        @Bean
        public EventStorageEngine eventStorageEngine() {
            return new InMemoryEventStorageEngine();
        }

        @Bean
        public RecordingEventHandler recordingEventHandler() {
            return new RecordingEventHandler();
        }

        @Bean
        public Module accountEntityModule() {
            return EventSourcedEntityModule.autodetected(String.class, Account.class);
        }
    }

    static class RecordingEventHandler {

        private final List<Metadata> metadata = new CopyOnWriteArrayList<>();

        @EventHandler
        public void on(AccountOpened event, Metadata eventMetadata) {
            metadata.add(eventMetadata);
        }
    }

    @SuppressWarnings("unused")
    @Secured("ROLE_USER")
    @EventSourcedEntity(tagKey = "accountId")
    static class Account {

        private boolean open;

        @EntityCreator
        public Account() {
        }

        @CommandHandler
        public static void handle(OpenAccount command, EventAppender appender) {
            appender.append(new AccountOpened(command.accountId()));
        }

        @CommandHandler
        public void handle(Deposit command, EventAppender appender) {
            appender.append(new MoneyDeposited(command.accountId(), command.amount()));
        }

        @Secured("ROLE_ADMIN")
        @CommandHandler
        public void handle(CloseAccount command, EventAppender appender) {
            appender.append(new AccountClosed(command.accountId()));
        }

        @EventSourcingHandler
        public void on(AccountOpened event) {
            open = true;
        }

        @EventSourcingHandler
        public void on(MoneyDeposited event) {
        }

        @EventSourcingHandler
        public void on(AccountFrozen event) {
        }

        @EventSourcingHandler
        public void on(AccountClosed event) {
            open = false;
        }
    }

    record OpenAccount(String accountId) {

    }

    record Deposit(@TargetEntityId String accountId, int amount) {

    }

    record CloseAccount(@TargetEntityId String accountId) {

    }

    record AccountOpened(@EventTag String accountId) {

    }

    record MoneyDeposited(@EventTag String accountId, int amount) {

    }

    record AccountFrozen(@EventTag String accountId) {

    }

    record AccountClosed(@EventTag String accountId) {

    }
}
