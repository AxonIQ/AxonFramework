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

import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.infra.MockComponentDescriptor;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.SubscribableEventSource;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.eventhandling.EventBus;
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
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.context.annotation.Primary;
import org.springframework.core.annotation.Order;
import org.springframework.jmx.support.RegistrationPolicy;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating how {@link PooledStreamingEventProcessorModule.Customization} and
 * {@link SubscribingEventProcessorModule.Customization} beans apply to the event processors Spring Boot builds.
 *
 * @author Mateusz Nowak
 */
class EventProcessorCustomizationBeanTest {

    private static final String PROCESSOR = "probe";

    private ApplicationContextRunner testContext;

    @BeforeEach
    void setUp() {
        testContext = new ApplicationContextRunner()
                .withUserConfiguration(DefaultContext.class)
                .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");
    }

    @Nested
    class PooledStreamingCustomizationBean {

        @Test
        void interceptorAddedByTheBeanRunsOncePerEvent() {
            // given
            testContext.withUserConfiguration(PooledInterceptorCustomizationContext.class)
                       .withPropertyValues("axon.eventhandling.processors." + PROCESSOR + ".mode=pooled")
                       .run(context -> {
                           // when
                           publishOneEventAndAwaitHandling(context);

                           // then
                           assertThat(context.getBean("interceptorCalls", AtomicInteger.class)).hasValue(1);
                       });
        }

        @Test
        void batchSizeSetByTheBeanWinsOverTheBatchSizeProperty() {
            // given
            testContext.withUserConfiguration(PooledBatchSizeCustomizationContext.class)
                       .withPropertyValues("axon.eventhandling.processors." + PROCESSOR + ".mode=pooled",
                                           "axon.eventhandling.processors." + PROCESSOR + ".batch-size=3")
                       .run(context -> {
                           // when
                           publishOneEventAndAwaitHandling(context);

                           // then
                           assertThat(liveConfiguration(context).batchSize()).isEqualTo(7);
                       });
        }
    }

    @Nested
    class SubscribingCustomizationBean {

        @Test
        void interceptorAddedByTheBeanRunsOncePerEvent() {
            // given
            testContext.withUserConfiguration(SubscribingInterceptorCustomizationContext.class)
                       .withPropertyValues("axon.eventhandling.processors." + PROCESSOR + ".mode=subscribing")
                       .run(context -> {
                           // when
                           publishOneEventAndAwaitHandling(context);

                           // then
                           assertThat(context.getBean("interceptorCalls", AtomicInteger.class)).hasValue(1);
                       });
        }
    }

    /**
     * A {@link SubscribingEventProcessorModule.Customization} bean in an application without any
     * {@code axon.eventhandling} property.
     */
    @Nested
    class SubscribingCustomizationBeanWithoutProperties {

        @Test
        void eventSourceSetByTheBeanIsKeptOverTheEventBus() {
            // given
            testContext.withUserConfiguration(SubscribingEventSourceCustomizationContext.class)
                       .withPropertyValues("axon.eventhandling.processors." + PROCESSOR + ".mode=subscribing")
                       .run(context -> {
                           // when
                           var configuration = liveSubscribingConfiguration(context);

                           // then
                           assertThat(configuration.eventSource())
                                   .isSameAs(context.getBean("customizationEventSource",
                                                             AtomicReference.class).get());
                       });
        }
    }

    /**
     * A processor with properties of its own but without a {@code mode} property, of which the
     * {@link EventProcessorDefinition} selects the subscribing mode.
     */
    @Nested
    class ProcessorModeFromDefinition {

        @Test
        void subscribingDefinitionIgnoresThePooledDefaults() {
            // given - the pooled default source does not exist, so it would fail startup if it applied
            testContext.withUserConfiguration(SubscribingDefinitionContext.class)
                       .withPropertyValues("axon.eventhandling.defaults.pooled.source=nonExistingPooledSource",
                                           "axon.eventhandling.processors." + PROCESSOR + ".batch-size=10")
                       .run(context -> {
                           // when
                           assertThat(context).hasNotFailed();
                           publishOneEventAndAwaitHandling(context);

                           // then
                           assertThat(liveSubscribingConfiguration(context).eventSource()).isNotNull();
                       });
        }
    }

    /**
     * An {@link EventProcessorDefinition} is the most specific configuration of a processor, so it takes precedence
     * over the generic {@link PooledStreamingEventProcessorModule.Customization} beans.
     */
    @Nested
    class PooledDefinitionAndCustomizationBean {

        @Test
        void batchSizeSetByTheDefinitionWinsOverTheBatchSizeOfTheBean() {
            // given
            testContext.withUserConfiguration(PooledBatchSizeCustomizationContext.class,
                                              PooledDefinitionContext.class)
                       .run(context -> {
                           // when
                           var configuration = liveConfiguration(context);

                           // then
                           assertThat(configuration.batchSize()).isEqualTo(20);
                       });
        }

        @Test
        void tokenStoreSetByTheDefinitionWinsOverTheTokenStoreOfTheBean() {
            // given
            testContext.withUserConfiguration(PooledTokenStoreCustomizationContext.class,
                                              PooledDefinitionContext.class)
                       .run(context -> {
                           // when
                           var configuration = liveConfiguration(context);

                           // then
                           assertThat(configuration.tokenStore()).isSameAs(PooledDefinitionContext.DEFINITION_STORE);
                       });
        }
    }

    /**
     * A {@link PooledStreamingEventProcessorModule.Customization} bean in an application without any
     * {@code axon.eventhandling} property. Axon Framework 5.4.3 keeps every value the bean sets.
     */
    @Nested
    class PooledStreamingCustomizationBeanWithoutProperties {

        @Test
        void batchSizeSetByTheBeanIsKept() {
            // given
            testContext.withUserConfiguration(PooledBatchSizeCustomizationContext.class)
                       .run(context -> {
                           // when
                           var configuration = liveConfiguration(context);

                           // then
                           assertThat(configuration.batchSize()).isEqualTo(7);
                       });
        }

        @Test
        void initialSegmentCountAndTokenClaimIntervalSetByTheBeanAreKept() {
            // given
            testContext.withUserConfiguration(PooledSegmentsAndClaimIntervalCustomizationContext.class)
                       .run(context -> {
                           // when
                           var configuration = liveConfiguration(context);

                           // then
                           assertThat(List.of(configuration.initialSegmentCount(), configuration.tokenClaimInterval()))
                                   .containsExactly(8, 1234L);
                       });
        }

        @Test
        void tokenStoreSetByTheBeanIsKeptOverTheTokenStoreBean() {
            // given - the DefaultContext also defines the application's TokenStore bean
            testContext.withUserConfiguration(PooledTokenStoreCustomizationContext.class)
                       .run(context -> {
                           // when
                           var configuration = liveConfiguration(context);

                           // then
                           assertThat(configuration.tokenStore())
                                   .isSameAs(PooledTokenStoreCustomizationContext.CUSTOMIZATION_TOKEN_STORE)
                                   .isNotSameAs(context.getBean("tokenStore"));
                       });
        }

        @Test
        void workerExecutorSetByTheBeanIsKept() {
            // given
            testContext.withUserConfiguration(PooledWorkerExecutorCustomizationContext.class)
                       .run(context -> {
                           // when
                           var configuration = liveConfiguration(context);

                           // then
                           assertThat(configuration.workerExecutor())
                                   .isSameAs(PooledWorkerExecutorCustomizationContext.CUSTOMIZATION_EXECUTOR);
                       });
        }
    }

    /**
     * Several {@link PooledStreamingEventProcessorModule.Customization} beans, as in an application that has its own
     * bean next to one from an extension (for example the dead-letter queue's).
     */
    @Nested
    class SeveralPooledStreamingCustomizationBeans {

        @Test
        void everyBeanIsAppliedWhenAPrimaryNoOpBeanIsPresent() {
            // given - a primary no-op, the workaround for the single lookup by type failing on ambiguous beans
            testContext.withUserConfiguration(PooledInterceptorCustomizationContext.class,
                                              PrimaryNoOpCustomizationContext.class)
                       .run(context -> {
                           // when
                           publishOneEventAndAwaitHandling(context);

                           // then
                           assertThat(context.getBean("interceptorCalls", AtomicInteger.class)).hasValue(1);
                       });
        }

        @Test
        void beansAreAppliedInTheirOrderRegardlessOfTheirName() {
            // given - the bean named "a" is ordered last, so its batch size is the one that remains
            testContext.withUserConfiguration(OrderedBatchSizeCustomizationContext.class)
                       .run(context -> {
                           // when
                           var configuration = liveConfiguration(context);

                           // then
                           assertThat(configuration.batchSize()).isEqualTo(2);
                       });
        }

        @Test
        void everyBeanIsAppliedOnceWithoutAPrimaryBean() {
            // given
            testContext.withUserConfiguration(PooledInterceptorCustomizationContext.class,
                                              SecondPooledInterceptorCustomizationContext.class)
                       .run(context -> {
                           // when
                           assertThat(context).hasNotFailed();
                           publishOneEventAndAwaitHandling(context);

                           // then - each of the two beans adds one counting interceptor
                           assertThat(context.getBean("interceptorCalls", AtomicInteger.class)).hasValue(2);
                       });
        }
    }

    private static void publishOneEventAndAwaitHandling(ApplicationContext context) throws InterruptedException {
        assertThat(context.getBean(AxonConfiguration.class)).isNotNull();
        context.getBean(EventGateway.class).publish(null, "event").orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(context.getBean("handled", CountDownLatch.class).await(5, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * Returns the configuration of the running processor, read from what the processor describes.
     */
    private static PooledStreamingEventProcessorConfiguration liveConfiguration(ApplicationContext context) {
        StreamingEventProcessor processor = context.getBean(AxonConfiguration.class)
                                                   .getModuleConfiguration("EventProcessor[" + PROCESSOR + "]")
                                                   .orElseThrow()
                                                   .getComponent(StreamingEventProcessor.class, PROCESSOR);
        MockComponentDescriptor descriptor = new MockComponentDescriptor();
        processor.describeTo(descriptor);
        return descriptor.getProperty("configuration");
    }

    private static SubscribingEventProcessorConfiguration liveSubscribingConfiguration(ApplicationContext context) {
        EventProcessor processor = context.getBean(AxonConfiguration.class)
                                          .getModuleConfiguration("EventProcessor[" + PROCESSOR + "]")
                                          .orElseThrow()
                                          .getComponent(EventProcessor.class, PROCESSOR);
        MockComponentDescriptor descriptor = new MockComponentDescriptor();
        processor.describeTo(descriptor);
        return descriptor.getProperty("configuration");
    }

    private static MessageHandlerInterceptor<EventMessage> countingInterceptor(AtomicInteger calls) {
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
        public AtomicInteger interceptorCalls() {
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

        ProbeHandler(CountDownLatch handled) {
            this.handled = handled;
        }

        @SuppressWarnings("unused")
        @EventHandler
        public void on(String event) {
            handled.countDown();
        }
    }

    static class PooledInterceptorCustomizationContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization interceptorCustomization(AtomicInteger interceptorCalls) {
            return (configuration, processorConfiguration) ->
                    processorConfiguration.withInterceptor(countingInterceptor(interceptorCalls));
        }
    }

    static class PooledBatchSizeCustomizationContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization batchSizeCustomization() {
            return (configuration, processorConfiguration) -> processorConfiguration.batchSize(7);
        }
    }

    static class OrderedBatchSizeCustomizationContext {

        @Bean
        @Order(2)
        public PooledStreamingEventProcessorModule.Customization a() {
            return (configuration, processorConfiguration) -> processorConfiguration.batchSize(2);
        }

        @Bean
        @Order(1)
        public PooledStreamingEventProcessorModule.Customization b() {
            return (configuration, processorConfiguration) -> processorConfiguration.batchSize(1);
        }
    }

    static class PrimaryNoOpCustomizationContext {

        @Bean
        @Primary
        public PooledStreamingEventProcessorModule.Customization primaryNoOpCustomization() {
            return PooledStreamingEventProcessorModule.Customization.noOp();
        }
    }

    static class SecondPooledInterceptorCustomizationContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization secondInterceptorCustomization(
                AtomicInteger interceptorCalls
        ) {
            return (configuration, processorConfiguration) ->
                    processorConfiguration.withInterceptor(countingInterceptor(interceptorCalls));
        }
    }

    static class PooledSegmentsAndClaimIntervalCustomizationContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization segmentsAndClaimIntervalCustomization() {
            return (configuration, processorConfiguration) -> processorConfiguration.initialSegmentCount(8)
                                                                                    .tokenClaimInterval(1234L);
        }
    }

    static class PooledTokenStoreCustomizationContext {

        static final TokenStore CUSTOMIZATION_TOKEN_STORE = new InMemoryTokenStore();

        @Bean
        public PooledStreamingEventProcessorModule.Customization tokenStoreCustomization() {
            return (configuration, processorConfiguration) ->
                    processorConfiguration.tokenStore(CUSTOMIZATION_TOKEN_STORE);
        }
    }

    static class PooledWorkerExecutorCustomizationContext {

        static final ScheduledExecutorService CUSTOMIZATION_EXECUTOR = Executors.newScheduledThreadPool(1);

        @Bean
        public PooledStreamingEventProcessorModule.Customization workerExecutorCustomization() {
            return (configuration, processorConfiguration) ->
                    processorConfiguration.workerExecutor(() -> CUSTOMIZATION_EXECUTOR);
        }
    }

    static class PooledDefinitionContext {

        static final TokenStore DEFINITION_STORE = new InMemoryTokenStore();

        @Bean
        public EventProcessorDefinition probeDefinition() {
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(p -> p.beanType().equals(ProbeHandler.class))
                                           .customized(config -> config.batchSize(20)
                                                                       .tokenStore(DEFINITION_STORE));
        }
    }

    static class SubscribingDefinitionContext {

        @Bean
        public EventProcessorDefinition probeDefinition() {
            return EventProcessorDefinition.subscribing(PROCESSOR)
                                           .assigningHandlers(p -> p.beanType().equals(ProbeHandler.class))
                                           .notCustomized();
        }
    }

    static class SubscribingEventSourceCustomizationContext {

        @Bean
        public AtomicReference<SubscribableEventSource> customizationEventSource() {
            return new AtomicReference<>();
        }

        @Bean
        public SubscribingEventProcessorModule.Customization eventSourceCustomization(
                AtomicReference<SubscribableEventSource> customizationEventSource
        ) {
            return (configuration, processorConfiguration) -> {
                EventBus eventBus = configuration.getComponent(EventBus.class);
                SubscribableEventSource source = consumer -> eventBus.subscribe(consumer);
                customizationEventSource.set(source);
                return processorConfiguration.eventSource(source);
            };
        }
    }

    static class SubscribingInterceptorCustomizationContext {

        @Bean
        public SubscribingEventProcessorModule.Customization interceptorCustomization(AtomicInteger interceptorCalls) {
            return (configuration, processorConfiguration) ->
                    processorConfiguration.withInterceptor(countingInterceptor(interceptorCalls));
        }
    }
}
