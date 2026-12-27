package org.axonframework.extension.springboot;

import org.axonframework.extension.spring.authorization.MessageAuthorizationDispatchInterceptor;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.assertj.core.api.Assertions.assertThat;

class IndependentSecurityDesignTest {
    @org.springframework.boot.autoconfigure.EnableAutoConfiguration
    @org.springframework.context.annotation.Configuration
    static class App {
        @Bean org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore tokenStore() {
            return new org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore();
        }
    }
    interface ParentHandler {
        @Secured("ROLE_PARENT")
        String handle(String command);
    }
    static class OverrideHandler implements ParentHandler {
        @Override
        @CommandHandler
        @Secured("ROLE_CHILD")
        public String handle(String command) { return "handled"; }
    }
    static class OverrideContext {
        @Bean OverrideHandler overrideHandler() { return new OverrideHandler(); }
    }
    @Test
    void explicitMethodOverrideResolvesInheritedAuthority() {
        System.out.println("PROBE codeSource=" + MessageAuthorizationDispatchInterceptor.class.getProtectionDomain().getCodeSource().getLocation());
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice", "secret", "ROLE_CHILD"));
        try {
            new ApplicationContextRunner()
                    .withUserConfiguration(App.class, OverrideContext.class)
                    .withPropertyValues("axon.eventstorage.jpa.polling-interval=0")
                    .run(context -> {
                        System.out.println("PROBE overrideStartup=" + context.getStartupFailure());
                        for (Throwable cause = context.getStartupFailure(); cause != null; cause = cause.getCause()) {
                            System.out.println("PROBE startupCause=" + cause);
                        }
                        assertThat(context.getStartupFailure()).isNull();
                        Object result = context.getBean(CommandGateway.class).sendAndWait("input", String.class,
                                org.axonframework.messaging.core.Metadata.with("authorities", "ROLE_CHILD"), null);
                        assertThat(result).isEqualTo("handled");
                    });
        } finally { SecurityContextHolder.clearContext(); }
    }

    static class MetadataHandler {
        @CommandHandler
        public String handle(Integer command, org.axonframework.messaging.commandhandling.CommandMessage message) {
            return message.metadata().getOrDefault("username", "MISSING");
        }
    }
    static class LegacyContext {
        @Bean MetadataHandler metadataHandler() { return new MetadataHandler(); }
        @Bean MessageAuthorizationDispatchInterceptor<org.axonframework.messaging.core.Message> legacyInterceptor() {
            return new MessageAuthorizationDispatchInterceptor<>(
                    org.axonframework.conversion.PassThroughConverter.INSTANCE);
        }
    }
    @Test
    void unchangedLegacyBeanPreservesUsername() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice", "secret", "ROLE_CHILD"));
        try {
            new ApplicationContextRunner().withUserConfiguration(App.class, LegacyContext.class)
                    .withPropertyValues("axon.eventstorage.jpa.polling-interval=0")
                    .run(context -> {
                        assertThat(context.getStartupFailure()).isNull();
                        Object result = context.getBean(CommandGateway.class).sendAndWait(42);
                        System.out.println("PROBE legacyUsername=" + result);
                        assertThat(result).isEqualTo("alice");
                    });
        } finally { SecurityContextHolder.clearContext(); }
    }
}
