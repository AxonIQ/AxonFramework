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

import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine;
import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.queryhandling.QueryMessage;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Spring Boot applications with an in-memory event store that use {@code @Secured} on their handlers.
 */
class SecuredProjectionAndEventMetadataTest {

    private static final List<String> HANDLED = new CopyOnWriteArrayList<>();
    private static final List<Map<String, String>> EVENT_METADATA = new CopyOnWriteArrayList<>();

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withUserConfiguration(Application.class)
            .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");

    @BeforeEach
    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        HANDLED.clear();
        EVENT_METADATA.clear();
    }

    @Test
    void projectionSecuredForUsersHandlesEventPublishedByAnAdmin() {
        app.withUserConfiguration(AuthoritiesOnAllMessages.class, ProjectionConfiguration.class).run(context -> {
            // given
            login("ROLE_ADMIN");
            publish(context, "published by an admin");
            login("ROLE_USER");
            publish(context, "published by a user");

            // when / then
            await().atMost(Duration.ofSeconds(10))
                   .untilAsserted(() -> assertThat(HANDLED).containsExactly("published by an admin",
                                                                            "published by a user"));
        });
    }

    @Test
    void ownBeansForCommandsAndQueriesKeepTheChecksAndLeaveEventsWithoutAuthorities() {
        app.withUserConfiguration(AuthoritiesOnCommandsAndQueries.class, HandlerConfiguration.class).run(context -> {
            // given
            login("ROLE_USER");

            // when / then a user is rejected
            assertThatThrownBy(() -> send(context)).hasStackTraceContaining("UnauthorizedMessageException");
            assertThatThrownBy(() -> query(context)).hasStackTraceContaining("UnauthorizedMessageException");

            // when / then an admin is accepted
            login("ROLE_ADMIN");
            send(context);
            assertThat(query(context)).isEqualTo("10");

            // when / then the event has no authorities
            publish(context, "1");
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(EVENT_METADATA).hasSize(1));
            assertThat(EVENT_METADATA.getFirst()).doesNotContainKey("authorities");
        });
    }

    private static void login(String role) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "pw", role));
    }

    private static void publish(AssertableApplicationContext context, String id) {
        context.getBean(EventGateway.class).publish(List.of(new AccountOpened(id)))
               .orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static void send(AssertableApplicationContext context) {
        context.getBean(CommandGateway.class).send(new FreezeAccount("1")).getResultMessage()
               .orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static String query(AssertableApplicationContext context) {
        return context.getBean(QueryGateway.class).query(new FindBalance("1"), String.class)
                      .orTimeout(5, TimeUnit.SECONDS).join();
    }

    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class Application {

        @Bean
        TokenStore tokenStore() {
            return new InMemoryTokenStore();
        }

        @Bean
        EventStorageEngine eventStorageEngine() {
            return new InMemoryEventStorageEngine();
        }
    }

    // The deprecated constructor compiles on main and on the PR.
    @SuppressWarnings("removal")
    static class AuthoritiesOnAllMessages {

        @Bean
        MessageAuthorizationDispatchInterceptor<Message> authorities() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }
    }

    @SuppressWarnings("removal")
    static class AuthoritiesOnCommandsAndQueries {

        @Bean
        MessageAuthorizationDispatchInterceptor<CommandMessage> commandAuthorities() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }

        @Bean
        MessageAuthorizationDispatchInterceptor<QueryMessage> queryAuthorities() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }
    }

    static class ProjectionConfiguration {

        @Bean
        AccountProjection accountProjection() {
            return new AccountProjection();
        }
    }

    @Secured("ROLE_USER")
    static class AccountProjection {

        @EventHandler
        void on(AccountOpened event) {
            HANDLED.add(event.id());
        }

        @QueryHandler
        String handle(FindBalance query) {
            return "10";
        }
    }

    static class HandlerConfiguration {

        @Bean
        AccountHandler accountHandler() {
            return new AccountHandler();
        }

        @Bean
        MetadataRecorder metadataRecorder() {
            return new MetadataRecorder();
        }
    }

    static class AccountHandler {

        @Secured("ROLE_ADMIN")
        @CommandHandler
        void handle(FreezeAccount command) {
        }

        @Secured("ROLE_ADMIN")
        @QueryHandler
        String handle(FindBalance query) {
            return "10";
        }
    }

    static class MetadataRecorder {

        @EventHandler
        void on(AccountOpened event, Metadata metadata) {
            EVENT_METADATA.add(Map.copyOf(metadata));
        }
    }

    record FreezeAccount(String id) {

    }

    record FindBalance(String id) {

    }

    record AccountOpened(String id) {

    }
}
