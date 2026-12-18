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
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.SubscribableEventSource;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventstreaming.StreamableEventSource;
import org.axonframework.messaging.eventstreaming.StreamingCondition;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.jmx.support.RegistrationPolicy;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test class validating which event source a processor uses when an
 * {@link EventProcessorDefinition#subscribing(String) subscribing EventProcessorDefinition} selects its mode, while
 * {@code axon.eventhandling.processors.<name>.*} properties without a {@code mode} exist for the same processor.
 *
 * @author Mateusz Nowak
 */
class SubscribingDefinitionWithProcessorPropertiesTest {

    private static final String PROCESSOR = "foo";

    private ApplicationContextRunner testContext;

    @BeforeEach
    void setUp() {
        testContext = new ApplicationContextRunner()
                .withUserConfiguration(DefaultContext.class)
                .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");
    }

    @Nested
    class PooledDefaultSource {

        @Test
        void startsWhenThePooledDefaultSourceIsOnlyStreamable() {
            // given
            testContext.withUserConfiguration(StreamOnlyPoolSourceContext.class)
                       .withPropertyValues("axon.eventhandling.defaults.pooled.source=poolSource",
                                           "axon.eventhandling.processors." + PROCESSOR + ".batch-size=10")
                       .run(context -> {
                           // when / then
                           assertThat(context).hasNotFailed();
                           publishOneEvent(context);
                           assertThat(handled(context)).isTrue();
                       });
        }

        @Test
        void doesNotSubscribeToThePooledDefaultSource() {
            // given - poolSource is both streamable and subscribable
            testContext.withUserConfiguration(StreamAndSubscribePoolSourceContext.class)
                       .withPropertyValues("axon.eventhandling.defaults.pooled.source=poolSource",
                                           "axon.eventhandling.processors." + PROCESSOR + ".batch-size=10")
                       .run(context -> {
                           // when
                           assertThat(context).hasNotFailed();
                           publishOneEvent(context);

                           // then
                           var poolSource = context.getBean("poolSource", RecordingSource.class);
                           assertThat(List.of(poolSource.subscriptions.get(), handled(context)))
                                   .as("[subscriptions to poolSource, event published to the EventBus handled]")
                                   .containsExactly(0, true);
                       });
        }

        @Test
        void startsWithoutProcessorPropertiesWhenThePooledDefaultSourceIsOnlyStreamable() {
            // given - no axon.eventhandling.processors.foo.* properties at all
            testContext.withUserConfiguration(StreamOnlyPoolSourceContext.class)
                       .withPropertyValues("axon.eventhandling.defaults.pooled.source=poolSource")
                       .run(context -> {
                           // when / then
                           assertThat(context).hasNotFailed();
                           publishOneEvent(context);
                           assertThat(handled(context)).isTrue();
                       });
        }
    }

    @Nested
    class SubscribingDefaultSource {

        @Test
        void subscribesToTheSubscribingDefaultSource() {
            // given
            testContext.withUserConfiguration(SubscribingSubSourceContext.class)
                       .withPropertyValues("axon.eventhandling.defaults.subscribing.source=subSource",
                                           "axon.eventhandling.processors." + PROCESSOR + ".batch-size=10")
                       .run(context -> {
                           // when
                           assertThat(context).hasNotFailed();
                           context.getBean(AxonConfiguration.class);

                           // then
                           assertThat(context.getBean("subSource", RecordingSource.class).subscriptions).hasValue(1);
                       });
        }

        @Test
        void subscribesToTheSubscribingDefaultSourceWithoutProcessorProperties() {
            // given - no axon.eventhandling.processors.foo.* properties at all
            testContext.withUserConfiguration(SubscribingSubSourceContext.class)
                       .withPropertyValues("axon.eventhandling.defaults.subscribing.source=subSource")
                       .run(context -> {
                           // when
                           assertThat(context).hasNotFailed();
                           context.getBean(AxonConfiguration.class);

                           // then
                           assertThat(context.getBean("subSource", RecordingSource.class).subscriptions).hasValue(1);
                       });
        }
    }

    private static void publishOneEvent(ApplicationContext context) {
        context.getBean(EventGateway.class).publish(null, "event").orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static boolean handled(ApplicationContext context) throws InterruptedException {
        return context.getBean("handled", CountDownLatch.class).await(2, TimeUnit.SECONDS);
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
        public FooHandler fooHandler(CountDownLatch handled) {
            return new FooHandler(handled);
        }

        @Bean
        public EventProcessorDefinition subscribingFoo() {
            return EventProcessorDefinition.subscribing(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .notCustomized();
        }
    }

    @Namespace(PROCESSOR)
    static class FooHandler {

        private final CountDownLatch handled;

        FooHandler(CountDownLatch handled) {
            this.handled = handled;
        }

        @SuppressWarnings("unused")
        @EventHandler
        public void on(String event) {
            handled.countDown();
        }
    }

    static class StreamOnlyPoolSourceContext {

        @Bean
        public StreamableEventSource poolSource() {
            return new StreamOnlySource();
        }
    }

    static class StreamAndSubscribePoolSourceContext {

        @Bean
        public RecordingSource poolSource() {
            return new RecordingSource();
        }
    }

    static class SubscribingSubSourceContext {

        @Bean
        public RecordingSource subSource() {
            return new RecordingSource();
        }
    }

    /**
     * A {@link StreamableEventSource} that is not a {@link SubscribableEventSource} and is never opened in these tests.
     */
    static class StreamOnlySource implements StreamableEventSource {

        @Override
        public MessageStream<EventMessage> open(StreamingCondition condition, @Nullable ProcessingContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<TrackingToken> firstToken(@Nullable ProcessingContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<TrackingToken> latestToken(@Nullable ProcessingContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletableFuture<TrackingToken> tokenAt(Instant at, @Nullable ProcessingContext context) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * A source that is both streamable and subscribable, counting the processors that subscribe to it.
     */
    static class RecordingSource extends StreamOnlySource implements SubscribableEventSource {

        final AtomicInteger subscriptions = new AtomicInteger();

        @Override
        public Registration subscribe(
                BiFunction<List<? extends EventMessage>, @Nullable ProcessingContext, CompletableFuture<?>> consumer
        ) {
            subscriptions.incrementAndGet();
            return () -> true;
        }
    }
}
