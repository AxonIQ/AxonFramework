package org.axonframework.extension.springboot.autoconfig;

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.inmemory.InMemoryEventStorageEngine;
import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageDispatchInterceptor;
import org.axonframework.messaging.core.MessageDispatchInterceptorChain;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.annotation.MetadataValue;
import org.axonframework.messaging.core.interception.annotation.MessageHandlerInterceptor;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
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
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * An application that uses {@code @Secured} on main, started without a change on this branch. Every test passes on main.
 */
class SecuredUpgradeWithoutChangesTest {

    static final List<String> LOG = new CopyOnWriteArrayList<>();
    static final List<Metadata> EVENTS = new CopyOnWriteArrayList<>();

    private final ApplicationContextRunner app = new ApplicationContextRunner()
            .withUserConfiguration(Base.class)
            .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");

    @BeforeEach
    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        LOG.clear();
        EVENTS.clear();
    }

    @Nested
    class WhenPayloadAndMethodAreBothSecured {

        @Test
        void methodThatNeedsAdminStillRejectsUser() {
            app.withUserConfiguration(Interceptor.class, Close.class).run(c -> {
                // given
                login("ROLE_USER");
                // when / then
                assertThat(send(c, new CloseAccount("1"))).startsWith("REJECTED UnauthorizedMessageException");
            });
        }
    }

    @Nested
    class WhenAnElementDeclaresItsOwnAnnotationNextToAnInheritedOne {

        @Test
        void handlerMethodOverSecuredInterfaceMethodStarts() {
            app.withUserConfiguration(Interceptor.class, OwnMethod.class).run(c -> assertThat(c).hasNotFailed());
        }

        @Test
        void handlerClassOverSecuredInterfaceStarts() {
            app.withUserConfiguration(Interceptor.class, OwnClass.class).run(c -> assertThat(c).hasNotFailed());
        }

        @Test
        void handlerClassOverSecuredSuperClassStarts() {
            app.withUserConfiguration(Interceptor.class, OwnSubclass.class).run(c -> assertThat(c).hasNotFailed());
        }

        @Test
        void payloadOverSecuredInterfaceStarts() {
            app.withUserConfiguration(Interceptor.class, OwnPayload.class).run(c -> assertThat(c).hasNotFailed());
        }
    }

    @Nested
    class WhenTheClassIsSecured {

        @Test
        void projectionHandlesEventPublishedWithoutAuthentication() {
            app.withUserConfiguration(Interceptor.class, ProjectionConfig.class).run(c -> {
                // when
                publish(c, "1");
                // then
                await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> assertThat(LOG).containsExactly("1"));
            });
        }

        @Test
        void projectionCanBeReset() {
            app.withUserConfiguration(Interceptor.class, ProjectionConfig.class).run(c -> {
                // given
                StreamingEventProcessor processor = processors(c).getFirst();
                processor.shutdown().orTimeout(5, TimeUnit.SECONDS).join();
                // when
                processor.resetTokens().orTimeout(5, TimeUnit.SECONDS).join();
                // then
                assertThat(LOG).containsExactly("reset");
            });
        }

        @Test
        void annotatedInterceptorDoesNotBlockHandlerWithItsOwnRole() {
            app.withUserConfiguration(Interceptor.class, Intercepting.class).run(c -> {
                // given
                login("ROLE_ADMIN");
                // when / then
                assertThat(send(c, new Freeze("1"))).isEqualTo("HANDLED");
            });
        }
    }

    @Nested
    class WhenTheStarterAddsTheAuthorities {

        @Test
        void authoritiesSetByTheApplicationsOwnInterceptorAreKept() {
            app.withUserConfiguration(OwnWriter.class, PlainHandlers.class).run(c -> {
                // given
                login("SCOPE_openid");
                // when / then
                assertThat(send(c, new Freeze("1"))).isEqualTo("HANDLED");
            });
        }

        @Test
        void applicationWithoutSecurityBeanStoresNoAuthoritiesInEvents() {
            app.withUserConfiguration(PlainHandlers.class).run(c -> {
                // given
                login("ROLE_USER", "GROUP_hr-investigations");
                // when
                publish(c, "1");
                // then
                await().atMost(10, TimeUnit.SECONDS).until(() -> !EVENTS.isEmpty());
                assertThat(EVENTS.getFirst()).doesNotContainKey("authorities");
            });
        }
    }

    static void login(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("alice", "pw", roles));
    }

    static void publish(AssertableApplicationContext c, String id) {
        c.getBean(EventGateway.class).publish(List.of(new AccountOpened(id))).orTimeout(5, TimeUnit.SECONDS).join();
    }

    static String send(AssertableApplicationContext c, Object command) {
        try {
            c.getBean(CommandGateway.class).send(command).getResultMessage().orTimeout(5, TimeUnit.SECONDS).join();
            return "HANDLED";
        } catch (Exception e) {
            Throwable root = e;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            return "REJECTED " + root.getClass().getSimpleName() + ": " + root.getMessage();
        }
    }

    static List<StreamingEventProcessor> processors(AssertableApplicationContext c) {
        return c.getBean(AxonConfiguration.class).getModuleConfigurations().stream()
                .flatMap(m -> m.getComponents(StreamingEventProcessor.class).values().stream()).distinct().toList();
    }

    // ---- configuration

    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class Base {

        @Bean
        TokenStore tokenStore() {
            return new InMemoryTokenStore();
        }

        @Bean
        EventStorageEngine eventStorageEngine() {
            return new InMemoryEventStorageEngine();
        }
    }

    static class Interceptor {

        @SuppressWarnings("removal")
        @Bean
        MessageAuthorizationDispatchInterceptor<Message> authorizationDispatchInterceptor() {
            return new MessageAuthorizationDispatchInterceptor<>(new JacksonConverter());
        }
    }

    static class OwnWriter {

        @Bean
        MessageDispatchInterceptor<Message> permissionsInterceptor() {
            return new MessageDispatchInterceptor<>() {
                @Override
                public MessageStream<?> interceptOnDispatch(Message message, @Nullable ProcessingContext context,
                                                            MessageDispatchInterceptorChain<Message> chain) {
                    return chain.proceed(message.andMetadata(Map.of("authorities", "ROLE_ADMIN")), context);
                }
            };
        }
    }

    static class Close {

        @Bean
        CloseHandler closeHandler() {
            return new CloseHandler();
        }
    }

    static class CloseHandler {

        @Secured("ROLE_ADMIN")
        @CommandHandler
        void handle(CloseAccount command) {
        }
    }

    static class ProjectionConfig {

        @Bean
        AccountProjection accountProjection() {
            return new AccountProjection();
        }
    }

    @Secured("ROLE_USER")
    static class AccountProjection {

        private int accounts;

        @EventHandler
        void on(AccountOpened event) {
            accounts++;
            LOG.add(event.accountId());
        }

        @QueryHandler
        Integer handle(CountAccounts query) {
            return accounts;
        }

        @ResetHandler
        void reset() {
            accounts = 0;
            LOG.add("reset");
        }
    }

    static class Intercepting {

        @Bean
        InterceptingHandler interceptingHandler() {
            return new InterceptingHandler();
        }
    }

    @Secured("ROLE_USER")
    static class InterceptingHandler {

        @MessageHandlerInterceptor
        void log(Message message) {
            LOG.add("intercepted");
        }

        @Secured("ROLE_ADMIN")
        @CommandHandler
        void handle(Freeze command) {
            LOG.add("handled");
        }
    }

    interface SecuredContract {

        @Secured("ROLE_USER")
        void handle(Freeze command);
    }

    static class OwnMethod {

        @Bean
        OwnMethodHandler handler() {
            return new OwnMethodHandler();
        }
    }

    static class OwnMethodHandler implements SecuredContract {

        @Override
        @Secured("ROLE_ADMIN")
        @CommandHandler
        public void handle(Freeze command) {
        }
    }

    @Secured("ROLE_USER")
    interface SecuredType {

    }

    static class OwnClass {

        @Bean
        OwnClassHandler handler() {
            return new OwnClassHandler();
        }
    }

    @Secured("ROLE_ADMIN")
    static class OwnClassHandler implements SecuredType {

        @CommandHandler
        public void handle(Freeze command) {
        }
    }

    @Secured("ROLE_USER")
    static class SecuredBase {

    }

    static class OwnSubclass {

        @Bean
        OwnSubclassHandler handler() {
            return new OwnSubclassHandler();
        }
    }

    @Secured("ROLE_ADMIN")
    static class OwnSubclassHandler extends SecuredBase {

        @CommandHandler
        public void handle(Freeze command) {
        }
    }

    static class OwnPayload {

        @Bean
        RenameHandler handler() {
            return new RenameHandler();
        }
    }

    static class RenameHandler {

        @CommandHandler
        public void handle(Rename command) {
        }
    }

    static class PlainHandlers {

        @Bean
        FreezeHandler freezeHandler() {
            return new FreezeHandler();
        }

        @Bean
        Recorder recorder() {
            return new Recorder();
        }
    }

    static class FreezeHandler {

        @Secured("ROLE_ADMIN")
        @CommandHandler
        void handle(Freeze command) {
        }
    }

    static class Recorder {

        @EventHandler
        void on(AccountOpened event, Metadata metadata) {
            EVENTS.add(metadata);
        }
    }

    static class UsernameHandlers {

        @Bean
        UsernameHandler usernameHandler() {
            return new UsernameHandler();
        }
    }

    static class UsernameHandler {

        @CommandHandler
        void handle(Relabel command, @MetadataValue(value = "username", required = true) String username) {
        }
    }

    @Secured("ROLE_USER")
    record CloseAccount(String accountId) {

    }

    record Freeze(String accountId) {

    }

    @Secured("ROLE_USER")
    sealed interface AccountCommand {

    }

    @Secured("ROLE_ADMIN")
    record Rename(String accountId) implements AccountCommand {

    }

    record Relabel(String accountId) {

    }

    record AccountOpened(String accountId) {

    }

    record CountAccounts() {

    }
}
