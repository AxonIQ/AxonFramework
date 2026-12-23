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
import org.axonframework.common.configuration.ApplicationConfigurer;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.infra.MockComponentDescriptor;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.messaging.core.EmptyApplicationContext;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.SubscribableEventSource;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.SimpleUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorCustomization;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.streaming.token.GlobalSequenceTrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorModule;
import org.axonframework.messaging.eventstreaming.StreamableEventSource;
import org.axonframework.messaging.eventstreaming.StreamingCondition;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probes that the event source of a processor follows one order of configuration sources, whatever the processor type,
 * and which customizations apply that are registered on the {@link ApplicationConfigurer} instead of as a bean.
 * <p>
 * Uses only API that Axon Framework 5.4.3 has, to run unchanged against it.
 *
 * @author Mateusz Nowak
 */
class SourceOrderAndRegistrationProbeTest {

    private static final String PROCESSOR = "probe";
    private static final String PREFIX = "axon.eventhandling.processors." + PROCESSOR;

    private static final UnitOfWorkFactory FACTORY = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);

    private ApplicationContextRunner testContext;

    @BeforeEach
    void setUp() {
        testContext = new ApplicationContextRunner()
                .withUserConfiguration(DefaultContext.class)
                .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");
    }

    @Nested
    class PooledSource {

        private ApplicationContextRunner sources;

        @BeforeEach
        void setUp() {
            sources = testContext.withUserConfiguration(SourcesContext.class)
                                 .withPropertyValues("axon.eventhandling.defaults.pooled.source=typeSource");
        }

        @Test
        void typePropertyApplies() {
            sources.run(context -> assertPooledSource(context, "typeSource"));
        }

        @Test
        void processorPropertyWinsOverTheTypeProperty() {
            sources.withPropertyValues(PREFIX + ".source=processorSource")
                   .run(context -> assertPooledSource(context, "processorSource"));
        }

        @Test
        void beanWinsOverTheProperties() {
            sources.withPropertyValues(PREFIX + ".source=processorSource")
                   .withUserConfiguration(PooledSourceBeanContext.class)
                   .run(context -> assertPooledSource(context, "beanSource"));
        }

        @Test
        void definitionWinsOverTheBean() {
            sources.withPropertyValues(PREFIX + ".source=processorSource")
                   .withUserConfiguration(PooledSourceBeanContext.class, PooledSourceDefinitionContext.class)
                   .run(context -> assertPooledSource(context, "definitionSource"));
        }

        private void assertPooledSource(ApplicationContext context, String expected) {
            PooledStreamingEventProcessorConfiguration configuration = describedConfiguration(context);
            assertThat(configuration.eventSource()).isSameAs(context.getBean(expected));
        }
    }

    @Nested
    class SubscribingSource {

        private ApplicationContextRunner sources;

        @BeforeEach
        void setUp() {
            sources = testContext.withUserConfiguration(SourcesContext.class)
                                 .withPropertyValues("axon.eventhandling.defaults.subscribing.source=typeSource",
                                                     PREFIX + ".mode=subscribing");
        }

        @Test
        void typePropertyApplies() {
            sources.run(context -> assertSubscribingSource(context, "typeSource"));
        }

        @Test
        void processorPropertyWinsOverTheTypeProperty() {
            sources.withPropertyValues(PREFIX + ".source=processorSource")
                   .run(context -> assertSubscribingSource(context, "processorSource"));
        }

        @Test
        void beanWinsOverTheProperties() {
            sources.withPropertyValues(PREFIX + ".source=processorSource")
                   .withUserConfiguration(SubscribingSourceBeanContext.class)
                   .run(context -> assertSubscribingSource(context, "beanSource"));
        }

        @Test
        void definitionWinsOverTheBean() {
            sources.withPropertyValues(PREFIX + ".source=processorSource")
                   .withUserConfiguration(SubscribingSourceBeanContext.class, SubscribingSourceDefinitionContext.class)
                   .run(context -> assertSubscribingSource(context, "definitionSource"));
        }

        /**
         * Without any source property the event bus is the only {@link SubscribableEventSource} bean.
         */
        @Test
        void beanWinsOverTheSourcePickedByType() {
            testContext.withUserConfiguration(UnregisteredSourceBeanContext.class)
                       .withPropertyValues(PREFIX + ".mode=subscribing")
                       .run(context -> {
                           SubscribingEventProcessorConfiguration configuration = describedConfiguration(context);
                           assertThat(configuration.eventSource()).isSameAs(UnregisteredSourceBeanContext.SOURCE);
                       });
        }

        private void assertSubscribingSource(ApplicationContext context, String expected) {
            SubscribingEventProcessorConfiguration configuration = describedConfiguration(context);
            assertThat(configuration.eventSource()).isSameAs(context.getBean(expected));
        }
    }

    /**
     * A type-level customization registered through {@link ApplicationConfigurer#componentRegistry}.
     */
    @Nested
    class CustomizationOnTheApplicationConfigurer {

        @Test
        void appliesWhenRegisteredBeforeTheBeansAreCreated() {
            testContext.withUserConfiguration(EarlyRegistrationContext.class)
                       .run(context -> assertThat(applied(context)).containsExactly(1, 9));
        }

        @Test
        void appliesNextToACustomizationBean() {
            testContext.withUserConfiguration(EarlyRegistrationContext.class, SegmentsBeanContext.class)
                       .run(context -> {
                           assertThat(applied(context)).containsExactly(1, 9);
                           PooledStreamingEventProcessorConfiguration configuration = describedConfiguration(context);
                           assertThat(configuration.initialSegmentCount()).isEqualTo(8);
                       });
        }

        /**
         * The registry has already handed its components to Spring by then.
         */
        @Test
        void isIgnoredWhenRegisteredWhileTheBeansAreCreated() {
            testContext.withUserConfiguration(LateRegistrationContext.class)
                       .run(context -> assertThat(applied(context)).containsExactly(0, 1));
        }

        private List<Integer> applied(ApplicationContext context) {
            PooledStreamingEventProcessorConfiguration configuration = describedConfiguration(context);
            return List.of(context.getBean(AtomicInteger.class).get(), configuration.batchSize());
        }
    }

    /**
     * The settings step always sets the {@link UnitOfWorkFactory} of the application, after the shared bean and before
     * the bean of the processor type.
     */
    @Nested
    class UnitOfWorkFactoryOfABean {

        @Test
        void sharedBeanIsOverruledForPooled() {
            testContext.withUserConfiguration(SharedFactoryContext.class)
                       .run(context -> assertThat(factory(context)).isNotSameAs(FACTORY));
        }

        @Test
        void sharedBeanIsOverruledForSubscribing() {
            testContext.withUserConfiguration(SharedFactoryContext.class)
                       .withPropertyValues(PREFIX + ".mode=subscribing")
                       .run(context -> assertThat(factory(context)).isNotSameAs(FACTORY));
        }

        @Test
        void pooledBeanApplies() {
            testContext.withUserConfiguration(TypeFactoryContext.class)
                       .run(context -> assertThat(factory(context)).isSameAs(FACTORY));
        }

        @Test
        void subscribingBeanApplies() {
            testContext.withUserConfiguration(TypeFactoryContext.class)
                       .withPropertyValues(PREFIX + ".mode=subscribing")
                       .run(context -> assertThat(factory(context)).isSameAs(FACTORY));
        }

        private UnitOfWorkFactory factory(ApplicationContext context) {
            EventProcessorConfiguration configuration = describedConfiguration(context);
            return configuration.unitOfWorkFactory();
        }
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

    private static void register(ApplicationConfigurer configurer, AtomicInteger calls) {
        configurer.componentRegistry(registry -> registry.registerComponent(
                PooledStreamingEventProcessorModule.Customization.class,
                configuration -> (axonConfiguration, processor) -> {
                    calls.incrementAndGet();
                    return processor.batchSize(9);
                }
        ));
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
        public ProbeHandler probeHandler() {
            return new ProbeHandler();
        }
    }

    @Namespace(PROCESSOR)
    static class ProbeHandler {

        @SuppressWarnings("unused")
        @EventHandler
        public void on(String event) {
            // the tests read the configuration only
        }
    }

    static class SourcesContext {

        @Bean
        public EmptySource typeSource() {
            return new EmptySource();
        }

        @Bean
        public EmptySource processorSource() {
            return new EmptySource();
        }

        @Bean
        public EmptySource beanSource() {
            return new EmptySource();
        }

        @Bean
        public EmptySource definitionSource() {
            return new EmptySource();
        }
    }

    static class PooledSourceBeanContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization pooledSource(EmptySource beanSource) {
            return (configuration, processor) -> processor.eventSource(beanSource);
        }
    }

    static class PooledSourceDefinitionContext {

        @Bean
        public EventProcessorDefinition pooledDefinition(EmptySource definitionSource) {
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .customized(processor -> processor.eventSource(definitionSource));
        }
    }

    static class SubscribingSourceBeanContext {

        @Bean
        public SubscribingEventProcessorModule.Customization subscribingSource(EmptySource beanSource) {
            return (configuration, processor) -> processor.eventSource(beanSource);
        }
    }

    static class SubscribingSourceDefinitionContext {

        @Bean
        public EventProcessorDefinition subscribingDefinition(EmptySource definitionSource) {
            return EventProcessorDefinition.subscribing(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .customized(processor -> processor.eventSource(definitionSource));
        }
    }

    static class UnregisteredSourceBeanContext {

        static final EmptySource SOURCE = new EmptySource();

        @Bean
        public SubscribingEventProcessorModule.Customization subscribingSource() {
            return (configuration, processor) -> processor.eventSource(SOURCE);
        }
    }

    static class EarlyRegistrationContext {

        @Bean
        public static AtomicInteger calls() {
            return new AtomicInteger();
        }

        @Bean
        public static BeanFactoryPostProcessor earlyRegistration() {
            return beanFactory -> register(beanFactory.getBean(ApplicationConfigurer.class),
                                           beanFactory.getBean(AtomicInteger.class));
        }
    }

    static class LateRegistrationContext {

        @Bean
        public AtomicInteger calls() {
            return new AtomicInteger();
        }

        @Bean
        public InitializingBean lateRegistration(ApplicationConfigurer configurer, AtomicInteger calls) {
            return () -> register(configurer, calls);
        }
    }

    static class SharedFactoryContext {

        @Bean
        public EventProcessorCustomization sharedFactory() {
            return (configuration, processor) -> processor.unitOfWorkFactory(FACTORY);
        }
    }

    static class TypeFactoryContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization pooledFactory() {
            return (configuration, processor) -> processor.unitOfWorkFactory(FACTORY);
        }

        @Bean
        public SubscribingEventProcessorModule.Customization subscribingFactory() {
            return (configuration, processor) -> processor.unitOfWorkFactory(FACTORY);
        }
    }

    static class SegmentsBeanContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization segments() {
            return (configuration, processor) -> processor.initialSegmentCount(8);
        }
    }

    static class EmptySource implements SubscribableEventSource, StreamableEventSource {

        @Override
        public Registration subscribe(
                BiFunction<List<? extends EventMessage>, @Nullable ProcessingContext, CompletableFuture<?>> consumer
        ) {
            return () -> true;
        }

        @Override
        public MessageStream<EventMessage> open(StreamingCondition condition, @Nullable ProcessingContext context) {
            return MessageStream.empty().cast();
        }

        @Override
        public CompletableFuture<TrackingToken> firstToken(@Nullable ProcessingContext context) {
            return CompletableFuture.completedFuture(new GlobalSequenceTrackingToken(0));
        }

        @Override
        public CompletableFuture<TrackingToken> latestToken(@Nullable ProcessingContext context) {
            return firstToken(context);
        }

        @Override
        public CompletableFuture<TrackingToken> tokenAt(Instant at, @Nullable ProcessingContext context) {
            return firstToken(context);
        }
    }
}
