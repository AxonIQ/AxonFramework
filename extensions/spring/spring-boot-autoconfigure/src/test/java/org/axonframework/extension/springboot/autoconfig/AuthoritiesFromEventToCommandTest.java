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
import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandDispatcher;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.MessageHandlerInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.correlation.CorrelationDataProvider;
import org.axonframework.messaging.core.correlation.SimpleCorrelationDataProvider;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.queryhandling.QueryMessage;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * An administrator causes an event, and the handler of that event dispatches a command that requires
 * {@code ROLE_ADMIN}. The applications use the Spring Boot starter with its own JPA event and token store.
 */
class AuthoritiesFromEventToCommandTest {

    private static final String ACCEPTED = "accepted";
    private static final String REJECTED = "UnauthorizedMessageException";

    /** What the last run showed: event metadata, event handler thread, command metadata and command result. */
    private static final Map<String, Object> SEEN = new ConcurrentHashMap<>();

    private final ApplicationContextRunner app =
            new ApplicationContextRunner().withUserConfiguration(Application.class);

    @BeforeEach
    void loginAsAdmin() {
        SEEN.clear();
        SecurityContextHolder.getContext()
                             .setAuthentication(new TestingAuthenticationToken("alice", "pw", "ROLE_ADMIN"));
    }

    @AfterEach
    void logout(TestInfo test) {
        SecurityContextHolder.clearContext();
        System.out.println("PROBE " + test.getDisplayName() + " -> " + SEEN);
    }

    @Nested
    class StarterDefaults {

        @Test
        void commandFromStreamingEventHandlerIsRejectedAlthoughTheEventHasTheAuthorities() {
            app.run(context -> {
                // when
                publishDirectly(context);

                // then
                assertThat(commandResult()).isEqualTo(REJECTED);
                assertThat(eventMetadata()).containsEntry("authorities", "ROLE_ADMIN");
                assertThat(commandMetadata()).containsKeys("correlationId", "causationId")
                                             .doesNotContainKey("authorities");
            });
        }

        // A subscribing processor runs on the thread of the publisher, which still has the Authentication.
        @Test
        void commandFromSubscribingEventHandlerIsAccepted() {
            String processor = AuthoritiesFromEventToCommandTest.class.getPackageName();
            app.withPropertyValues("axon.eventhandling.processors[" + processor + "].mode=subscribing")
               .run(context -> {
                   // when
                   publishDirectly(context);

                   // then
                   assertThat(commandResult()).isEqualTo(ACCEPTED);
                   assertThat(SEEN.get("event handler thread")).isEqualTo(Thread.currentThread().getName());
               });
        }
    }

    @Nested
    class WithAuthoritiesAsCorrelationData {

        @Test
        void commandFromEventHandlerIsAccepted() {
            app.withUserConfiguration(AuthoritiesAsCorrelationData.class).run(context -> {
                // when
                publishDirectly(context);

                // then
                assertThat(commandResult()).isEqualTo(ACCEPTED);
                assertThat(commandMetadata()).containsEntry("authorities", "ROLE_ADMIN")
                                             .containsKeys("correlationId", "causationId");
            });
        }
    }

    @Nested
    class WithInterceptorsForCommandsAndQueriesOnly {

        private final ApplicationContextRunner noEvents =
                app.withUserConfiguration(AuthoritiesOnCommandsAndQueries.class);

        @Test
        void commandIsRejectedWhenTheEventIsPublishedDirectly() {
            noEvents.withUserConfiguration(AuthoritiesAsCorrelationData.class).run(context -> {
                // when
                publishDirectly(context);

                // then
                assertThat(commandResult()).isEqualTo(REJECTED);
                assertThat(eventMetadata()).doesNotContainKey("authorities");
            });
        }

        @Test
        void eventOfCommandHandlerGetsTheAuthoritiesOfTheCommand() {
            noEvents.withUserConfiguration(AuthoritiesAsCorrelationData.class).run(context -> {
                // when
                publishFromCommandHandler(context);

                // then
                assertThat(commandResult()).isEqualTo(ACCEPTED);
                assertThat(eventMetadata()).containsEntry("authorities", "ROLE_ADMIN");
            });
        }

        // Shows that the provider, and not the interceptor, puts the authorities on the event.
        @Test
        void eventOfCommandHandlerHasNoAuthoritiesWithoutTheProvider() {
            noEvents.run(context -> {
                // when
                publishFromCommandHandler(context);

                // then
                assertThat(commandResult()).isEqualTo(REJECTED);
                assertThat(eventMetadata()).doesNotContainKey("authorities");
            });
        }
    }

    private static void publishDirectly(AssertableApplicationContext context) {
        context.getBean(EventGateway.class).publish(List.of(new AccountOpened("1")))
               .orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static void publishFromCommandHandler(AssertableApplicationContext context) {
        context.getBean(CommandGateway.class).send(new OpenAccount("1")).getResultMessage()
               .orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static Object commandResult() {
        await().atMost(Duration.ofSeconds(10)).until(() -> SEEN.containsKey("command result"));
        return SEEN.get("command result");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> eventMetadata() {
        return (Map<String, String>) SEEN.get("event metadata");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> commandMetadata() {
        return (Map<String, String>) SEEN.get("command metadata");
    }

    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class Application {

        @Bean
        AccountCommandHandler accountCommandHandler() {
            return new AccountCommandHandler();
        }

        @Bean
        AccountEventHandler accountEventHandler() {
            return new AccountEventHandler();
        }

        // Only observes: a rejected command never reaches its handler.
        @Bean
        MessageHandlerInterceptor<CommandMessage> commandMetadataRecorder() {
            return new MessageHandlerInterceptor<>() {
                @Override
                public MessageStream<?> interceptOnHandle(CommandMessage message,
                                                          ProcessingContext context,
                                                          MessageHandlerInterceptorChain<CommandMessage> chain) {
                    if (message.type().name().contains("ActivateAccount")) {
                        SEEN.put("command metadata", Map.copyOf(message.metadata()));
                    }
                    return chain.proceed(message, context);
                }
            };
        }
    }

    static class AuthoritiesAsCorrelationData {

        @Bean
        CorrelationDataProvider authoritiesProvider() {
            return new SimpleCorrelationDataProvider("authorities");
        }
    }

    static class AuthoritiesOnCommandsAndQueries {

        @Bean
        MessageAuthorizationDispatchInterceptor<CommandMessage> commandAuthorities() {
            return new MessageAuthorizationDispatchInterceptor<>();
        }

        @Bean
        MessageAuthorizationDispatchInterceptor<QueryMessage> queryAuthorities() {
            return new MessageAuthorizationDispatchInterceptor<>();
        }
    }

    static class AccountCommandHandler {

        @CommandHandler
        void handle(OpenAccount command, EventAppender appender) {
            appender.append(new AccountOpened(command.id()));
        }

        @Secured("ROLE_ADMIN")
        @CommandHandler
        void handle(ActivateAccount command) {
        }
    }

    static class AccountEventHandler {

        @EventHandler
        void on(AccountOpened event, Metadata metadata, CommandDispatcher dispatcher) {
            SEEN.put("event metadata", Map.copyOf(metadata));
            SEEN.put("event handler thread", Thread.currentThread().getName());
            dispatcher.send(new ActivateAccount(event.id())).getResultMessage().whenComplete(
                    (result, error) -> SEEN.put("command result", error == null ? ACCEPTED : rootName(error))
            );
        }

        private static String rootName(Throwable error) {
            return error.getCause() == null ? error.getClass().getSimpleName() : rootName(error.getCause());
        }
    }

    record OpenAccount(String id) {

    }

    record ActivateAccount(String id) {

    }

    record AccountOpened(String id) {

    }
}
