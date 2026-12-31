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

package org.axonframework.messaging.eventhandling.processing.streaming.pooled;

import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.configuration.ConfigurationExtension;
import org.axonframework.common.infra.ComponentDescriptor;
import org.axonframework.messaging.core.EmptyApplicationContext;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.configuration.MessagingConfigurer;
import org.axonframework.messaging.core.sequencing.SequencingPolicy;
import org.axonframework.messaging.core.sequencing.SequentialPolicy;
import org.axonframework.messaging.core.unitofwork.SimpleUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.axonframework.messaging.core.unitofwork.TransactionalUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkTestUtils;
import org.axonframework.messaging.core.unitofwork.transaction.NoOpTransactionManager;
import org.axonframework.messaging.eventhandling.AsyncInMemoryStreamableEventSource;
import org.axonframework.messaging.eventhandling.EventHandlingComponent;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.axonframework.messaging.eventhandling.RecordingEventHandlingComponent;
import org.axonframework.messaging.eventhandling.SimpleEventHandlingComponent;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.configuration.EventHandlingComponentsConfigurer;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.errorhandling.ErrorHandler;
import org.axonframework.messaging.eventhandling.processing.errorhandling.PropagatingErrorHandler;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.TokenStore;
import org.axonframework.messaging.eventhandling.processing.streaming.token.store.inmemory.InMemoryTokenStore;
import org.axonframework.messaging.eventstreaming.StreamableEventSource;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Test class validating the {@link PooledStreamingEventProcessorModule} functionality and its integration with the
 * {@link MessagingConfigurer}.
 *
 * @author Mateusz Nowak
 * @since 5.0.0
 */
class PooledStreamingEventProcessorModuleTest {

    @Nested
    class ConstructionTest {

        @Test
        void shouldCreateModuleWithProcessorName() {
            // given
            String processorName = "test-processor";

            // when
            PooledStreamingEventProcessorModule module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(components -> components.declarative(
                            "component", cfg -> SimpleEventHandlingComponent.create("test")
                    ))
                    .customized((cfg, c) -> c);

            // then
            assertThat(module.name()).isEqualTo("EventProcessor[" + processorName + "]");
        }
    }

    @Nested
    class LifecycleManagementTest {

        @Test
        void registeringABuiltModuleDoesNotInvokeBuildOfASubclassAgain() {
            // given
            AtomicInteger buildInvocations = new AtomicInteger();
            var module = new PooledStreamingEventProcessorModule("test-processor") {
                @Override
                public PooledStreamingEventProcessorModule build() {
                    buildInvocations.incrementAndGet();
                    return super.build();
                }
            };
            module.eventHandlingComponents(singleTestEventHandlingComponent())
                  .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource()));
            module.build();
            var configurer = MessagingConfigurer.create();
            configurer.componentRegistry(cr -> cr.registerModule(module));

            // when
            configurer.build();

            // then
            assertThat(buildInvocations).hasValue(1);
        }

        @Test
        void moduleWithoutEventHandlingComponentsFailsNamingTheModule() {
            // given
            var module = new PooledStreamingEventProcessorModule("test-processor");
            var configurer = MessagingConfigurer.create();
            configurer.componentRegistry(cr -> cr.registerModule(module));

            // when / then
            assertThatThrownBy(configurer::build)
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining("The event handling components must be provided")
                    .hasMessageContaining("EventProcessor[test-processor]");
        }

        @Test
        void registeredOnConfigurerShouldStartAndStopProcessorWithLifecycleHooks() {
            String processorName = "test-processor";
            PooledStreamingEventProcessorModule module = minimalProcessorModule(processorName);

            var configurer = MessagingConfigurer.create();
            configurer.componentRegistry(cr -> cr.registerModule(module));
            var configuration = configurer.build();

            // when
            configuration.start();

            // then
            awaitProcessorIsStarted(configuration, processorName);

            // when
            configuration.shutdown();

            // then
            awaitProcessorIsStopped(configuration, processorName);
        }

        @Test
        void registeredOnEventProcessingShouldStartAndStopProcessorWithLifecycleHooks() {
            String processorName = "test-processor";
            PooledStreamingEventProcessorModule module = minimalProcessorModule(processorName);

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            configuration.start();

            // then
            awaitProcessorIsStarted(configuration, processorName);

            // when
            configuration.shutdown();

            // then
            awaitProcessorIsStopped(configuration, processorName);
        }
    }

    @Nested
    class EventHandlingTest {

        @Test
        void moduleRegisteredWithoutInvokingBuildHandlesEvents() {
            // given
            AsyncInMemoryStreamableEventSource eventSource = new AsyncInMemoryStreamableEventSource();
            RecordingEventHandlingComponent component = simpleRecordingTestComponent();
            var configurer = MessagingConfigurer.create();
            configurer.componentRegistry(cr -> cr.registerModule(
                    EventProcessorModule.pooledStreaming("test-processor")
                                        .eventHandlingComponents(components -> components.declarative(
                                                "component", cfg -> component
                                        ))
                                        .customized((cfg, c) -> c.eventSource(eventSource))
            ));
            var configuration = configurer.build();
            configuration.start();

            try {
                // when
                EventMessage event = EventTestUtils.asEventMessage("test-event");
                eventSource.publishMessage(event);

                // then
                await().atMost(Duration.ofSeconds(1))
                       .untilAsserted(() -> assertThat(component.handled(event)).isTrue());
            } finally {
                configuration.shutdown();
            }
        }

        @Test
        void moduleBuiltMoreThanOnceInvokesInterceptorsOncePerEvent() {
            // given
            AsyncInMemoryStreamableEventSource eventSource = new AsyncInMemoryStreamableEventSource();
            RecordingEventHandlingComponent component = simpleRecordingTestComponent();
            AtomicInteger interceptorInvocations = new AtomicInteger();
            var module = EventProcessorModule
                    .pooledStreaming("test-processor")
                    .eventHandlingComponents(components -> components.declarative("component", cfg -> component))
                    .customized((cfg, c) -> c.eventSource(eventSource)
                                             .withInterceptor((message, context, chain) -> {
                                                 interceptorInvocations.incrementAndGet();
                                                 return chain.proceed(message, context);
                                             }))
                    .build();
            var configurer = MessagingConfigurer.create();
            // the configurer builds the module again
            configurer.eventProcessing(ep -> ep.pooledStreaming(processors -> processors.processor(module)));
            var configuration = configurer.build();
            configuration.start();

            try {
                // when
                EventMessage event = EventTestUtils.asEventMessage("test-event");
                eventSource.publishMessage(event);

                // then
                await().atMost(Duration.ofSeconds(1))
                       .untilAsserted(() -> assertThat(component.handled(event)).isTrue());
                assertThat(interceptorInvocations).hasValue(1);
            } finally {
                configuration.shutdown();
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"component", "other-component"})
        void eventHandlingComponentsReplacedAfterBuildHandleEvents(String replacementName) {
            // given
            AsyncInMemoryStreamableEventSource eventSource = new AsyncInMemoryStreamableEventSource();
            RecordingEventHandlingComponent replaced = simpleRecordingTestComponent();
            RecordingEventHandlingComponent replacement = simpleRecordingTestComponent();
            var module = EventProcessorModule
                    .pooledStreaming("test-processor")
                    .eventHandlingComponents(components -> components.declarative("component", cfg -> replaced))
                    .customized((cfg, c) -> c.eventSource(eventSource))
                    .build();
            module.eventHandlingComponents(components -> components.declarative(replacementName, cfg -> replacement));
            var configurer = MessagingConfigurer.create();
            configurer.componentRegistry(cr -> cr.registerModule(module));
            var configuration = configurer.build();
            configuration.start();

            try {
                // when
                EventMessage event = EventTestUtils.asEventMessage("test-event");
                eventSource.publishMessage(event);

                // then
                await().atMost(Duration.ofSeconds(1))
                       .untilAsserted(() -> assertThat(replacement.handled(event)).isTrue());
                assertThat(replaced.recorded()).isEmpty();
            } finally {
                configuration.shutdown();
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"component", "other-component"})
        void eventHandlingComponentsReplacedBetweenTwoBuildsHandleEvents(String replacementName) {
            // given
            AsyncInMemoryStreamableEventSource eventSource = new AsyncInMemoryStreamableEventSource();
            RecordingEventHandlingComponent replaced = simpleRecordingTestComponent();
            RecordingEventHandlingComponent replacement = simpleRecordingTestComponent();
            AtomicInteger interceptorInvocations = new AtomicInteger();
            var module = EventProcessorModule
                    .pooledStreaming("test-processor")
                    .eventHandlingComponents(components -> components.declarative("component", cfg -> replaced))
                    .customized((cfg, c) -> c.eventSource(eventSource)
                                             .withInterceptor((message, context, chain) -> {
                                                 interceptorInvocations.incrementAndGet();
                                                 return chain.proceed(message, context);
                                             }))
                    .build();
            module.eventHandlingComponents(components -> components.declarative(replacementName, cfg -> replacement));
            var configurer = MessagingConfigurer.create();
            // the configurer builds the module again
            configurer.eventProcessing(ep -> ep.pooledStreaming(processors -> processors.processor(module)));
            var configuration = configurer.build();
            configuration.start();

            try {
                // when
                EventMessage event = EventTestUtils.asEventMessage("test-event");
                eventSource.publishMessage(event);

                // then
                await().atMost(Duration.ofSeconds(1))
                       .untilAsserted(() -> assertThat(replacement.handled(event)).isTrue());
                assertThat(replaced.recorded()).isEmpty();
                assertThat(interceptorInvocations).hasValue(1);
            } finally {
                configuration.shutdown();
            }
        }

        @Test
        void shouldHandleTheEventInEachEventHandlingComponent() {
            // given
            AsyncInMemoryStreamableEventSource eventSource = new AsyncInMemoryStreamableEventSource();

            var configurer = MessagingConfigurer.create();
            RecordingEventHandlingComponent component1 = simpleRecordingTestComponent();
            RecordingEventHandlingComponent component2 = simpleRecordingTestComponent();

            var component3HandledPayload = new AtomicReference<String>();
            var component3 = new Object() {
                @EventHandler
                public void handle(String event) {
                    component3HandledPayload.set(event);
                }
            };
            configurer.eventProcessing(
                    ep -> ep.pooledStreaming(
                            ps -> ps.defaults(d -> d.eventSource(eventSource))
                                    .defaultProcessor("test-processor",
                                                      components -> components.declarative(
                                                                                      "component1", cfg -> component1
                                                                              )
                                                                              .declarative(
                                                                                      "component2", cfg -> component2
                                                                              )
                                                                              .autodetected(
                                                                                      "component3", cfg -> component3
                                                                              )
                                    )
                    )
            );
            var configuration = configurer.build();
            configuration.start();

            // when
            EventMessage sampleEvent = EventTestUtils.asEventMessage("test-event");
            eventSource.publishMessage(sampleEvent);

            // then
            await().untilAsserted(() -> {
                assertThat(component1.handled(sampleEvent)).isTrue();
                assertThat(component2.handled(sampleEvent)).isTrue();
                assertThat(component3HandledPayload.get()).isEqualTo(sampleEvent.payload());
            });

            // cleanup
            configuration.shutdown();
        }
    }

    @Nested
    class InterceptorTest {

        @Test
        void registeredInterceptorsShouldBeInvoked() {
            // given...
            MessagingConfigurer configurer = MessagingConfigurer.create();
            AsyncInMemoryStreamableEventSource eventSource = new AsyncInMemoryStreamableEventSource();
            // Build a global interceptor on the configurer, a default used by both modules, and a specific interceptor per module
            AtomicInteger invokedGlobal = new AtomicInteger(0);
            AtomicInteger invokedDefault = new AtomicInteger(0);
            AtomicBoolean invokedSpecificOne = new AtomicBoolean(false);
            AtomicBoolean invokedSpecificTwo = new AtomicBoolean(false);
            MessageHandlerInterceptor<EventMessage> globalInterceptor = (event, context, chain) -> {
                invokedGlobal.incrementAndGet();
                return chain.proceed(event, context);
            };
            MessageHandlerInterceptor<EventMessage> defaultInterceptor = (event, context, chain) -> {
                invokedDefault.incrementAndGet();
                return chain.proceed(event, context);
            };
            MessageHandlerInterceptor<EventMessage> specificInterceptorOne = (event, context, chain) -> {
                invokedSpecificOne.set(true);
                return chain.proceed(event, context);
            };
            MessageHandlerInterceptor<EventMessage> specificInterceptorTwo = (event, context, chain) -> {
                invokedSpecificTwo.set(true);
                return chain.proceed(event, context);
            };
            // Construct two components, each within their own PSEP
            RecordingEventHandlingComponent componentOne = simpleRecordingTestComponent(new QualifiedName(String.class));
            PooledStreamingEventProcessorModule psepModuleOne =
                    EventProcessorModule.pooledStreaming("processor-one")
                                        .eventHandlingComponents(
                                                components -> components.declarative(
                                                        "componentOne", cfg -> componentOne
                                                )
                                        )
                                        .customized((config, psepConfig) -> psepConfig.withInterceptor(
                                                specificInterceptorOne
                                        ));
            RecordingEventHandlingComponent componentTwo = simpleRecordingTestComponent(new QualifiedName(Integer.class));
            PooledStreamingEventProcessorModule psepModuleTwo =
                    EventProcessorModule.pooledStreaming("processor-two")
                                        .eventHandlingComponents(
                                                components -> components.declarative(
                                                        "componentTwo", cfg -> componentTwo
                                                )
                                        )
                                        .customized((config, psepConfig) -> psepConfig.withInterceptor(
                                                specificInterceptorTwo
                                        ));
            // Register the global interceptor
            configurer.registerEventHandlerInterceptor(c -> globalInterceptor);
            // Register the default interceptor and attach both PSEP modules.
            configurer.eventProcessing(processingConfigurer -> processingConfigurer.pooledStreaming(
                    psepConfigurer -> psepConfigurer.defaults(
                                                            defaults -> defaults.eventSource(eventSource)
                                                                                .withInterceptor(defaultInterceptor)
                                                    )
                                                    .processor(psepModuleOne)
                                                    .processor(psepModuleTwo)
            ));

            AxonConfiguration configuration = configurer.build();
            configuration.start();

            // When publishing a String event
            EventMessage stringEvent = EventTestUtils.asEventMessage("test-event");
            eventSource.publishMessage(stringEvent);

            // Then only component one handles it
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> {
                       assertThat(componentOne.handled(stringEvent)).isTrue();
                       assertThat(componentTwo.handled(stringEvent)).isFalse();
                   });
            assertThat(invokedGlobal.get()).isEqualTo(1);
            assertThat(invokedDefault.get()).isEqualTo(1);
            assertThat(invokedSpecificOne).isTrue();
            assertThat(invokedSpecificTwo).isFalse();
            // Reset invoked interceptor flag
            invokedSpecificOne.set(false);

            // When publishing an Integer event
            EventMessage integerEvent = EventTestUtils.asEventMessage(42);
            eventSource.publishMessage(integerEvent);

            // Then only component two handles it
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> {
                       assertThat(componentOne.handled(integerEvent)).isFalse();
                       assertThat(componentTwo.handled(integerEvent)).isTrue();
                   });
            assertThat(invokedGlobal.get()).isEqualTo(2);
            assertThat(invokedDefault.get()).isEqualTo(2);
            assertThat(invokedSpecificOne).isFalse();
            assertThat(invokedSpecificTwo).isTrue();

            // Clean-up
            configuration.shutdown();
        }
    }

    @Nested
    class ModuleRegisteredComponentsTest {

        @Test
        void shouldRegisterProcessorAsComponent() {
            // given
            var processorName = "testProcessor";
            var module = minimalProcessorModule(processorName);

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var processor = processor(configuration, processorName);

            // then
            assertThat(processor).isPresent();
        }

        @Test
        void shouldRegisterTokenStoreAsComponent() {
            // given
            var processorName = "testProcessor";
            var tokenStore = new InMemoryTokenStore();
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(tokenStore));

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var registeredTokenStore =
                    configuration.getModuleConfiguration("EventProcessor[" + processorName + "]")
                                 .flatMap(m -> m.getOptionalComponent(
                                         TokenStore.class,
                                         "TokenStore[" + processorName + "]"
                                 ));

            // then
            assertThat(registeredTokenStore).isPresent();
            assertThat(registeredTokenStore.get()).isSameAs(tokenStore);
        }

        @Test
        void shouldRegisterUnitOfWorkFactoryAsComponent() {
            // given
            var processorName = "testProcessor";
            var unitOfWorkFactory = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore())
                                             .unitOfWorkFactory(unitOfWorkFactory));

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var registeredUnitOfWorkFactory =
                    configuration.getModuleConfiguration("EventProcessor[" + processorName + "]")
                                 .flatMap(m -> m.getOptionalComponent(
                                         UnitOfWorkFactory.class,
                                         "UnitOfWorkFactory[" + processorName + "]"
                                 ));

            // then
            assertThat(registeredUnitOfWorkFactory).isPresent();
            assertThat(registeredUnitOfWorkFactory.get()).isSameAs(unitOfWorkFactory);
        }

        @Test
        void shouldRegisterEventHandlingComponentsAsComponents() {
            // given
            var processorName = "testProcessor";
            var component1 = SimpleEventHandlingComponent.create("component1");
            component1.subscribe(new QualifiedName(String.class), (event, context) -> MessageStream.empty());
            var component2 = SimpleEventHandlingComponent.create("component2");
            component2.subscribe(new QualifiedName(Integer.class), (event, context) -> MessageStream.empty());
            var component3 = SimpleEventHandlingComponent.create("component3");
            component3.subscribe(new QualifiedName(Long.class), (event, context) -> MessageStream.empty());

            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(components -> components.declarative("component1", cfg -> component1)
                                                                     .declarative("component2", cfg -> component2)
                                                                     .declarative("component3", cfg -> component3))
                    .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource()));

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var registeredComponent1 =
                    configuration.getModuleConfiguration("EventProcessor[" + processorName + "]")
                                 .flatMap(m -> m.getOptionalComponent(
                                         EventHandlingComponent.class,
                                         "EventHandlingComponent[" + processorName + "][component1]"
                                 ));
            var registeredComponent2 =
                    configuration.getModuleConfiguration("EventProcessor[" + processorName + "]")
                                 .flatMap(m -> m.getOptionalComponent(
                                         EventHandlingComponent.class,
                                         "EventHandlingComponent[" + processorName + "][component2]"
                                 ));
            var registeredComponent3 =
                    configuration.getModuleConfiguration("EventProcessor[" + processorName + "]")
                                 .flatMap(m -> m.getOptionalComponent(
                                         EventHandlingComponent.class,
                                         "EventHandlingComponent[" + processorName + "][component3]"
                                 ));

            // then
            assertThat(registeredComponent1).isPresent();
            assertThat(registeredComponent2).isPresent();
            assertThat(registeredComponent3).isPresent();
        }
    }

    @Nested
    class SequencingPolicyWiringTest {

        @Test
        void configuredSequencingPolicyReplacesTheDefaultSequencingOfTheAssignedComponent() {
            // given
            String processorName = "sequencing-processor";
            String componentName = "component";
            var component = SimpleEventHandlingComponent.create(componentName);
            component.subscribe(new QualifiedName(String.class), (event, context) -> MessageStream.empty());
            EventMessage event = EventTestUtils.asEventMessage("some-event");
            Object processorWideIdentifier = "processor-wide-sequence-id";
            SequencingPolicy<EventMessage> processorWidePolicy = (e, ctx) -> Optional.of(processorWideIdentifier);

            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(components -> components.declarative(componentName, cfg -> component))
                    .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore())
                                             .sequencingPolicy(processorWidePolicy));

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var registeredComponent = registeredEventHandlingComponent(configuration, processorName, componentName);

            // then
            assertThat(registeredComponent.sequenceIdentifierFor(event, new StubProcessingContext()))
                    .isEqualTo(processorWideIdentifier);
        }

        @Test
        void configuredSequencingPolicyDoesNotReplaceAnExplicitPolicyOfTheAssignedComponent() {
            // given
            String processorName = "explicit-sequencing-processor";
            String componentName = "component";
            var component = SimpleEventHandlingComponent.create(componentName, SequentialPolicy.INSTANCE);
            component.subscribe(new QualifiedName(String.class), (event, context) -> MessageStream.empty());
            EventMessage event = EventTestUtils.asEventMessage("some-event");
            SequencingPolicy<EventMessage> processorWidePolicy = (e, ctx) -> Optional.of("processor-wide-sequence-id");

            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(components -> components.declarative(componentName, cfg -> component))
                    .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore())
                                             .sequencingPolicy(processorWidePolicy));

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var registeredComponent = registeredEventHandlingComponent(configuration, processorName, componentName);

            // then - the explicit policy of the component wins over the processor-wide policy
            assertThat(registeredComponent.sequenceIdentifierFor(event, new StubProcessingContext()))
                    .isEqualTo(SequentialPolicy.FULL_SEQUENTIAL_POLICY);
        }

        @Test
        void configuredSequencingPolicyResolvingNothingDoesNotFallBackToTheDefaultSequencing() {
            // given
            String processorName = "empty-sequencing-processor";
            String componentName = "component";
            var component = SimpleEventHandlingComponent.create(componentName);
            component.subscribe(new QualifiedName(String.class), (event, context) -> MessageStream.empty());
            EventMessage event = EventTestUtils.asEventMessage("some-event");
            SequencingPolicy<EventMessage> processorWidePolicy = (e, ctx) -> Optional.empty();

            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(components -> components.declarative(componentName, cfg -> component))
                    .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore())
                                             .sequencingPolicy(processorWidePolicy));

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var registeredComponent = registeredEventHandlingComponent(configuration, processorName, componentName);

            // then - the processor-wide policy replaced the default, so the event identifier is used
            assertThat(registeredComponent.sequenceIdentifierFor(event, new StubProcessingContext()))
                    .isEqualTo(event.identifier());
        }

        @Test
        void withoutASequencingPolicyTheAssignedComponentsOwnSequencingIsUsed() {
            // given
            String processorName = "no-sequencing-policy-processor";
            String componentName = "component";
            var component = SimpleEventHandlingComponent.create(componentName);
            component.subscribe(new QualifiedName(String.class), (event, context) -> MessageStream.empty());
            EventMessage event = EventTestUtils.asEventMessage("some-event");

            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(components -> components.declarative(componentName, cfg -> component))
                    .customized((cfg, c) -> c.eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore()));

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();

            // when
            var registeredComponent = registeredEventHandlingComponent(configuration, processorName, componentName);

            // then - the component's own sequencing decides, as no processor-wide policy is configured
            assertThat(registeredComponent.sequenceIdentifierFor(event, new StubProcessingContext()))
                    .isEqualTo(component.sequenceIdentifierFor(event, new StubProcessingContext()));
        }

        private EventHandlingComponent registeredEventHandlingComponent(
                AxonConfiguration configuration, String processorName, String componentName
        ) {
            return configuration
                    .getModuleConfiguration("EventProcessor[" + processorName + "]")
                    .flatMap(m -> m.getOptionalComponent(
                            EventHandlingComponent.class,
                            "EventHandlingComponent[" + processorName + "][" + componentName + "]"
                    ))
                    .orElseThrow();
        }
    }

    @Nested
    @DisplayName("Configuration Hierarchy: Should apply configuration customizations in order: shared -> type-specific -> instance-specific")
    class ConfigurationHierarchyTest {

        @Test
        @DisplayName("Case #1: EventProcessorModule - customized")
        void moduleCustomizedConfiguration() {
            // given
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";

            // and - shared customization
            UnitOfWorkFactory sharedUnitOfWorkFactory = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);
            ErrorHandler sharedErrorHandler = PropagatingErrorHandler.instance();
            configurer.eventProcessing(ep -> ep.defaults(d -> d.errorHandler(sharedErrorHandler)
                                                               .unitOfWorkFactory(sharedUnitOfWorkFactory)));

            // and - type-specific customization
            UnitOfWorkFactory typeUnitOfWorkFactory = aTransactionalUnitOfWork();
            AsyncInMemoryStreamableEventSource typeEventSource = new AsyncInMemoryStreamableEventSource();
            int typeSegmentCount = 8;
            configurer.eventProcessing(ep ->
                                               ep.pooledStreaming(ps -> ps.defaults(
                                                       d -> d.unitOfWorkFactory(typeUnitOfWorkFactory)
                                                             .eventSource(typeEventSource)
                                                             .initialSegmentCount(typeSegmentCount))
                                               )
            );

            // and - instance-specific customization
            int instanceSegmentCount = 4;
            TokenStore instanceTokenStore = new InMemoryTokenStore();
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((__, p) -> p.initialSegmentCount(instanceSegmentCount).tokenStore(instanceTokenStore));
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.errorHandler()).isEqualTo(sharedErrorHandler);

            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(sharedUnitOfWorkFactory);
            assertThat(processorConfig.unitOfWorkFactory()).isEqualTo(typeUnitOfWorkFactory);

            assertThat(processorConfig.eventSource()).isEqualTo(typeEventSource);

            assertThat(processorConfig.initialSegmentCount()).isNotEqualTo(typeSegmentCount);
            assertThat(processorConfig.initialSegmentCount()).isEqualTo(instanceSegmentCount);

            assertThat(processorConfig.tokenStore()).isEqualTo(instanceTokenStore);
        }

        @Test
        @DisplayName("Case #2: EventProcessorModule - customized with new configuration object")
        void moduleCustomizedWithNewConfiguration() {
            // given
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";

            // and - shared customization
            UnitOfWorkFactory sharedUnitOfWorkFactory = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);
            ErrorHandler sharedErrorHandler = PropagatingErrorHandler.instance();
            configurer.eventProcessing(ep -> ep.defaults(d -> d.errorHandler(sharedErrorHandler)
                                                               .unitOfWorkFactory(sharedUnitOfWorkFactory)));

            // and - type-specific customization
            UnitOfWorkFactory typeUnitOfWorkFactory = aTransactionalUnitOfWork();
            AsyncInMemoryStreamableEventSource typeEventSource = new AsyncInMemoryStreamableEventSource();
            int typeSegmentCount = 8;
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.defaults(
                    d -> d.unitOfWorkFactory(typeUnitOfWorkFactory)
                          .eventSource(typeEventSource)
                          .initialSegmentCount(typeSegmentCount)
            )));

            // and - instance-specific customization
            int instanceSegmentCount = 4;
            TokenStore instanceTokenStore = new InMemoryTokenStore();
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((__, p) -> new PooledStreamingEventProcessorConfiguration(
                                        new EventProcessorConfiguration(processorName, null)
                                ).eventSource(p.eventSource())
                                 .tokenStore(instanceTokenStore)
                                 .initialSegmentCount(instanceSegmentCount)
                    );
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.errorHandler()).isEqualTo(sharedErrorHandler);

            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(sharedUnitOfWorkFactory);
            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(typeUnitOfWorkFactory);

            assertThat(processorConfig.eventSource()).isEqualTo(typeEventSource);

            assertThat(processorConfig.initialSegmentCount()).isNotEqualTo(typeSegmentCount);
            assertThat(processorConfig.initialSegmentCount()).isEqualTo(instanceSegmentCount);

            assertThat(processorConfig.tokenStore()).isEqualTo(instanceTokenStore);
        }

        @Test
        @DisplayName("Case #3: EventProcessorModule - build with type specific configuration")
        void moduleWithTypeSpecificConfiguration() {
            // given
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";

            // and - shared customization
            UnitOfWorkFactory sharedUnitOfWorkFactory = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);
            ErrorHandler sharedErrorHandler = PropagatingErrorHandler.instance();
            configurer.eventProcessing(ep -> ep.defaults(d -> d.errorHandler(sharedErrorHandler)
                                                               .unitOfWorkFactory(sharedUnitOfWorkFactory)));

            // and - type-specific customization
            UnitOfWorkFactory typeUnitOfWorkFactory = aTransactionalUnitOfWork();
            AsyncInMemoryStreamableEventSource typeEventSource = new AsyncInMemoryStreamableEventSource();
            int typeSegmentCount = 8;
            configurer.eventProcessing(ep ->
                                               ep.pooledStreaming(ps -> ps.defaults(
                                                       d -> d.unitOfWorkFactory(typeUnitOfWorkFactory)
                                                             .eventSource(typeEventSource)
                                                             .initialSegmentCount(typeSegmentCount))
                                               )
            );

            // and - instance-specific customization
            configurer.eventProcessing(ep -> ep.pooledStreaming(
                                               ps -> ps.processor(
                                                       processorName,
                                                       p -> p.eventHandlingComponents(c -> c.declarative(
                                                                     "simpleRecordingTestComponent",
                                                                     cfg -> simpleRecordingTestComponent()
                                                             ))
                                                             .notCustomized()
                                               )
                                       )
            );

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.errorHandler()).isEqualTo(sharedErrorHandler);
            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(sharedUnitOfWorkFactory);
            assertThat(processorConfig.unitOfWorkFactory()).isEqualTo(typeUnitOfWorkFactory);
            assertThat(processorConfig.eventSource()).isEqualTo(typeEventSource);
            assertThat(processorConfig.initialSegmentCount()).isEqualTo(typeSegmentCount);
        }

        @Test
        @DisplayName("Case #4: EventProcessorModule - globally registered event source")
        void moduleWithGlobalEventSource() {
            // given
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";

            AsyncInMemoryStreamableEventSource globalEventSource = new AsyncInMemoryStreamableEventSource();
            configurer.componentRegistry(cr -> cr.registerComponent(StreamableEventSource.class,
                                                                    cfg -> globalEventSource));

            // and
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .notCustomized();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.eventSource()).isEqualTo(globalEventSource);
        }

        @Test
        @DisplayName("Case #5: EventProcessing defaults do not override global components")
        void defaultsDoNotOverrideGlobalComponents() {
            // given
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";

            AsyncInMemoryStreamableEventSource globalEventSource = new AsyncInMemoryStreamableEventSource();
            configurer.componentRegistry(cr -> cr.registerComponent(StreamableEventSource.class,
                                                                    cfg -> globalEventSource));

            // and - type-specific customization
            AsyncInMemoryStreamableEventSource typeEventSource = new AsyncInMemoryStreamableEventSource();
            configurer.eventProcessing(ep ->
                                               ep.pooledStreaming(ps -> ps.defaults((cfg, d) -> d.eventSource(
                                                       typeEventSource)))
            );

            // and
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((axonConfig, customization) -> customization.eventSource(axonConfig.getComponent(
                            StreamableEventSource.class)));
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.eventSource()).isNotEqualTo(typeEventSource);
            assertThat(processorConfig.eventSource()).isEqualTo(globalEventSource);
        }

        @Test
        @DisplayName("Case #6: EventProcessing defaults do not register components on the MessagingConfigurer level")
        void defaultsDoNotRegisterGlobalComponents() {
            // given
            var configurer = MessagingConfigurer.create();

            // and
            AsyncInMemoryStreamableEventSource typeEventSource = new AsyncInMemoryStreamableEventSource();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.defaults(d -> d.eventSource(typeEventSource)))
            );

            // when
            var configuration = configurer.build();

            // then
            var eventSource = configuration.getOptionalComponent(StreamableEventSource.class);
            assertThat(eventSource).isNotPresent();
        }

        @DisplayName("Case #7: PooledStreamingEventProcessorModule - Custom executor factories")
        @Test
        void shouldUseCustomExecutorsWhenConfigured() {
            // given
            String processorName = "test-processor";
            AsyncInMemoryStreamableEventSource eventSource = new AsyncInMemoryStreamableEventSource();
            var component = SimpleEventHandlingComponent.create("test");
            var customCoordinator = new AtomicReference<ScheduledExecutorService>();
            var customWorker = new AtomicReference<ScheduledExecutorService>();

            //  when
            PooledStreamingEventProcessorModule module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents((components) -> components.declarative("component", cfg -> component))
                    .customized((cfg, processorConfig) -> processorConfig
                            .coordinatorExecutor(customCoordinator.updateAndGet(e -> Executors.newScheduledThreadPool(1)))
                            .workerExecutor(customWorker.updateAndGet(e -> Executors.newScheduledThreadPool(2))));

            // then
            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps
                    .defaults(d -> d.eventSource(eventSource))
                    .processor(module)));
            var configuration = configurer.build();

            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(customCoordinator.get()).isNotNull();
            assertThat(customWorker.get()).isNotNull();
        }
    }

    @Nested
    class MissingHardRequirementsValidationTest {

        @Test
        void constructingProcessorWithoutEventSourceReportsProcessorNameAndRemedies() {
            // given
            String processorName = "no-source-processor";
            var configurationWithoutSource = new PooledStreamingEventProcessorConfiguration(
                    new EventProcessorConfiguration(processorName, null)
            );

            // when / then
            assertThatThrownBy(() -> new PooledStreamingEventProcessor(processorName,
                                                                       List.of(),
                                                                       configurationWithoutSource))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining("event processor '" + processorName + "'")
                    .hasMessageContaining("StreamableEventSource");
        }

        @Test
        void constructingProcessorWithoutTokenStoreReportsProcessorNameAndRemedies() {
            // given
            String processorName = "no-token-store-processor";
            var configurationWithoutTokenStore = new PooledStreamingEventProcessorConfiguration(
                    new EventProcessorConfiguration(processorName, null)
            ).eventSource(new AsyncInMemoryStreamableEventSource());

            // when / then
            assertThatThrownBy(() -> new PooledStreamingEventProcessor(processorName,
                                                                       List.of(),
                                                                       configurationWithoutTokenStore))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining("event processor '" + processorName + "'")
                    .hasMessageContaining("TokenStore");
        }
    }

    @Nested
    class DeclarativeHandlerFailure {

        @Test
        void throwingHandlerStillBlocksLaterEventsOfItsSequenceWhileOtherSequencesContinue() {
            sequenceOrderStaysIntactWhenFirstAttemptOfA1Fails(
                    () -> {
                        throw new IllegalStateException("boom");
                    }
            );
        }

        @Test
        void handlerReturningFailedStreamStillBlocksLaterEventsOfItsSequenceWhileOtherSequencesContinue() {
            sequenceOrderStaysIntactWhenFirstAttemptOfA1Fails(
                    () -> MessageStream.failed(new IllegalStateException("boom"))
            );
        }

        @Test
        void siblingHandlerOfTheSameEventRunsAgainOnRetryAfterAnotherHandlerThrows() {
            // given
            var firstAttempt = new AtomicBoolean(true);
            var siblingHandled = new CopyOnWriteArrayList<String>();
            var component = SimpleEventHandlingComponent.create("component");
            component.subscribe(new QualifiedName(String.class), (event, context) -> {
                if (firstAttempt.getAndSet(false)) {
                    throw new IllegalStateException("boom");
                }
                return MessageStream.empty();
            });
            component.subscribe(new QualifiedName(String.class), (event, context) -> {
                siblingHandled.add(event.payloadAs(String.class));
                return MessageStream.empty();
            });
            var eventSource = new AsyncInMemoryStreamableEventSource(false, false);
            var configuration = startedConfiguration(eventSource, component, null);

            try {
                // when
                eventSource.publishMessage(EventTestUtils.asEventMessage("A1"));

                // then
                await().atMost(Duration.ofSeconds(10)).untilAsserted(
                        () -> assertThat(siblingHandled).containsExactly("A1", "A1")
                );
            } finally {
                configuration.shutdown();
            }
        }

        private void sequenceOrderStaysIntactWhenFirstAttemptOfA1Fails(
                Supplier<MessageStream.Empty<Message>> failure
        ) {
            // given
            var firstAttemptOfA1 = new AtomicBoolean(true);
            var handled = new CopyOnWriteArrayList<String>();
            var component = SimpleEventHandlingComponent.create("component");
            component.subscribe(new QualifiedName(String.class), (event, context) -> {
                String payload = event.payloadAs(String.class);
                if (payload.equals("A1") && firstAttemptOfA1.getAndSet(false)) {
                    return failure.get();
                }
                if (payload.equals("A1")) {
                    await().atMost(Duration.ofSeconds(10)).until(() -> handled.contains("B1"));
                }
                handled.add(payload);
                return MessageStream.empty();
            });
            var eventSource = new AsyncInMemoryStreamableEventSource(false, false);
            SequencingPolicy<EventMessage> bySequenceLetter =
                    (event, context) -> Optional.of(event.payloadAs(String.class).substring(0, 1));
            var configuration = startedConfiguration(eventSource, component, bySequenceLetter);

            try {
                // when
                eventSource.publishMessage(EventTestUtils.asEventMessage("A1"));
                eventSource.publishMessage(EventTestUtils.asEventMessage("A2"));
                eventSource.publishMessage(EventTestUtils.asEventMessage("B1"));

                // then
                await().atMost(Duration.ofSeconds(10)).untilAsserted(
                        () -> assertThat(handled).containsExactly("B1", "A1", "A2")
                );
            } finally {
                configuration.shutdown();
            }
        }

        private static AxonConfiguration startedConfiguration(
                AsyncInMemoryStreamableEventSource eventSource,
                EventHandlingComponent component,
                @Nullable SequencingPolicy<EventMessage> sequencingPolicy
        ) {
            var module = EventProcessorModule
                    .pooledStreaming("failure-ordering-processor")
                    .eventHandlingComponents(components -> components.declarative("component", cfg -> component))
                    .customized((cfg, c) -> {
                        c.eventSource(eventSource).tokenStore(new InMemoryTokenStore()).tokenClaimInterval(50);
                        return sequencingPolicy == null ? c : c.sequencingPolicy(sequencingPolicy);
                    });
            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));
            var configuration = configurer.build();
            configuration.start();
            return configuration;
        }
    }

    private static RecordingEventHandlingComponent simpleRecordingTestComponent() {
        return simpleRecordingTestComponent(new QualifiedName(String.class));
    }

    private static RecordingEventHandlingComponent simpleRecordingTestComponent(
            @NonNull QualifiedName supportedEventName
    ) {
        return new RecordingEventHandlingComponent(
                SimpleEventHandlingComponent.create("test")
                                            .subscribe(supportedEventName, (e, c) -> MessageStream.empty())
        );
    }

    private PooledStreamingEventProcessorModule minimalProcessorModule(String processorName) {
        return EventProcessorModule
                .pooledStreaming(processorName)
                .eventHandlingComponents(singleTestEventHandlingComponent())
                .customized((cfg, c) -> c.eventSource(cfg.getOptionalComponent(StreamableEventSource.class)
                                                         .orElse(new AsyncInMemoryStreamableEventSource())));
    }

    @Nested
    class RepeatedCustomizationTest {

        @Test
        void customizationsCompoundInRegistrationOrder() {
            // given - two customizations, as an integration and the application it serves would each register one
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";
            var unitOfWorkFactory = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((cfg, c) -> c.enableCoordinatorClaimExtension().batchSize(5))
                    .customized((cfg, c) -> c.batchSize(10)
                                             .eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore())
                                             .unitOfWorkFactory(unitOfWorkFactory));
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));

            // when
            var configuration = configurer.build();

            // then - what only the first one set is retained, and the last one wins the property both set
            var processorConfig = configurationOf(processor(configuration, processorName).orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.coordinatorExtendsClaims()).isTrue();
            assertThat(processorConfig.batchSize()).isEqualTo(10);
        }
    }

    @Nested
    class CoordinatorClaimExtensionTest {

        @Test
        void coordinatorClaimExtensionReachesTheProcessorConfiguration() {
            // given - the flag is set halfway a customization chain that ends on another setting
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";
            var unitOfWorkFactory = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((cfg, c) -> c.initialSegmentCount(4)
                                             .batchSize(10)
                                             .enableCoordinatorClaimExtension()
                                             .eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore())
                                             .unitOfWorkFactory(unitOfWorkFactory));
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));

            // when
            var configuration = configurer.build();

            // then - the setting survives every step between the customization and the built processor
            var processorConfig = configurationOf(processor(configuration, processorName).orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.coordinatorExtendsClaims()).isTrue();
            assertThat(processorConfig.batchSize()).isEqualTo(10);
        }

        @Test
        void coordinatorClaimExtensionSurvivesAnExtensionRegisteredAfterIt() {
            // given - the customization ends on extend(), whose return value becomes the processor configuration
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";
            var unitOfWorkFactory = new SimpleUnitOfWorkFactory(EmptyApplicationContext.INSTANCE);
            var module = EventProcessorModule
                    .pooledStreaming(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((cfg, c) -> c.enableCoordinatorClaimExtension()
                                             .eventSource(new AsyncInMemoryStreamableEventSource())
                                             .tokenStore(new InMemoryTokenStore())
                                             .unitOfWorkFactory(unitOfWorkFactory)
                                             .extend(TestConfigurationExtension.class,
                                                     TestConfigurationExtension::new));
            configurer.eventProcessing(ep -> ep.pooledStreaming(ps -> ps.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processorConfig = configurationOf(processor(configuration, processorName).orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.coordinatorExtendsClaims()).isTrue();
            assertThat(processorConfig.extension(TestConfigurationExtension.class)).isNotNull();
        }
    }

    private static class TestConfigurationExtension
            implements ConfigurationExtension<PooledStreamingEventProcessorConfiguration> {

        @Override
        public String name() {
            return "test-extension";
        }

        @Override
        public void validate() {
            // nothing to validate
        }

        @Override
        public void describeTo(@NonNull ComponentDescriptor descriptor) {
            descriptor.describeProperty("name", name());
        }
    }

    private @NonNull
    static Function<EventHandlingComponentsConfigurer.RequiredComponentPhase, EventHandlingComponentsConfigurer.CompletePhase> singleTestEventHandlingComponent() {
        var eventHandlingComponent = SimpleEventHandlingComponent.create("test");
        eventHandlingComponent.subscribe(new QualifiedName(String.class), (event, context) -> MessageStream.empty());
        return (components) -> components.declarative("eventHandlingComponent", cfg -> eventHandlingComponent);
    }

    private static void awaitProcessorIsStopped(AxonConfiguration configuration, String processorName) {
        await().atMost(Duration.ofSeconds(1))
               .untilAsserted(() -> processor(configuration,
                                              processorName).ifPresent(p -> assertThat(p.isRunning()).isFalse()));
    }

    private static void awaitProcessorIsStarted(AxonConfiguration configuration, String processorName) {
        await().atMost(Duration.ofSeconds(1))
               .untilAsserted(() -> assertThat(processor(configuration, processorName))
                       .hasValueSatisfying(p -> assertThat(p.isRunning()).isTrue()));
    }

    private @NonNull
    static Optional<PooledStreamingEventProcessor> processor(
            AxonConfiguration configuration,
            String processorName
    ) {
        return configuration.getModuleConfiguration("EventProcessor[" + processorName + "]")
                            .flatMap(m -> m.getOptionalComponent(StreamingEventProcessor.class, processorName))
                            .filter(PooledStreamingEventProcessor.class::isInstance)
                            .map(PooledStreamingEventProcessor.class::cast);
    }

    @Nullable
    private static PooledStreamingEventProcessorConfiguration configurationOf(PooledStreamingEventProcessor processor) {
        return Optional.ofNullable(processor).map(p -> {
            try {
                var field = p.getClass().getDeclaredField("configuration");
                field.setAccessible(true);
                return (PooledStreamingEventProcessorConfiguration) field.get(p);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).orElse(null);
    }

    static @NonNull TransactionalUnitOfWorkFactory aTransactionalUnitOfWork() {
        return UnitOfWorkTestUtils.transactionalUnitOfWorkFactory(new NoOpTransactionManager());
    }
}
