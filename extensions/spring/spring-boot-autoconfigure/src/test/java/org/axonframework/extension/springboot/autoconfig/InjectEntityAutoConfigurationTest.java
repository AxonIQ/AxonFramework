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

import org.axonframework.common.configuration.ComponentRegistry;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.common.configuration.Module;
import org.axonframework.eventsourcing.annotation.EventSourcedEntity;
import org.axonframework.eventsourcing.annotation.reflection.EntityCreator;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.modelling.annotation.DefaultState;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.axonframework.modelling.repository.EntityNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Validates which sources set the application-wide {@link DefaultState} in a Spring Boot application, through the
 * outcome of a command whose {@link InjectEntity} parameter has no events.
 *
 * @author Mateusz Nowak
 */
class InjectEntityAutoConfigurationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String PROPERTY = "axon.inject-entity.default-state=";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(TestContext.class)
                                          .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");

    @Test
    void withoutThePropertyAMissingEntityFailsTheCommand() {
        runner.run(InjectEntityAutoConfigurationTest::assertEntityNotFound);
    }

    @Test
    void enabledPropertyInjectsTheDefaultState() {
        runner.withPropertyValues(PROPERTY + "enabled")
              .run(InjectEntityAutoConfigurationTest::assertDefaultStateInjected);
    }

    @Test
    void disabledPropertyFailsTheCommand() {
        runner.withPropertyValues(PROPERTY + "disabled")
              .run(InjectEntityAutoConfigurationTest::assertEntityNotFound);
    }

    @Test
    void beanWinsOverTheProperty() {
        runner.withPropertyValues(PROPERTY + "disabled")
              .withBean(DefaultState.class, () -> DefaultState.ENABLED)
              .run(InjectEntityAutoConfigurationTest::assertDefaultStateInjected);
        runner.withPropertyValues(PROPERTY + "enabled")
              .withBean(DefaultState.class, () -> DefaultState.DISABLED)
              .run(InjectEntityAutoConfigurationTest::assertEntityNotFound);
    }

    @Test
    void componentRegisteredByAConfigurationEnhancerWinsOverTheProperty() {
        runner.withPropertyValues(PROPERTY + "disabled")
              .withBean(ConfigurationEnhancer.class, () -> new DefaultStateEnhancer(1))
              .run(InjectEntityAutoConfigurationTest::assertDefaultStateInjected);
    }

    @Test
    void componentRegisteredByAnEnhancerRunningLastWinsOverTheProperty() {
        // Enhancers with the same order run in an undefined order, so the property must not depend on running last.
        runner.withPropertyValues(PROPERTY + "disabled")
              .withBean("userEnhancer", ConfigurationEnhancer.class, () -> new DefaultStateEnhancer(Integer.MAX_VALUE))
              .run(InjectEntityAutoConfigurationTest::assertDefaultStateInjected);
    }

    @Test
    void componentRegisteredByAnEnhancerRunningLastIsUsedWithoutTheProperty() {
        runner.withBean("userEnhancer", ConfigurationEnhancer.class, () -> new DefaultStateEnhancer(Integer.MAX_VALUE))
              .run(InjectEntityAutoConfigurationTest::assertDefaultStateInjected);
    }

    @Test
    void propertyWinsOverAnEnhancerRegisteringOnlyIfNotPresent() {
        ConfigurationEnhancer onlyIfNotPresent =
                registry -> registry.registerIfNotPresent(DefaultState.class, c -> DefaultState.ENABLED);
        runner.withBean(ConfigurationEnhancer.class, () -> onlyIfNotPresent)
              .run(InjectEntityAutoConfigurationTest::assertDefaultStateInjected);
        runner.withPropertyValues(PROPERTY + "disabled")
              .withBean(ConfigurationEnhancer.class, () -> onlyIfNotPresent)
              .run(InjectEntityAutoConfigurationTest::assertEntityNotFound);
    }

    @Test
    void inheritPropertyFailsTheStartup() {
        runner.withPropertyValues(PROPERTY + "inherit")
              .run(context -> assertThat(context).getFailure()
                                                 .hasStackTraceContaining("must be ENABLED or DISABLED"));
    }

    private static CompletableFuture<String> build(AssertableApplicationContext context) {
        return context.getBean(CommandGateway.class).send(new BuildDwelling("dwelling-1"), String.class);
    }

    private static void assertDefaultStateInjected(AssertableApplicationContext context) {
        assertThat(build(context)).succeedsWithin(TIMEOUT).isEqualTo("default state");
    }

    private static void assertEntityNotFound(AssertableApplicationContext context) {
        assertThat(build(context)).failsWithin(TIMEOUT)
                                  .withThrowableOfType(ExecutionException.class)
                                  .withRootCauseInstanceOf(EntityNotFoundException.class);
    }

    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class TestContext {

        @Bean
        Module dwellingModule() {
            return EventSourcedEntityModule.autodetected(String.class, Dwelling.class);
        }

        @Bean
        BuildDwellingHandler buildDwellingHandler() {
            return new BuildDwellingHandler();
        }
    }

    private record DefaultStateEnhancer(int order) implements ConfigurationEnhancer {

        @Override
        public void enhance(ComponentRegistry registry) {
            registry.registerComponent(DefaultState.class, c -> DefaultState.ENABLED);
        }
    }

    record BuildDwelling(@TargetEntityId String dwellingId) {

    }

    @EventSourcedEntity(tagKey = "defaultStateDwelling")
    static class Dwelling {

        @EntityCreator
        Dwelling() {
        }
    }

    static class BuildDwellingHandler {

        @CommandHandler
        String handle(BuildDwelling command, @InjectEntity Dwelling dwelling) {
            return "default state";
        }
    }
}
