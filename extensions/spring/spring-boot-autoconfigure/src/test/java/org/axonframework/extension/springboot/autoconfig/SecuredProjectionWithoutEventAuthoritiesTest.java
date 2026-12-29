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

import jakarta.persistence.EntityManagerFactory;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Spring Boot applications that use the starter with its own JPA event and token store, and {@code @Secured}.
 */
class SecuredProjectionWithoutEventAuthoritiesTest {

    private static final String PROCESSOR = SecuredProjectionWithoutEventAuthoritiesTest.class.getPackageName();
    private static final String ACCEPTED = "accepted";
    private static final String REJECTED = "UnauthorizedMessageException";

    private static final List<String> PROJECTION = new CopyOnWriteArrayList<>();
    private static final List<String> NEIGHBOUR = new CopyOnWriteArrayList<>();
    private static final Map<String, String> AUTHORITIES = new ConcurrentHashMap<>();

    private final ApplicationContextRunner app =
            new ApplicationContextRunner().withUserConfiguration(Application.class);

    @BeforeEach
    void clear() {
        PROJECTION.clear();
        NEIGHBOUR.clear();
        AUTHORITIES.clear();
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    /** {@code @Secured("ROLE_USER")} on the class of a projection, to protect its query. */
    @Nested
    class ProjectionSecuredOnItsClass {

        private final ApplicationContextRunner pooled = app.withUserConfiguration(Projections.class);
        private final ApplicationContextRunner subscribing =
                pooled.withPropertyValues("axon.eventhandling.processors[" + PROCESSOR + "].mode=subscribing");

        @Test
        void handlesEventPublishedByAUser() {
            pooled.run(context -> {
                login("ROLE_USER");
                publish(context, "1");
                assertProjectionHandles(context, "1");
            });
        }

        @Test
        void handlesEventPublishedByAnAdmin() {
            pooled.run(context -> {
                login("ROLE_ADMIN");
                publish(context, "1");
                assertProjectionHandles(context, "1");
            });
        }

        @Test
        void otherHandlerInTheSameProcessorHandlesEachEventOnce() {
            pooled.run(context -> {
                login("ROLE_USER");
                publish(context, "1");
                publish(context, "2");
                try {
                    await().during(Duration.ofSeconds(8)).atMost(Duration.ofSeconds(12))
                           .untilAsserted(() -> assertThat(NEIGHBOUR).containsExactly("1", "2"));
                } finally {
                    probe("other handler in the same processor", NEIGHBOUR);
                }
            });
        }

        @Test
        void answersTheQueryOfAUser() {
            pooled.run(context -> {
                login("ROLE_USER");
                assertThat(query(context, new FindAccount("1"))).isEqualTo(ACCEPTED);
            });
        }

        @Test
        void subscribingProcessorLetsAUserPublish() {
            subscribing.run(context -> {
                login("ROLE_USER");
                String result = result(context.getBean(EventGateway.class).publish(List.of(new AccountOpened("1"))));
                probe("subscribing, EventGateway", result + ", stored=" + storedEvents(context)
                        + ", projection=" + PROJECTION);
                assertThat(result).isEqualTo(ACCEPTED);
                assertThat(PROJECTION).containsExactly("1");
            });
        }

        @Test
        void subscribingProcessorLetsTheCommandOfAUserSucceed() {
            subscribing.run(context -> {
                login("ROLE_USER");
                String result = send(context, new OpenAccount("1"));
                probe("subscribing, command", result + ", stored=" + storedEvents(context)
                        + ", projection=" + PROJECTION);
                assertThat(result).isEqualTo(ACCEPTED);
                assertThat(storedEvents(context)).isEqualTo(1);
                assertThat(PROJECTION).containsExactly("1");
            });
        }

        private void assertProjectionHandles(AssertableApplicationContext context, String... ids) {
            try {
                await().atMost(Duration.ofSeconds(10))
                       .untilAsserted(() -> assertThat(PROJECTION).containsExactly(ids));
            } finally {
                StreamingEventProcessor processor =
                        context.getBean(AxonConfiguration.class).getModuleConfigurations().stream()
                               .flatMap(m -> m.getComponents(StreamingEventProcessor.class).values().stream())
                               .findFirst().orElseThrow();
                probe("pooled, projection", PROJECTION + ", running=" + processor.isRunning()
                        + ", error=" + processor.isError() + ", segments=" + processor.processingStatus().size());
            }
        }
    }

    /** {@code @Secured("ROLE_ADMIN")} on the event handler method, in an application that adds authorities to events. */
    @Nested
    class EventHandlerSecuredOnItsMethod {

        @Test
        void rejectsEventOfAUserAndHandlesEventOfAnAdmin() {
            app.withUserConfiguration(OwnBeanForMessages.class, MethodSecured.class).run(context -> {
                login("ROLE_ADMIN");
                publish(context, "1");
                await().atMost(Duration.ofSeconds(10))
                       .untilAsserted(() -> assertThat(PROJECTION).containsExactly("1"));
                login("ROLE_USER");
                publish(context, "2");
                await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5))
                       .untilAsserted(() -> assertThat(PROJECTION).containsExactly("1"));
            });
        }
    }

    @Nested
    class AuthoritiesPerMessageType {

        private final ApplicationContextRunner recording = app.withUserConfiguration(Recorders.class);

        @Test
        void starterAddsThemToCommandsAndQueriesOnly() {
            recording.run(context -> {
                sendAllAsAdmin(context);
                assertThat(AUTHORITIES).containsOnly(Map.entry("command", "ROLE_ADMIN"),
                                                     Map.entry("query", "ROLE_ADMIN"),
                                                     Map.entry("event", "none"));
                assertThat(send(context, new CloseAccount("1"))).isEqualTo(ACCEPTED);
                assertThat(query(context, new FindSecret("1"))).isEqualTo(ACCEPTED);
            });
        }

        @Test
        void ownBeanForAllMessagesReplacesBothAndAddsThemToEvents() {
            recording.withUserConfiguration(OwnBeanForMessages.class).run(context -> {
                sendAllAsAdmin(context);
                assertThat(context).hasSingleBean(MessageAuthorizationDispatchInterceptor.class);
                assertThat(AUTHORITIES).containsOnly(Map.entry("command", "ROLE_ADMIN"),
                                                     Map.entry("query", "ROLE_ADMIN"),
                                                     Map.entry("event", "ROLE_ADMIN"));
            });
        }

        @Test
        void ownBeanForCommandsRemovesThemFromQueries() {
            recording.withUserConfiguration(OwnBeanForCommands.class).run(context -> {
                sendAllAsAdmin(context);
                assertThat(context).hasSingleBean(MessageAuthorizationDispatchInterceptor.class);
                assertThat(AUTHORITIES).containsOnly(Map.entry("command", "ROLE_ADMIN"),
                                                     Map.entry("query", "none"),
                                                     Map.entry("event", "none"));
                assertThat(send(context, new CloseAccount("1"))).isEqualTo(ACCEPTED);
                assertThat(query(context, new FindSecret("1"))).isEqualTo(REJECTED);
            });
        }

        @Test
        void ownBeanForEventsRemovesThemFromCommandsAndQueries() {
            recording.withUserConfiguration(OwnBeanForEvents.class).run(context -> {
                sendAllAsAdmin(context);
                assertThat(context).hasSingleBean(MessageAuthorizationDispatchInterceptor.class);
                assertThat(AUTHORITIES).containsOnly(Map.entry("command", "none"),
                                                     Map.entry("query", "none"),
                                                     Map.entry("event", "ROLE_ADMIN"));
                assertThat(send(context, new CloseAccount("1"))).isEqualTo(REJECTED);
                assertThat(query(context, new FindSecret("1"))).isEqualTo(REJECTED);
            });
        }

        private void sendAllAsAdmin(AssertableApplicationContext context) {
            login("ROLE_ADMIN");
            assertThat(send(context, new OpenAccount("1"))).isEqualTo(ACCEPTED);
            assertThat(query(context, new FindAccount("1"))).isEqualTo(ACCEPTED);
            publish(context, "1");
            await().atMost(Duration.ofSeconds(10)).until(() -> AUTHORITIES.size() == 3);
            probe("authorities", AUTHORITIES);
        }
    }

    private static void login(String role) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "pw", role));
    }

    private static void publish(AssertableApplicationContext context, String id) {
        assertThat(result(context.getBean(EventGateway.class).publish(List.of(new AccountOpened(id)))))
                .isEqualTo(ACCEPTED);
    }

    private static String send(AssertableApplicationContext context, Object command) {
        return result(context.getBean(CommandGateway.class).send(command).getResultMessage());
    }

    private static String query(AssertableApplicationContext context, Object query) {
        return result(context.getBean(QueryGateway.class).query(query, String.class));
    }

    private static String result(CompletableFuture<?> future) {
        try {
            future.orTimeout(5, TimeUnit.SECONDS).join();
            return ACCEPTED;
        } catch (Exception e) {
            Throwable root = e;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            return root.getClass().getSimpleName();
        }
    }

    private static long storedEvents(AssertableApplicationContext context) {
        try (var entityManager = context.getBean(EntityManagerFactory.class).createEntityManager()) {
            return entityManager.createQuery("select count(e) from AggregateEventEntry e", Long.class)
                                .getSingleResult();
        }
    }

    private static void probe(String name, Object value) {
        System.out.println("PROBE " + name + " -> " + value);
    }

    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class Application {

    }

    static class Projections {

        @Bean
        AccountHandler accountHandler() {
            return new AccountHandler();
        }

        @Bean
        AccountProjection accountProjection() {
            return new AccountProjection();
        }

        @Bean
        OtherProjection otherProjection() {
            return new OtherProjection();
        }
    }

    static class MethodSecured {

        @Bean
        MethodSecuredProjection methodSecuredProjection() {
            return new MethodSecuredProjection();
        }
    }

    static class Recorders {

        @Bean
        AccountHandler accountHandler() {
            return new AccountHandler();
        }

        @Bean
        Recorder recorder() {
            return new Recorder();
        }
    }

    // The deprecated constructor compiles on main and on the PR.
    @SuppressWarnings("removal")
    static class OwnBeanForMessages {

        @Bean
        MessageAuthorizationDispatchInterceptor<Message> own() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }
    }

    @SuppressWarnings("removal")
    static class OwnBeanForCommands {

        @Bean
        MessageAuthorizationDispatchInterceptor<CommandMessage> own() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }
    }

    @SuppressWarnings("removal")
    static class OwnBeanForEvents {

        @Bean
        MessageAuthorizationDispatchInterceptor<EventMessage> own() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }
    }

    static class AccountHandler {

        @CommandHandler
        void handle(OpenAccount command, Metadata metadata, EventAppender appender) {
            AUTHORITIES.put("command", metadata.getOrDefault("authorities", "none"));
            appender.append(new AccountOpened(command.id()));
        }

        @Secured("ROLE_ADMIN")
        @CommandHandler
        void handle(CloseAccount command) {
        }
    }

    @Secured("ROLE_USER")
    static class AccountProjection {

        @EventHandler
        void on(AccountOpened event) {
            PROJECTION.add(event.id());
        }

        @QueryHandler
        String handle(FindAccount query) {
            return "account";
        }
    }

    static class MethodSecuredProjection {

        @Secured("ROLE_ADMIN")
        @EventHandler
        void on(AccountOpened event) {
            PROJECTION.add(event.id());
        }
    }

    static class OtherProjection {

        @EventHandler
        void on(AccountOpened event) {
            NEIGHBOUR.add(event.id());
        }
    }

    static class Recorder {

        @EventHandler
        void on(AccountOpened event, Metadata metadata) {
            AUTHORITIES.put("event", metadata.getOrDefault("authorities", "none"));
        }

        @QueryHandler
        String handle(FindAccount query, Metadata metadata) {
            AUTHORITIES.put("query", metadata.getOrDefault("authorities", "none"));
            return "account";
        }

        @Secured("ROLE_ADMIN")
        @QueryHandler
        String handle(FindSecret query) {
            return "secret";
        }
    }

    record OpenAccount(String id) {

    }

    record CloseAccount(String id) {

    }

    record FindAccount(String id) {

    }

    record FindSecret(String id) {

    }

    record AccountOpened(String id) {

    }
}
