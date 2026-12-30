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
import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.correlation.CorrelationDataProvider;
import org.axonframework.messaging.core.correlation.SimpleCorrelationDataProvider;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.queryhandling.QueryMessage;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.core.ResolvableType;
import org.springframework.jmx.support.RegistrationPolicy;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Spring Boot applications with the starter, its own JPA event and token store, {@code @Secured} on event handlers, and
 * {@code axon.security.event-handler} on or off.
 */
@ExtendWith(OutputCaptureExtension.class)
class SecuredEventHandlerToggleTest {

    private static final String ON = "axon.security.event-handler=true";
    private static final String SUBSCRIBING =
            "axon.eventhandling.processors[" + SecuredEventHandlerToggleTest.class.getPackageName()
                    + "].mode=subscribing";
    private static final String ACCEPTED = "accepted";
    private static final String REJECTED = "UnauthorizedMessageException";

    private static final List<String> CLASS_SECURED = new CopyOnWriteArrayList<>();
    private static final List<String> METHOD_SECURED = new CopyOnWriteArrayList<>();
    private static final Map<String, String> AUTHORITIES = new ConcurrentHashMap<>();

    private final ApplicationContextRunner app =
            new ApplicationContextRunner().withUserConfiguration(Application.class, CommandSide.class);
    private final ApplicationContextRunner classSecured = app.withUserConfiguration(ClassSecured.class);
    private final ApplicationContextRunner methodSecured = app.withUserConfiguration(MethodSecured.class);

    @BeforeEach
    void clear() {
        CLASS_SECURED.clear();
        METHOD_SECURED.clear();
        AUTHORITIES.clear();
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    @Nested
    class Defaults {

        @Test
        void queriesAndCommandsStayProtectedAndEventsAreHandled() {
            classSecured.run(context -> {
                login("ROLE_ADMIN");
                assertThat(send(context, new OpenAccount("1"))).isEqualTo(REJECTED);
                assertThat(query(context)).isEqualTo(REJECTED);
                login("ROLE_USER");
                assertThat(send(context, new OpenAccount("2"))).isEqualTo(ACCEPTED);
                assertThat(query(context)).isEqualTo(ACCEPTED);
                logout();
                assertThat(publish(context, "3")).isEqualTo(ACCEPTED);
                assertHandles("defaults, class", CLASS_SECURED, "2", "3");
            });
        }

        @Test
        void noInterceptorForEvents() {
            classSecured.run(context -> assertThat(eventInterceptors(context)).isEmpty());
        }
    }

    @Nested
    class PropertyIsTrue {

        @Test
        void pooledHandlesEventsOfAUser() {
            classSecured.withPropertyValues(ON).run(context -> {
                login("ROLE_USER");
                probe("property true, interceptors for events", eventInterceptors(context));
                assertThat(send(context, new OpenAccount("1"))).isEqualTo(ACCEPTED);
                assertThat(publish(context, "2")).isEqualTo(ACCEPTED);
                assertHandles("property true, pooled, user", CLASS_SECURED, "1", "2");
                probe("property true, authorities", AUTHORITIES);
                assertThat(eventInterceptors(context)).hasSize(1);
                assertThat(AUTHORITIES).containsOnly(Map.entry("1", "ROLE_USER"), Map.entry("2", "ROLE_USER"));
            });
        }

        @Test
        void pooledRejectsEventsOfAnAdmin() {
            classSecured.withPropertyValues(ON).run(context -> {
                login("ROLE_ADMIN");
                assertThat(publish(context, "1")).isEqualTo(ACCEPTED);
                assertHandlesNothing("property true, pooled, admin", CLASS_SECURED);
            });
        }

        @Test
        void subscribingAcceptsAUserAndRejectsAnAdmin() {
            classSecured.withPropertyValues(ON, SUBSCRIBING).run(context -> {
                login("ROLE_ADMIN");
                String admin = publish(context, "1");
                login("ROLE_USER");
                String user = publish(context, "2");
                probe("property true, subscribing", "admin=" + admin + ", user=" + user + ", handled=" + CLASS_SECURED);
                assertThat(admin).isEqualTo(REJECTED);
                assertThat(user).isEqualTo(ACCEPTED);
                assertThat(CLASS_SECURED).containsExactly("2");
            });
        }

        @Test
        void rejectsEventPublishedWithoutALogin() {
            classSecured.withPropertyValues(ON).run(context -> {
                assertThat(publish(context, "1")).isEqualTo(ACCEPTED);
                assertHandlesNothing("property true, event published without a login", CLASS_SECURED);
            });
        }

        @Test
        void rejectsEventStoredBeforeItWasSwitchedOn() {
            String url = "spring.datasource.url=jdbc:hsqldb:mem:" + UUID.randomUUID();
            String keep = "spring.jpa.hibernate.ddl-auto=update";
            app.withPropertyValues(url, keep).run(context -> {
                login("ROLE_USER");
                assertThat(send(context, new OpenAccount("old"))).isEqualTo(ACCEPTED);
            });
            classSecured.withPropertyValues(url, keep, ON).run(context -> {
                login("ROLE_USER");
                assertThat(send(context, new OpenAccount("new"))).isEqualTo(ACCEPTED);
                await().during(Duration.ofSeconds(4)).atMost(Duration.ofSeconds(6))
                       .untilAsserted(() -> assertThat(CLASS_SECURED).doesNotContain("old"));
                probe("property true, one event stored before, handled", CLASS_SECURED);
            });
        }
    }

    /** An application that upgrades from main had to declare its own interceptor bean, the starter had none. */
    @Nested
    class MethodSecuredInAnApplicationWithItsOwnInterceptor {

        @Test
        void eventOfAUserIsRejectedAtDefaults(CapturedOutput output) {
            try {
                methodSecured.withUserConfiguration(OwnBeanForMessages.class)
                             .run(context -> assertOnlyAdminEventIsHandled(context, "own <Message> bean, defaults"));
            } finally {
                List<String> lines = output.getAll().lines().toList();
                probe("own <Message> bean, defaults, log lines about @Secured",
                      lines.stream().filter(l -> l.contains("@Secured") && !l.contains("PROBE")).toList()
                              + " of " + lines.size() + " captured");
            }
        }

        @Test
        void eventOfAUserIsRejectedWhenPropertyIsTrue() {
            methodSecured.withUserConfiguration(OwnBeanForMessages.class).withPropertyValues(ON)
                         .run(context -> assertOnlyAdminEventIsHandled(context, "own <Message> bean, property true"));
        }

        /** No interceptor for events: a provider copies the authorities of the command to its events. */
        @Test
        void eventOfAUserIsRejectedAtDefaultsWithACorrelationDataProvider() {
            methodSecured.withUserConfiguration(OwnBeansForCommandsAndQueries.class, Correlation.class)
                         .run(context -> assertOnlyAdminEventIsHandled(context, "own provider, defaults"));
        }

        private void assertOnlyAdminEventIsHandled(AssertableApplicationContext context, String name) {
            login("ROLE_ADMIN", "ROLE_USER");
            assertThat(send(context, new OpenAccount("1"))).isEqualTo(ACCEPTED);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(METHOD_SECURED).contains("1"));
            login("ROLE_USER");
            assertThat(send(context, new OpenAccount("2"))).isEqualTo(ACCEPTED);
            try {
                await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5))
                       .untilAsserted(() -> assertThat(METHOD_SECURED).containsExactly("1"));
            } finally {
                probe(name + ", @Secured(ADMIN) method handled", METHOD_SECURED);
            }
        }
    }

    /** Is the property the only thing to set, also for an application with its own interceptor beans? */
    @Nested
    class PropertyIsTrueInAnApplicationWithItsOwnInterceptor {

        @Test
        void forCommandsAndQueries() {
            classSecured.withUserConfiguration(OwnBeansForCommandsAndQueries.class).withPropertyValues(ON)
                        .run(context -> assertUserEventIsHandled(context, "own command and query beans"));
        }

        @Test
        void forCommandsAndQueriesSubscribing() {
            classSecured.withUserConfiguration(OwnBeansForCommandsAndQueries.class)
                        .withPropertyValues(ON, SUBSCRIBING)
                        .run(context -> {
                            login("ROLE_USER");
                            String result = send(context, new OpenAccount("1"));
                            probe("property true, own command and query beans, subscribing, command", result);
                            assertThat(result).isEqualTo(ACCEPTED);
                        });
        }

        @Test
        void forAllMessages() {
            classSecured.withUserConfiguration(OwnBeanForMessages.class).withPropertyValues(ON)
                        .run(context -> assertUserEventIsHandled(context, "own <Message> bean"));
        }

        private void assertUserEventIsHandled(AssertableApplicationContext context, String name) {
            login("ROLE_USER");
            assertThat(send(context, new OpenAccount("1"))).isEqualTo(ACCEPTED);
            probe("property true, " + name + ", interceptors for events", eventInterceptors(context));
            assertHandles("property true, " + name, CLASS_SECURED, "1");
        }
    }

    private static void assertHandles(String name, List<String> handled, String... ids) {
        try {
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(handled).containsExactlyInAnyOrder(ids));
        } finally {
            probe(name + ", handled", handled);
        }
    }

    private static void assertHandlesNothing(String name, List<String> handled) {
        try {
            await().during(Duration.ofSeconds(4)).atMost(Duration.ofSeconds(6))
                   .untilAsserted(() -> assertThat(handled).isEmpty());
        } finally {
            probe(name + ", handled", handled);
        }
    }

    private static List<String> eventInterceptors(AssertableApplicationContext context) {
        return List.of(context.getBeanNamesForType(ResolvableType.forClassWithGenerics(
                MessageAuthorizationDispatchInterceptor.class, EventMessage.class)));
    }

    private static void login(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "pw", roles));
    }

    private static String publish(AssertableApplicationContext context, String id) {
        return result(context.getBean(EventGateway.class).publish(List.of(new AccountOpened(id))));
    }

    private static String send(AssertableApplicationContext context, Object command) {
        return result(context.getBean(CommandGateway.class).send(command).getResultMessage());
    }

    private static String query(AssertableApplicationContext context) {
        return result(context.getBean(QueryGateway.class).query(new FindAccount("1"), String.class));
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

    private static void probe(String name, Object value) {
        System.out.println("PROBE " + name + " -> " + value);
    }

    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class Application {

    }

    static class CommandSide {

        @Bean
        AccountHandler accountHandler() {
            return new AccountHandler();
        }
    }

    static class ClassSecured {

        @Bean
        AccountProjection accountProjection() {
            return new AccountProjection();
        }
    }

    static class MethodSecured {

        @Bean
        MethodSecuredProjection methodSecuredProjection() {
            return new MethodSecuredProjection();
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
    static class OwnBeansForCommandsAndQueries {

        @Bean
        MessageAuthorizationDispatchInterceptor<CommandMessage> ownForCommands() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }

        @Bean
        MessageAuthorizationDispatchInterceptor<QueryMessage> ownForQueries() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }
    }

    static class Correlation {

        @Bean
        CorrelationDataProvider authoritiesProvider() {
            return new SimpleCorrelationDataProvider("authorities");
        }
    }

    static class AccountHandler {

        @Secured("ROLE_USER")
        @CommandHandler
        void handle(OpenAccount command, EventAppender appender) {
            appender.append(new AccountOpened(command.id()));
        }
    }

    @Secured("ROLE_USER")
    static class AccountProjection {

        @EventHandler
        void on(AccountOpened event, Metadata metadata) {
            AUTHORITIES.put(event.id(), metadata.getOrDefault("authorities", "none"));
            CLASS_SECURED.add(event.id());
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
            METHOD_SECURED.add(event.id());
        }
    }

    record OpenAccount(String id) {

    }

    record FindAccount(String id) {

    }

    record AccountOpened(String id) {

    }
}
