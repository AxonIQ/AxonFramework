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
import org.axonframework.common.configuration.ConfigurationExtension;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.common.infra.MockComponentDescriptor;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorCustomization;
import org.axonframework.messaging.eventhandling.gateway.EventGateway;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.processing.errorhandling.ErrorHandler;
import org.axonframework.messaging.eventhandling.processing.errorhandling.PropagatingErrorHandler;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.pooled.PooledStreamingEventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.streaming.token.TrackingToken;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.processing.subscribing.SubscribingEventProcessorModule;
import org.axonframework.messaging.eventstreaming.TrackingTokenSource;
import org.junit.jupiter.api.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableMBeanExport;
import org.springframework.core.annotation.Order;
import org.springframework.jmx.support.RegistrationPolicy;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Probes whether a later configuration source of an event processor sets only the fields it touches, or replaces what
 * an earlier source configured, in a Spring Boot application.
 * <p>
 * The sources are, in the order they apply: a shared {@link EventProcessorCustomization} bean, the properties, the
 * Customization beans of the processor type, and the {@link EventProcessorDefinition}.
 *
 * @author Mateusz Nowak
 */
class ConfigurationMergeProbeTest {

    private static final String PROCESSOR = "probe";
    private static final String PREFIX = "axon.eventhandling.processors." + PROCESSOR;

    private static final ErrorHandler SHARED_HANDLER = context -> { };
    private static final ErrorHandler BEAN_HANDLER = context -> { };
    private static final ErrorHandler DEFINITION_HANDLER = context -> { };
    private static final ScheduledExecutorService BEAN_EXECUTOR = Executors.newScheduledThreadPool(1);
    private static final Function<TrackingTokenSource, CompletableFuture<TrackingToken>> BEAN_TOKEN =
            source -> source.firstToken(null);

    private ApplicationContextRunner testContext;

    @BeforeEach
    void setUp() {
        testContext = new ApplicationContextRunner()
                .withUserConfiguration(DefaultContext.class)
                .withPropertyValues("axon.eventstorage.jpa.polling-interval=0");
    }

    @Nested
    class EachSourceSetsAnotherField {

        @Test
        void pooledKeepsTheFieldsOfEverySource() {
            testContext.withUserConfiguration(SharedContext.class, DisjointPooledContext.class)
                       .withPropertyValues(PREFIX + ".batch-size=3")
                       .run(context -> {
                           var configuration = pooled(context);
                           assertThat(configuration.errorHandler()).isSameAs(SHARED_HANDLER);
                           assertThat(configuration.batchSize()).isEqualTo(3);
                           assertThat(configuration.initialSegmentCount()).isEqualTo(8);
                           assertThat(configuration.tokenClaimInterval()).isEqualTo(1234L);
                           assertThat(configuration.claimExtensionThreshold()).isEqualTo(5000L);
                       });
        }

        @Test
        void processorPropertiesKeepTheOtherDefaultsOfTheType() {
            testContext.withPropertyValues("axon.eventhandling.defaults.pooled.batch-size=50",
                                           "axon.eventhandling.defaults.pooled.initial-segment-count=4",
                                           PREFIX + ".batch-size=10")
                       .run(context -> assertThat(List.of(pooled(context).batchSize(),
                                                          pooled(context).initialSegmentCount()))
                               .containsExactly(10, 4));
        }
    }

    @Nested
    class SameFieldInEverySource {

        @Test
        void pooledErrorHandlerIsTheOneOfTheDefinition() {
            testContext.withUserConfiguration(SharedContext.class, PooledContext.class)
                       .run(context -> assertThat(pooled(context).errorHandler()).isSameAs(DEFINITION_HANDLER));
        }

        @Test
        void subscribingErrorHandlerIsTheOneOfTheDefinition() {
            testContext.withUserConfiguration(SharedContext.class, SubscribingContext.class)
                       .run(context -> assertThat(subscribing(context).errorHandler()).isSameAs(DEFINITION_HANDLER));
        }

        @Test
        void beanExecutorWinsOverTheThreadCountProperty() {
            testContext.withUserConfiguration(ExecutorAndTokenContext.class)
                       .withPropertyValues(PREFIX + ".thread-count=2")
                       .run(context -> assertThat(pooled(context).workerExecutor()).isSameAs(BEAN_EXECUTOR));
        }

        @Test
        void beanInitialTokenWinsOverTheInitialTokenProperty() {
            testContext.withUserConfiguration(ExecutorAndTokenContext.class)
                       .withPropertyValues(PREFIX + ".initial-token=latest")
                       .run(context -> assertThat(pooled(context).initialToken()).isSameAs(BEAN_TOKEN));
        }

        /**
         * The Spring settings always set the {@link UnitOfWorkFactory} of the application.
         */
        @Test
        void unitOfWorkFactoryOfTheSharedBeanIsLost() {
            testContext.withUserConfiguration(SharedUnitOfWorkFactoryContext.class)
                       .run(context -> assertThat(pooled(context).unitOfWorkFactory())
                               .isNotSameAs(SharedUnitOfWorkFactoryContext.FACTORY));
        }
    }

    @Nested
    class Interceptors {

        @Test
        void pooledRunsAllOfThemInTheOrderOfTheSources() {
            testContext.withUserConfiguration(InterceptorBeanContext.class, PooledContext.class)
                       .run(context -> assertThat(interceptorCalls(context))
                               .containsExactly("interceptor bean", "customization bean", "definition"));
        }

        @Test
        void subscribingRunsAllOfThemInTheOrderOfTheSources() {
            testContext.withUserConfiguration(InterceptorBeanContext.class, SubscribingContext.class)
                       .run(context -> assertThat(interceptorCalls(context))
                               .containsExactly("interceptor bean", "customization bean", "definition"));
        }
    }

    /**
     * An extension, such as the dead letter queue of Axoniq Framework, set by a bean and by the definition.
     */
    @Nested
    class Extensions {

        @Test
        void definitionReplacesTheWholeExtensionOfTheBean() {
            testContext.withUserConfiguration(PooledContext.class)
                       .run(context -> {
                           var extension = pooled(context).extension(ProbeExtension.class);
                           assertThat(List.of(extension.setByBean, extension.setByDefinition))
                                   .containsExactly(false, true);
                       });
        }
    }

    @Nested
    class BeansThatDoNotCombine {

        @Test
        void errorHandlerAndExecutorBeansAreNotPickedUp() {
            testContext.withUserConfiguration(InfrastructureBeansContext.class)
                       .run(context -> {
                           assertThat(pooled(context).errorHandler()).isSameAs(PropagatingErrorHandler.INSTANCE);
                           assertThat(pooled(context).workerExecutor()).isNotSameAs(BEAN_EXECUTOR);
                       });
        }

        @Test
        void twoSharedCustomizationBeansFailStartup() {
            testContext.withUserConfiguration(SharedContext.class, SharedUnitOfWorkFactoryContext.class)
                       .run(context -> assertThat(context.getStartupFailure())
                               .hasStackTraceContaining("AmbiguousComponentMatchException"));
        }

        @Test
        void secondDefinitionWithTheSameNameIsIgnored() {
            testContext.withUserConfiguration(TwoDefinitionsContext.class)
                       .run(context -> assertThat(List.of(pooled(context).batchSize(),
                                                          pooled(context).initialSegmentCount()))
                               .containsExactly(20, 16));
        }
    }

    private static List<String> interceptorCalls(ApplicationContext context) throws InterruptedException {
        context.getBean(EventGateway.class).publish(null, "event").orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(context.getBean(CountDownLatch.class).await(5, TimeUnit.SECONDS)).isTrue();
        return context.getBean(Calls.class).names;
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

    private static MessageHandlerInterceptor<EventMessage> recording(Calls calls, String name) {
        return (message, context, chain) -> {
            calls.names.add(name);
            return chain.proceed(message, context);
        };
    }

    record Calls(List<String> names) {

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
        public Calls calls() {
            return new Calls(new CopyOnWriteArrayList<>());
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

    static class SharedContext {

        @Bean
        public EventProcessorCustomization shared() {
            return (configuration, processor) -> processor.errorHandler(SHARED_HANDLER);
        }
    }

    static class SharedUnitOfWorkFactoryContext {

        static final UnitOfWorkFactory FACTORY = (identifier, customization) -> {
            throw new UnsupportedOperationException();
        };

        @Bean
        public EventProcessorCustomization sharedUnitOfWorkFactory() {
            return (configuration, processor) -> processor.unitOfWorkFactory(FACTORY);
        }
    }

    static class DisjointPooledContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization segments() {
            return (configuration, processor) -> processor.initialSegmentCount(8);
        }

        @Bean
        public EventProcessorDefinition claimInterval() {
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .customized(processor -> processor.tokenClaimInterval(1234L));
        }
    }

    static class PooledContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization pooledBean(Calls calls) {
            return (configuration, processor) -> {
                processor.extend(ProbeExtension.class, () -> new ProbeExtension(true, false));
                return processor.errorHandler(BEAN_HANDLER).withInterceptor(recording(calls, "customization bean"));
            };
        }

        @Bean
        public EventProcessorDefinition pooledDefinition(Calls calls) {
            return EventProcessorDefinition
                    .pooledStreaming(PROCESSOR)
                    .assigningHandlers(handler -> true)
                    .customized(processor -> {
                        processor.extend(ProbeExtension.class, () -> new ProbeExtension(false, true));
                        return processor.errorHandler(DEFINITION_HANDLER)
                                        .withInterceptor(recording(calls, "definition"));
                    });
        }
    }

    static class SubscribingContext {

        @Bean
        public SubscribingEventProcessorModule.Customization subscribingBean(Calls calls) {
            return (configuration, processor) -> processor.errorHandler(BEAN_HANDLER)
                                                          .withInterceptor(recording(calls, "customization bean"));
        }

        @Bean
        public EventProcessorDefinition subscribingDefinition(Calls calls) {
            return EventProcessorDefinition
                    .subscribing(PROCESSOR)
                    .assigningHandlers(handler -> true)
                    .customized(processor -> processor.errorHandler(DEFINITION_HANDLER)
                                                      .withInterceptor(recording(calls, "definition")));
        }
    }

    static class InterceptorBeanContext {

        @Bean
        public MessageHandlerInterceptor<EventMessage> interceptorBean(Calls calls) {
            return recording(calls, "interceptor bean");
        }
    }

    static class ExecutorAndTokenContext {

        @Bean
        public PooledStreamingEventProcessorModule.Customization executorAndToken() {
            return (configuration, processor) -> processor.workerExecutor(() -> BEAN_EXECUTOR)
                                                          .initialToken(BEAN_TOKEN);
        }
    }

    static class InfrastructureBeansContext {

        @Bean
        public ErrorHandler errorHandler() {
            return BEAN_HANDLER;
        }

        @Bean(destroyMethod = "")
        public ScheduledExecutorService executor() {
            return BEAN_EXECUTOR;
        }
    }

    static class TwoDefinitionsContext {

        @Bean
        @Order(1)
        public EventProcessorDefinition first() {
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .customized(processor -> processor.batchSize(20));
        }

        @Bean
        @Order(2)
        public EventProcessorDefinition second() {
            return EventProcessorDefinition.pooledStreaming(PROCESSOR)
                                           .assigningHandlers(handler -> true)
                                           .customized(processor -> processor.initialSegmentCount(8));
        }
    }

    static class ProbeExtension implements ConfigurationExtension<EventProcessorConfiguration> {

        private final boolean setByBean;
        private final boolean setByDefinition;

        ProbeExtension(boolean setByBean, boolean setByDefinition) {
            this.setByBean = setByBean;
            this.setByDefinition = setByDefinition;
        }

        @Override
        public String name() {
            return "probe";
        }

        @Override
        public void validate() {
            // nothing to validate
        }

        @Override
        public void describeTo(ComponentDescriptor descriptor) {
            descriptor.describeProperty("setByBean", setByBean);
        }
    }
}
