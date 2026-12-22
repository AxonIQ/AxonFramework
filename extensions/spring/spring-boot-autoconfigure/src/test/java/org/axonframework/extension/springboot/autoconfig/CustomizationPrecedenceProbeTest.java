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

import org.axonframework.common.Registration;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.common.configuration.DecoratorDefinition;
import org.axonframework.common.infra.MockComponentDescriptor;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.extension.spring.config.EventProcessorSettings;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.SubscribableEventSource;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorModule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.annotation.Order;
import org.springframework.jmx.support.RegistrationPolicy;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probes the order in which properties, Customization beans and
 * {@link EventProcessorDefinition EventProcessorDefinitions} apply in a Spring Boot application. Except for {@link CustomizationFromAnEnhancer} and the {@code initial-token}
 * property, every assertion states what Axon Framework 5.4.3 does, so a failure marks a behavior change for an
 * application that upgrades. Uses only API that 5.4.3 has, to run unchanged against it.
 *
 * @author Mateusz Nowak
 */
class CustomizationPrecedenceProbeTest {

    private static final String PROCESSOR = "probe";
    private static final String PREFIX = "axon.eventhandling.processors." + PROCESSOR;

    private ApplicationContextRunner testContext;

    @BeforeEach
    void setUp() {
        testContext = new ApplicationContextRunner()
                .withUserConfiguration(DefaultContext.class)
                .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");
    }

    @Nested
    class PooledBeanAndDefinition {

        @Test
        void batchSizeOfTheBeanWinsOverTheDefinition() {
            testContext.withUserConfiguration(PooledBeanContext.class, PooledDefinitionContext.class)
                       .run(context -> assertThat(pooled(context).batchSize()).isEqualTo(7));
        }

        @Test
        void tokenStoreOfTheBeanWinsOverTheDefinition() {
            testContext.withUserConfiguration(PooledBeanContext.class, PooledDefinitionContext.class)
                       .run(context -> assertThat(pooled(context).tokenStore())
                               .isSameAs(PooledBeanContext.STORE));
        }
    }

    @Nested
    class PooledBeanAndProperty {

        @Test
        void tokenStoreOfTheBeanWinsOverTheTokenStoreProperty() {
            testContext.withUserConfiguration(PooledBeanContext.class)
                       .withPropertyValues(PREFIX + ".token-store=tokenStore")
                       .run(context -> assertThat(pooled(context).tokenStore())
                               .isSameAs(PooledBeanContext.STORE));
        }
    }

    @Nested
    class PooledWithoutAnyConfiguration {

        @Test
        void keepsTheDefaults() {
            testContext.run(context -> {
                var configuration = pooled(context);
                assertThat(List.of(configuration.batchSize(),
                                   configuration.initialSegmentCount(),
                                   configuration.tokenClaimInterval(),
                                   configuration.claimExtensionThreshold(),
                                   ((ScheduledThreadPoolExecutor) configuration.workerExecutor()).getCorePoolSize()))
                        .containsExactly(1, 16, 5000L, 5000L, 4);
            });
        }
    }

    @Nested
    class SubscribingBeans {

        @Test
        void sourcePropertyWinsOverTheSourceOfTheBean() {
            testContext.withUserConfiguration(SubscribingSourcesContext.class)
                       .withPropertyValues(PREFIX + ".mode=subscribing", PREFIX + ".source=propertySource")
                       .run(context -> assertThat(subscribing(context).eventSource())
                               .isSameAs(context.getBean("propertySource")));
        }

        @Test
        void onlyThePrimaryBeanApplies() {
            testContext.withUserConfiguration(TwoSubscribingInterceptorsContext.class)
                       .withPropertyValues(PREFIX + ".mode=subscribing")
                       .run(context -> {
                           publishAndAwait(context);
                           assertThat(context.getBean("calls", AtomicInteger.class)).hasValue(1);
                       });
        }
    }

    /**
     * Customizations that reach the processor through a {@link ConfigurationEnhancer} instead of a Spring bean.
     */
    @Nested
    class CustomizationFromAnEnhancer {

        @Test
        void registeredComponentApplies() {
            testContext.withUserConfiguration(RegisteringEnhancerContext.class)
                       .run(context -> assertThat(pooled(context).batchSize()).isEqualTo(9));
        }

        @Test
        void decoratorAppliesWithoutAnyCustomizationBean() {
            testContext.withUserConfiguration(DecoratingEnhancerContext.class)
                       .run(context -> assertThat(pooled(context).batchSize()).isEqualTo(9));
        }

        @Test
        void customizationBeanWinsOverTheDecorator() {
            testContext.withUserConfiguration(DecoratingEnhancerContext.class, PooledBeanContext.class)
                       .run(context -> assertThat(pooled(context).batchSize()).isEqualTo(7));
        }
    }

    /**
     * Two definitions share the processor name, with different modes and disjoint selectors.
     */
    @Nested
    class TwoDefinitionsWithTheSameName {

        @Test
        void startsAsTheFirstDefinition() {
            testContext.withUserConfiguration(DuplicateDefinitionContext.class)
                       .withPropertyValues(PREFIX + ".batch-size=10")
                       .run(context -> {
                           assertThat(context).hasNotFailed();
                           assertThat(subscribing(context).eventSource()).isNotNull();
                       });
        }

        @Test
        void startsAsTheFirstDefinitionWithAPooledDefaultSource() {
            testContext.withUserConfiguration(DuplicateDefinitionContext.class)
                       .withPropertyValues(PREFIX + ".batch-size=10",
                                           "axon.eventhandling.defaults.pooled.source=onlyForPooled")
                       .run(context -> {
                           assertThat(context).hasNotFailed();
                           assertThat(subscribing(context).eventSource()).isNotNull();
                       });
        }
    }

    /**
     * The dotted form comes from a property source with a higher precedence than the indexed form.
     */
    @Nested
    class DottedAndIndexedNames {

        @Test
        void higherPropertySourceWins() {
            testContext.withInitializer(context -> {
                           var sources = context.getEnvironment().getPropertySources();
                           sources.addFirst(new MapPropertySource("high", Map.of(PREFIX + ".batch-size", "100")));
                           sources.addLast(new MapPropertySource(
                                   "low", Map.of("axon.eventhandling.processors[" + PROCESSOR + "].batch-size", "25")
                           ));
                       })
                       .run(context -> assertThat(pooled(context).batchSize()).isEqualTo(100));
        }
    }

    /**
     * A reset without a start position goes to the configured initial token, as streaming.adoc documents.
     */
    @Nested
    class ResetWithoutStartPosition {

        @Test
        void replaysWithTheDefaultInitialToken() {
            testContext.run(context -> assertThat(handledAfterReset(context)).isEqualTo(2));
        }

        @Test
        void replaysNothingWithTheLatestTokenFromABean() {
            testContext.withUserConfiguration(LatestTokenContext.class)
                       .run(context -> assertThat(handledAfterReset(context)).isEqualTo(1));
        }

        @Test
        void replaysNothingWithTheLatestTokenFromTheProperty() {
            testContext.withPropertyValues(PREFIX + ".initial-token=latest")
                       .run(context -> assertThat(handledAfterReset(context)).isEqualTo(1));
        }

        private int handledAfterReset(ApplicationContext context) throws InterruptedException {
            StreamingEventProcessor processor = context.getBean(AxonConfiguration.class)
                                                       .getModuleConfiguration("EventProcessor[" + PROCESSOR + "]")
                                                       .orElseThrow()
                                                       .getComponent(StreamingEventProcessor.class, PROCESSOR);
            awaitClaimedSegments(processor);
            publishAndAwait(context);
            processor.shutdown().orTimeout(5, TimeUnit.SECONDS).join();
            processor.resetTokens().orTimeout(5, TimeUnit.SECONDS).join();
            processor.start().orTimeout(5, TimeUnit.SECONDS).join();
            awaitClaimedSegments(processor);
            TimeUnit.SECONDS.sleep(1);
            return context.getBean(ProbeHandler.class).count.get();
        }

        private void awaitClaimedSegments(StreamingEventProcessor processor) throws InterruptedException {
            for (int i = 0; i < 100 && processor.processingStatus().size() < 16; i++) {
                TimeUnit.MILLISECONDS.sleep(50);
            }
            assertThat(processor.processingStatus()).hasSize(16);
        }
    }

    @Nested
    class DefinitionReadingTheSettings {

        @Test
        void starts() {
            testContext.withUserConfiguration(DefinitionReadingSettingsContext.class)
                       .withPropertyValues(PREFIX + ".batch-size=10")
                       .run(context -> assertThat(context).hasNotFailed());
        }
    }

    private static void publishAndAwait(ApplicationContext context) throws InterruptedException {
        context.getBean(EventGateway.class).publish(null, "event").orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(context.getBean("handled", CountDownLatch.class).await(5, TimeUnit.SECONDS)).isTrue();
    }

    private static PooledStreamingEventProcessorConfiguration pooled(ApplicationContext context) {
        return describedConfiguration(context);
    }

    private static SubscribingEventProcessorConfiguration subscribing(ApplicationContext context) {
        return describedConfiguration(context);
    }

    private static <T> T describedConfiguration(ApplicationContext context) {
        EventProcessor processor = context.getBean(AxonConfiguration.class)
                                          .getModuleConfiguration("EventProcessor[" + PROCESSOR + "]")
                                          .orElseThrow()
                                          .getComponent(EventProcessor.class, PROCESSOR);
        MockComponentDescriptor descriptor = new MockComponentDescriptor();
        processor.describeTo(descriptor);
        return descriptor.getProperty("configuration");
    }

    private static MessageHandlerInterceptor<EventMessage> counting(AtomicInteger calls) {
        return (message, context, chain) -> {
            calls.incrementAndGet();
            return chain.proceed(message, context);
        };
    }

    @Configuration
    @EnableAutoConfiguration
    @EnableMBeanExport(registration = RegistrationPolicy.IGNORE_EXISTING)
    static class DefaultContext {

        @Bean
        public TokenStore tokenStore() {
            return new InMemoryTokenStore();
        }

        @Bean
        public CountDownLatch handled() {
            return new CountDownLatch(1);
        }

        @Bean
        public AtomicInteger calls() {
            return new AtomicInteger();
        }

        @Bean
        public ProbeHandler probeHandler(CountDownLatch handled) {
            return new ProbeHandler(handled);
        }
    }

    @Namespace(PROCESSOR)
    static class ProbeHandler {

        private final CountDownLatch handled;
        private final AtomicInteger count = new AtomicInteger();

        ProbeHandler(CountDownLatch handled) {
            this.handled = handled;
        }

        @SuppressWarnings("unused")
        @EventHandler
        public void on(String event) {
            count.incrementAndGet();
            handled.countDown();
        }
    }

    static class PooledBeanContext {

        static final TokenStore STORE = new InMemoryTokenStore();

        @Bean
        public PooledStreamingEventProcessorModule.Customization pooledBean() {
            return (configuration, processor) -> processor.batchSize(7).tokenStore(STORE);
        }
    }

    static class LatestTokenContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization latestToken() {
            return (configuration, processor) -> processor.initialToken(source -> source.latestToken(null));
        }
    }

    static class DefinitionReadingSettingsContext {

        @Bean
        public EventProcessorDefinition definition(EventProcessorSettings.MapWrapper settings) {
            assertThat(settings.settings()).containsKey(PROCESSOR);
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .notCustomized();
        }
    }

    static class PooledDefinitionContext {

        static final TokenStore STORE = new InMemoryTokenStore();

        @Bean
        public EventProcessorDefinition pooledDefinition() {
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .customized(processor -> processor.batchSize(20).tokenStore(STORE));
        }
    }

    static class SubscribingSourcesContext {

        @Bean
        public NoOpSource propertySource() {
            return new NoOpSource();
        }

        @Bean
        public NoOpSource beanSource() {
            return new NoOpSource();
        }

        @Bean
        public SubscribingEventProcessorModule.Customization subscribingBean() {
            return (configuration, processor) -> processor.eventSource(beanSource());
        }
    }

    static class TwoSubscribingInterceptorsContext {

        @Bean
        @Primary
        public SubscribingEventProcessorModule.Customization primary(AtomicInteger calls) {
            return (configuration, processor) -> processor.withInterceptor(counting(calls));
        }

        @Bean
        public SubscribingEventProcessorModule.Customization other(AtomicInteger calls) {
            return (configuration, processor) -> processor.withInterceptor(counting(calls));
        }
    }

    static class RegisteringEnhancerContext {

        @Bean
        public ConfigurationEnhancer registeringEnhancer() {
            return registry -> registry.registerIfNotPresent(
                    PooledStreamingEventProcessorModule.Customization.class,
                    configuration -> (axonConfiguration, processor) -> processor.batchSize(9)
            );
        }
    }

    /**
     * Registers a no-op and decorates it, as the checkpointing enhancer of Axoniq Framework does.
     */
    static class DecoratingEnhancerContext {

        @Bean
        public ConfigurationEnhancer decoratingEnhancer() {
            return registry -> {
                registry.registerIfNotPresent(
                        PooledStreamingEventProcessorModule.Customization.class,
                        configuration -> PooledStreamingEventProcessorModule.Customization.noOp()
                );
                PooledStreamingEventProcessorModule.Customization first =
                        (axonConfiguration, processor) -> processor.batchSize(9);
                registry.registerDecorator(
                        DecoratorDefinition.forType(PooledStreamingEventProcessorModule.Customization.class)
                                           .with((configuration, name, delegate) -> first.andThen(delegate))
                );
            };
        }
    }

    static class DuplicateDefinitionContext {

        @Bean
        @Order(1)
        public EventProcessorDefinition subscribingFirst() {
            return EventProcessorDefinition.subscribing(PROCESSOR)
                                           .assigningHandlers(handler -> handler.beanType() == ProbeHandler.class)
                                           .notCustomized();
        }

        @Bean
        @Order(2)
        public EventProcessorDefinition pooledSecond() {
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(handler -> handler.beanType() != ProbeHandler.class)
                                           .notCustomized();
        }
    }

    static class NoOpSource implements SubscribableEventSource {

        @Override
        public Registration subscribe(
                BiFunction<List<? extends EventMessage>, @Nullable ProcessingContext, CompletableFuture<?>> consumer
        ) {
            return () -> true;
        }
    }
}
