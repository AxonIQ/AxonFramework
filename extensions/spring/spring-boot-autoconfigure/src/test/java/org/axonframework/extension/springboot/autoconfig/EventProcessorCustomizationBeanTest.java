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
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorModule;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
                           assertThat(liveBatchSize(context)).isEqualTo(7);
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

    private static void publishOneEventAndAwaitHandling(ApplicationContext context) throws InterruptedException {
        assertThat(context.getBean(AxonConfiguration.class)).isNotNull();
        context.getBean(EventGateway.class).publish(null, "event").orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(context.getBean("handled", CountDownLatch.class).await(5, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * Returns the batch size of the running processor, read from the configuration it describes.
     */
    private static int liveBatchSize(ApplicationContext context) {
        StreamingEventProcessor processor = context.getBean(AxonConfiguration.class)
                                                   .getModuleConfiguration("EventProcessor[" + PROCESSOR + "]")
                                                   .orElseThrow()
                                                   .getComponent(StreamingEventProcessor.class, PROCESSOR);
        MockComponentDescriptor descriptor = new MockComponentDescriptor();
        processor.describeTo(descriptor);
        PooledStreamingEventProcessorConfiguration configuration = descriptor.getProperty("configuration");
        return configuration.batchSize();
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

    static class SubscribingInterceptorCustomizationContext {

        @Bean
        public SubscribingEventProcessorModule.Customization interceptorCustomization(AtomicInteger interceptorCalls) {
            return (configuration, processorConfiguration) ->
                    processorConfiguration.withInterceptor(countingInterceptor(interceptorCalls));
        }
    }
}
