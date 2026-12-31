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

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.extension.spring.config.EventProcessorSettings;
import org.axonframework.extension.spring.config.EventProcessorSettings.PooledEventProcessorSettings.InitialToken;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorModule;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating how the global defaults under {@code axon.eventhandling.defaults} are merged into the
 * {@link EventProcessorProperties.ProcessorSettings} of individual processors.
 *
 * @author Steven van Beelen
 */
class EventProcessorDefaultsTest {

    private static final String DEFAULTS = "axon.eventhandling.defaults.";
    private static final String PROCESSOR = "axon.eventhandling.processors[foo].";

    @Nested
    class PooledDefaults {

        @Test
        void processorWithoutOwnPropertiesStartsFromThePooledDefaults() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.batch-size", "10",
                                                      DEFAULTS + "pooled.thread-count", "6",
                                                      PROCESSOR + "initial-segment-count", "2");

            // when
            var settings = pooled(EventProcessorProperties.getProcessors(environment).get("foo"));

            // then
            assertThat(settings.batchSize()).isEqualTo(10);
            assertThat(settings.threadCount()).isEqualTo(6);
            assertThat(settings.initialSegmentCount()).isEqualTo(2);
        }

        @Test
        void explicitlySetValueOverridesTheDefaultEvenWhenEqualToThePropertyDefault() {
            // given - the processor explicitly sets the built-in default of 1, against a global default of 10
            Environment environment = environmentWith(DEFAULTS + "pooled.batch-size", "10",
                                                      PROCESSOR + "batch-size", "1");

            // when
            var settings = pooled(EventProcessorProperties.getProcessors(environment).get("foo"));

            // then
            assertThat(settings.batchSize()).isEqualTo(1);
        }

        @Test
        void defaultsOfOneProcessorDoNotLeakIntoAnother() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.batch-size", "10",
                                                      PROCESSOR + "batch-size", "3",
                                                      "axon.eventhandling.processors[bar].thread-count", "2");

            // when
            var processors = EventProcessorProperties.getProcessors(environment);

            // then
            assertThat(pooled(processors.get("foo")).batchSize()).isEqualTo(3);
            assertThat(pooled(processors.get("bar")).batchSize()).isEqualTo(10);
        }

        @Test
        void bindsProcessorsConfiguredWithDottedPropertiesForNamesWithDashOrUppercase() {
            // given
            Environment environment = environmentWith(
                    DEFAULTS + "pooled.thread-count", "6",
                    "axon.eventhandling.processors.my-processor.mode", "pooled",
                    "axon.eventhandling.processors.my-processor.batch-size", "100",
                    "axon.eventhandling.processors.my-processor.initial-token", "latest",
                    "axon.eventhandling.processors.myProcessor.batch-size", "50",
                    "axon.eventhandling.processors[bracket-processor].batch-size", "25"
            );

            // when
            var processors = EventProcessorProperties.getProcessors(environment);

            // then
            assertThat(pooled(processors.get("my-processor")).batchSize()).isEqualTo(100);
            assertThat(pooled(processors.get("my-processor")).initialToken())
                    .isEqualTo(InitialToken.Named.LATEST);
            assertThat(pooled(processors.get("my-processor")).threadCount()).isEqualTo(6);
            assertThat(pooled(processors.get("myProcessor")).batchSize()).isEqualTo(50);
            assertThat(pooled(processors.get("bracket-processor")).batchSize()).isEqualTo(25);
        }

        @Test
        void processorsWithoutSettingsFallBackToThePooledDefaults() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.batch-size", "10");

            // when
            var settings = EventProcessorProperties.getDefaultProcessor(environment,
                                                                              EventProcessorProperties.Mode.POOLED);

            // then
            assertThat(settings.getMode()).isEqualTo(EventProcessorProperties.Mode.POOLED);
            assertThat(settings.batchSize()).isEqualTo(10);
        }

        @Test
        void noDefaultsKeepsTheBuiltInValues() {
            // given
            Environment environment = environmentWith(PROCESSOR + "mode", "pooled");

            // when
            var settings = pooled(EventProcessorProperties.getProcessors(environment).get("foo"));

            // then
            var builtIn = new EventProcessorProperties.ProcessorSettings();
            assertThat(settings.batchSize()).isEqualTo(builtIn.batchSize());
            assertThat(settings.threadCount()).isEqualTo(builtIn.threadCount());
            assertThat(settings.initialToken()).isEqualTo(InitialToken.Named.DEFAULT);
        }
    }

    @Nested
    class SubscribingDefaults {

        @Test
        void subscribingProcessorStartsFromTheSubscribingDefaultsOnly() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.batch-size", "10",
                                                      DEFAULTS + "subscribing.source", "my-source",
                                                      PROCESSOR + "mode", "subscribing");

            // when
            var settings = EventProcessorProperties.getProcessors(environment).get("foo");

            // then
            assertThat(settings.processorMode()).isEqualTo(EventProcessorSettings.ProcessorMode.SUBSCRIBING);
            assertThat(settings.source()).isEqualTo("my-source");
            assertThat(((EventProcessorProperties.ProcessorSettings) settings).batchSize())
                    .isEqualTo(new EventProcessorProperties.ProcessorSettings().batchSize());
        }

        @Test
        void processorStartsFromTheDefaultsOfTheGivenMode() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.source", "pool-source",
                                                      DEFAULTS + "subscribing.source", "my-source",
                                                      PROCESSOR + "batch-size", "10");

            // when
            var settings = EventProcessorProperties.getProcessor(
                    environment, "foo", EventProcessorProperties.Mode.SUBSCRIBING
            );

            // then
            assertThat(settings.source()).isEqualTo("my-source");
        }

        @Test
        void ownPropertiesStillApplyOverTheDefaultsOfTheGivenMode() {
            // given
            Environment environment = environmentWith(DEFAULTS + "subscribing.source", "my-source",
                                                      PROCESSOR + "source", "own-source");

            // when
            var settings = EventProcessorProperties.getProcessor(
                    environment, "foo", EventProcessorProperties.Mode.SUBSCRIBING
            );

            // then
            assertThat(settings.source()).isEqualTo("own-source");
        }

        @Test
        void aModeInTheDefaultsDoesNotChangeTheModeOfAProcessor() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.mode", "subscribing",
                                                      PROCESSOR + "batch-size", "2");

            // when
            var settings = EventProcessorProperties.getProcessors(environment).get("foo");

            // then
            assertThat(settings.processorMode()).isEqualTo(EventProcessorSettings.ProcessorMode.POOLED);
        }

        @Test
        void appliesTheGlobalSubscribingCustomizationBeanExactlyOncePerProcessor() {
            // given - a subscribing processor and a global customization bean
            new ApplicationContextRunner()
                    .withUserConfiguration(TestContext.class, GlobalSubscribingCustomizationContext.class)
                    .withPropertyValues("axon.eventhandling.processors[..default].mode=subscribing")
                    // when / then
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        context.getBean(AxonConfiguration.class);
                        assertThat(context.getBean(AtomicInteger.class)).hasValue(1);
                    });
        }
    }

    @Nested
    class DefaultsOfTheEffectiveProcessorMode {

        @Test
        void subscribingProcessorFromADefinitionStartsFromTheSubscribingDefaults() {
            // given - the pooled default source does not exist, the subscribing default source is the event bus
            new ApplicationContextRunner()
                    .withUserConfiguration(TestContext.class, SubscribingDefinitionContext.class)
                    .withPropertyValues(DEFAULTS + "pooled.source=nonExistingPooledSource")
                    // when / then
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        context.getBean(AxonConfiguration.class);
                    });
        }

        @Test
        void subscribingProcessorFromADefinitionDoesNotStartFromThePooledDefaults() {
            // given - only the subscribing default source does not exist
            new ApplicationContextRunner()
                    .withUserConfiguration(TestContext.class, SubscribingDefinitionContext.class)
                    .withPropertyValues(DEFAULTS + "subscribing.source=nonExistingSubscribingSource")
                    // when / then
                    .run(context -> assertThat(context)
                            .hasFailed()
                            .getFailure()
                            .hasStackTraceContaining("nonExistingSubscribingSource"));
        }
    }

    @Nested
    class GlobalPooledCustomization {

        @Test
        void appliesTheGlobalPooledCustomizationBeanExactlyOncePerProcessor() {
            // given - a pooled processor (the default mode) and a global customization bean
            new ApplicationContextRunner()
                    .withUserConfiguration(TestContext.class, GlobalPooledCustomizationContext.class)
                    // when / then
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        context.getBean(AxonConfiguration.class);
                        assertThat(context.getBean(AtomicInteger.class)).hasValue(1);
                    });
        }
    }

    @Nested
    class InitialTokenProperties {

        @Test
        void bindsAnInstantAsTheInitialToken() {
            // given
            Environment environment = environmentWith(PROCESSOR + "initial-token", "2026-01-01T00:00:00Z");

            // when
            var settings = pooled(EventProcessorProperties.getProcessors(environment).get("foo"));

            // then
            assertThat(settings.initialToken())
                    .isEqualTo(new InitialToken.AtTimestamp(
                            Instant.parse("2026-01-01T00:00:00Z")
                    ));
        }

        @Test
        void bindsTheNamedPositionsIgnoringCase() {
            // given
            Environment environment = environmentWith(PROCESSOR + "initial-token", "FIRST");

            // when
            var settings = pooled(EventProcessorProperties.getProcessors(environment).get("foo"));

            // then
            assertThat(settings.initialToken()).isEqualTo(InitialToken.Named.FIRST);
        }

        @Test
        void processorCanResetAGlobalInitialTokenToTheDefault() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.initial-token", "latest",
                                                      PROCESSOR + "initial-token", "default");

            // when
            var settings = pooled(EventProcessorProperties.getProcessors(environment).get("foo"));

            // then
            assertThat(settings.initialToken()).isEqualTo(InitialToken.Named.DEFAULT);
        }

        @Test
        void initialTokenCanBeSetAsAGlobalDefault() {
            // given
            Environment environment = environmentWith(DEFAULTS + "pooled.initial-token", "latest",
                                                      PROCESSOR + "batch-size", "2");

            // when
            var settings = pooled(EventProcessorProperties.getProcessors(environment).get("foo"));

            // then
            assertThat(settings.initialToken()).isEqualTo(InitialToken.Named.LATEST);
        }

        @Test
        void failsToStartAnApplicationWithAnInvalidInitialToken() {
            // given / when / then
            new ApplicationContextRunner()
                    .withUserConfiguration(TestContext.class)
                    .withPropertyValues(PROCESSOR + "initial-token=yesterday")
                    .run(context -> assertThat(context)
                            .getFailure()
                            .hasStackTraceContaining("initial-token")
                            .hasStackTraceContaining("yesterday"));
        }

        @Test
        void startsAnApplicationWithTheHeadAsInitialToken() {
            // given / when / then
            new ApplicationContextRunner()
                    .withUserConfiguration(TestContext.class)
                    .withPropertyValues(DEFAULTS + "pooled.initial-token=latest")
                    .run(context -> assertThat(context).hasNotFailed());
        }
    }

    private static EventProcessorSettings.PooledEventProcessorSettings pooled(EventProcessorSettings settings) {
        assertThat(settings).isInstanceOf(EventProcessorSettings.PooledEventProcessorSettings.class);
        return (EventProcessorSettings.PooledEventProcessorSettings) settings;
    }

    private static Environment environmentWith(String... keysAndValues) {
        MockEnvironment environment = new MockEnvironment();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            environment.setProperty(keysAndValues[i], keysAndValues[i + 1]);
        }
        return environment;
    }

    @Configuration
    @EnableAutoConfiguration
    static class TestContext {

        @Bean
        public TokenStore tokenStore() {
            return new InMemoryTokenStore();
        }

        @Component
        public static class EventHandlingComponent {

            @SuppressWarnings("unused")
            @EventHandler
            public void on(String event) {
                // a handler is required for a processor to be constructed at all
            }
        }
    }

    @Configuration
    static class SubscribingDefinitionContext {

        @Bean
        public EventProcessorDefinition subscribingDefinition() {
            return EventProcessorDefinition.subscribing("subscribing-definition")
                                           .assigningHandlers(handler -> true)
                                           .notCustomized();
        }
    }

    @Configuration
    static class GlobalPooledCustomizationContext {

        @Bean
        public AtomicInteger customizationInvocations() {
            return new AtomicInteger();
        }

        @Bean
        public PooledStreamingEventProcessorModule.Customization globalCustomization(AtomicInteger invocations) {
            return (configuration, processorConfiguration) -> {
                invocations.incrementAndGet();
                return processorConfiguration;
            };
        }
    }

    @Configuration
    static class GlobalSubscribingCustomizationContext {

        @Bean
        public AtomicInteger customizationInvocations() {
            return new AtomicInteger();
        }

        @Bean
        public SubscribingEventProcessorModule.Customization globalCustomization(AtomicInteger invocations) {
            return (configuration, processorConfiguration) -> {
                invocations.incrementAndGet();
                return processorConfiguration;
            };
        }
    }
}
