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

package org.axonframework.messaging.eventhandling.processing.subscribing;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.axonframework.common.AxonConfigurationException;
import org.axonframework.common.FutureUtils;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.common.configuration.DefaultComponentRegistry;
import org.axonframework.common.configuration.StubLifecycleRegistry;
import org.axonframework.conversion.jackson.JacksonConverter;
import org.axonframework.messaging.core.ConfigurationApplicationContext;
import org.axonframework.messaging.core.EmptyApplicationContext;
import org.axonframework.messaging.core.MessageHandlerInterceptor;
import org.axonframework.messaging.core.MessageStream;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.SubscribableEventSource;
import org.axonframework.messaging.core.configuration.MessagingConfigurer;
import org.axonframework.messaging.core.unitofwork.SimpleUnitOfWorkFactory;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.EventTestUtils;
import org.axonframework.messaging.eventhandling.RecordingEventHandlingComponent;
import org.axonframework.messaging.eventhandling.SimpleEventBus;
import org.axonframework.messaging.eventhandling.SimpleEventHandlingComponent;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.configuration.EventHandlingComponentsConfigurer;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorConfiguration;
import org.axonframework.messaging.eventhandling.configuration.EventProcessorModule;
import org.axonframework.messaging.eventhandling.processing.EventProcessor;
import org.axonframework.messaging.eventhandling.conversion.DelegatingEventConverter;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.axonframework.messaging.eventhandling.processing.errorhandling.ErrorHandler;
import org.axonframework.messaging.eventhandling.processing.errorhandling.PropagatingErrorHandler;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Test class validating the {@link SubscribingEventProcessorModule} functionality and its integration with the
 * {@link MessagingConfigurer}.
 *
 * @author Mateusz Nowak
 * @since 5.0.0
 */
class SubscribingEventProcessorModuleTest {

    @Nested
    class ConstructionTest {

        @Test
        void shouldCreateModuleWithProcessorName() {
            // given
            String processorName = "test-processor";

            // when
            SubscribingEventProcessorModule module = EventProcessorModule
                    .subscribing(processorName)
                    .eventHandlingComponents(components -> components.declarative("component",
                                                                                  cfg -> SimpleEventHandlingComponent.create(
                                                                                          "test")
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
            var module = new SubscribingEventProcessorModule("test-processor") {
                @Override
                public SubscribingEventProcessorModule build() {
                    buildInvocations.incrementAndGet();
                    return super.build();
                }
            };
            module.eventHandlingComponents(singleTestEventHandlingComponent())
                  .customized((cfg, c) -> c.eventSource(new SimpleEventBus()));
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
            var module = new SubscribingEventProcessorModule("test-processor");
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
            SubscribingEventProcessorModule module = minimalProcessorModule(processorName);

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
            SubscribingEventProcessorModule module = minimalProcessorModule(processorName);

            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(module)));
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
            SimpleEventBus eventSource = new SimpleEventBus();
            RecordingEventHandlingComponent component = simpleRecordingTestComponent();
            var configurer = MessagingConfigurer.create();
            configurer.componentRegistry(cr -> cr.registerModule(
                    EventProcessorModule.subscribing("test-processor")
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
                FutureUtils.joinAndUnwrap(eventSource.publish(null, event));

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
            SimpleEventBus eventSource = new SimpleEventBus();
            RecordingEventHandlingComponent component = simpleRecordingTestComponent();
            AtomicInteger interceptorInvocations = new AtomicInteger();
            var module = EventProcessorModule
                    .subscribing("test-processor")
                    .eventHandlingComponents(components -> components.declarative("component", cfg -> component))
                    .customized((cfg, c) -> c.eventSource(eventSource)
                                             .withInterceptor((message, context, chain) -> {
                                                 interceptorInvocations.incrementAndGet();
                                                 return chain.proceed(message, context);
                                             }))
                    .build();
            var configurer = MessagingConfigurer.create();
            // the configurer builds the module again
            configurer.eventProcessing(ep -> ep.subscribing(processors -> processors.processor(module)));
            var configuration = configurer.build();
            configuration.start();

            try {
                // when
                EventMessage event = EventTestUtils.asEventMessage("test-event");
                FutureUtils.joinAndUnwrap(eventSource.publish(null, event));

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
            SimpleEventBus eventSource = new SimpleEventBus();
            RecordingEventHandlingComponent replaced = simpleRecordingTestComponent();
            RecordingEventHandlingComponent replacement = simpleRecordingTestComponent();
            var module = EventProcessorModule
                    .subscribing("test-processor")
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
                FutureUtils.joinAndUnwrap(eventSource.publish(null, event));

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
            SimpleEventBus eventSource = new SimpleEventBus();
            RecordingEventHandlingComponent replaced = simpleRecordingTestComponent();
            RecordingEventHandlingComponent replacement = simpleRecordingTestComponent();
            AtomicInteger interceptorInvocations = new AtomicInteger();
            var module = EventProcessorModule
                    .subscribing("test-processor")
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
            configurer.eventProcessing(ep -> ep.subscribing(processors -> processors.processor(module)));
            var configuration = configurer.build();
            configuration.start();

            try {
                // when
                EventMessage event = EventTestUtils.asEventMessage("test-event");
                FutureUtils.joinAndUnwrap(eventSource.publish(null, event));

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
        void shouldHandleTheEventInEachEventHandlingComponentIfPublishProcessingContextIsNull() {
            // given
            SimpleEventBus eventBus = new SimpleEventBus();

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
                    ep -> ep.subscribing(
                            sp -> sp.defaults(d -> d.eventSource(eventBus))
                                    .defaultProcessor("test-processor",
                                                      components -> components.declarative("component1",
                                                                                           cfg -> component1)
                                                                              .declarative("component2",
                                                                                           cfg -> component2)
                                                                              .autodetected("component3",
                                                                                            cfg -> component3)
                                    )
                    )
            );
            var configuration = configurer.build();
            configuration.start();

            // when
            EventMessage sampleEvent = EventTestUtils.asEventMessage("test-event");
            FutureUtils.joinAndUnwrap(eventBus.publish(null, sampleEvent));

            // then
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> assertThat(component1.handled(sampleEvent)).isTrue());
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> assertThat(component2.handled(sampleEvent)).isTrue());
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> assertThat(component3HandledPayload.get()).isEqualTo(sampleEvent.payload()));

            // cleanup
            configuration.shutdown();
        }

        @Test
        void shouldHandleTheEventInEachEventHandlingComponentIfPublishProcessingContextIsNotNull() {
            // given
            SimpleEventBus eventBus = new SimpleEventBus();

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
                    ep -> ep.subscribing(
                            sp -> sp.defaults(d -> d.eventSource(eventBus))
                                    .defaultProcessor("test-processor",
                                                      components -> components.declarative("component1",
                                                                                           cfg -> component1)
                                                                              .declarative("component2",
                                                                                           cfg -> component2)
                                                                              .autodetected("component3",
                                                                                            cfg -> component3)
                                    )
                    )
            );
            var configuration = configurer.build();
            configuration.start();

            // when
            EventMessage sampleEvent = EventTestUtils.asEventMessage("test-event");
            FutureUtils.joinAndUnwrap(
                    aUnitOfWorkFactory()
                            .create()
                            .executeWithResult(ctx -> eventBus.publish(ctx, sampleEvent))
            );

            // then
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> assertThat(component1.handled(sampleEvent)).isTrue());
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> assertThat(component2.handled(sampleEvent)).isTrue());
            await().atMost(Duration.ofMillis(500))
                   .untilAsserted(() -> assertThat(component3HandledPayload.get()).isEqualTo(sampleEvent.payload()));

            // cleanup
            configuration.shutdown();
        }

        @Test
        void handlerFailurePropagatesToPublisherWhenPublishProcessingContextIsNull() {
            // given
            SimpleEventBus eventBus = new SimpleEventBus();
            RuntimeException handlerFailure = new RuntimeException("handler failed");
            var failingComponent = new Object() {
                @EventHandler
                public void handle(String event) {
                    throw handlerFailure;
                }
            };
            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(
                    processingConfigurer -> processingConfigurer.subscribing(
                            subscribingEventProcessorsConfigurer ->
                                    subscribingEventProcessorsConfigurer
                                            .defaults(subscribingEventProcessorCfg -> subscribingEventProcessorCfg.eventSource(
                                                    eventBus))
                                            .defaultProcessor("test-processor",
                                                              components -> components.autodetected("failing",
                                                                                                    cfg -> failingComponent)
                                            )
                    )
            );
            var configuration = configurer.build();
            configuration.start();

            // when
            EventMessage sampleEvent = EventTestUtils.asEventMessage("test-event");
            CompletableFuture<Void> publishResult = eventBus.publish(null, sampleEvent);

            // then - the publisher observes the handler failure through the publication future
            assertThatThrownBy(() -> FutureUtils.joinAndUnwrap(publishResult)).isSameAs(handlerFailure);

            // cleanup
            configuration.shutdown();
        }

        @Test
        void declarativeHandlerThatThrowsFailsPublishWithoutInterceptorsOrExceptionHandler() {
            // given
            SimpleEventBus eventBus = new SimpleEventBus();
            RuntimeException handlerFailure = new RuntimeException("handler failed");
            var throwingComponent = SimpleEventHandlingComponent.create("throwing");
            throwingComponent.subscribe(new QualifiedName(String.class), (e, c) -> {
                throw handlerFailure;
            });
            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(ep -> ep.subscribing(
                    sp -> sp.defaults(d -> d.eventSource(eventBus))
                            .defaultProcessor("test-processor",
                                              cs -> cs.declarative("throwing", cfg -> throwingComponent))
            ));
            var configuration = configurer.build();
            configuration.start();

            // when
            CompletableFuture<Void> publishResult =
                    eventBus.publish(null, EventTestUtils.asEventMessage("test-event"));

            // then
            assertThatThrownBy(() -> FutureUtils.joinAndUnwrap(publishResult)).isSameAs(handlerFailure);

            // cleanup
            configuration.shutdown();
        }

        @Test
        void handlerFailureFailsThePublishingUnitOfWorkWhenPublishProcessingContextIsNotNull() {
            // given
            SimpleEventBus eventBus = new SimpleEventBus();
            RuntimeException handlerFailure = new RuntimeException("handler failed");
            var failingComponent = new Object() {
                @EventHandler
                public void handle(String event) {
                    throw handlerFailure;
                }
            };
            var configurer = MessagingConfigurer.create();
            configurer.eventProcessing(
                    eventProcessingConfigurer -> eventProcessingConfigurer.subscribing(
                            subscribingEventProcessorsConfigurer ->
                                    subscribingEventProcessorsConfigurer
                                            .defaults(subscribingEventProcessorCfg -> subscribingEventProcessorCfg.eventSource(eventBus))
                                            .defaultProcessor("test-processor",
                                                              components -> components.autodetected("failing",
                                                                                                    cfg -> failingComponent)
                                            )
                    )
            );
            var configuration = configurer.build();
            configuration.start();

            // when
            EventMessage sampleEvent = EventTestUtils.asEventMessage("test-event");
            CompletableFuture<Void> publishResult = aUnitOfWorkFactory()
                    .create()
                    .executeWithResult(ctx -> eventBus.publish(ctx, sampleEvent));

            // then - the failure surfaces to the publisher when the publishing unit of work commits
            assertThatThrownBy(() -> FutureUtils.joinAndUnwrap(publishResult)).isSameAs(handlerFailure);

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
            SimpleEventBus eventBus = new SimpleEventBus();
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
            SubscribingEventProcessorModule sepModuleOne =
                    EventProcessorModule.subscribing("processor-one")
                                        .eventHandlingComponents(
                                                components -> components.declarative("componentOne",
                                                                                     cfg -> componentOne)
                                        )
                                        .customized((config, psepConfig) -> psepConfig.withInterceptor(
                                                specificInterceptorOne
                                        ));
            RecordingEventHandlingComponent componentTwo = simpleRecordingTestComponent(new QualifiedName(Integer.class));
            SubscribingEventProcessorModule sepModuleTwo =
                    EventProcessorModule.subscribing("processor-two")
                                        .eventHandlingComponents(
                                                components -> components.declarative("componentTwo",
                                                                                     cfg -> componentTwo)
                                        )
                                        .customized((config, psepConfig) -> psepConfig.withInterceptor(
                                                specificInterceptorTwo
                                        ));
            // Register the global interceptor
            configurer.registerEventHandlerInterceptor(c -> globalInterceptor);
            // Register the default interceptor and attach both PSEP modules.
            configurer.eventProcessing(processingConfigurer -> processingConfigurer.subscribing(
                    sepConfigurer -> sepConfigurer.defaults(defaults -> defaults.eventSource(eventBus)
                                                                                .withInterceptor(defaultInterceptor))
                                                  .processor(sepModuleOne)
                                                  .processor(sepModuleTwo)
            ));

            AxonConfiguration configuration = configurer.build();
            configuration.start();

            // When publishing a String event
            EventMessage stringEvent = EventTestUtils.asEventMessage("test-event");
            FutureUtils.joinAndUnwrap(eventBus.publish(null, stringEvent));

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
            FutureUtils.joinAndUnwrap(eventBus.publish(null, integerEvent));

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
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(module)));
            var configuration = configurer.build();

            // when
            var processor = processor(configuration, processorName);

            // then
            assertThat(processor).isPresent();
        }
    }

    @Nested
    class RepeatedCustomizationTest {

        @Test
        void customizationsCompoundInRegistrationOrder() {
            // given - two customizations, as an integration and the application it serves would each register one
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";
            ErrorHandler firstErrorHandler = exception -> {
            };
            ErrorHandler secondErrorHandler = exception -> {
            };
            SimpleEventBus eventSource = new SimpleEventBus();
            var module = EventProcessorModule
                    .subscribing(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((cfg, c) -> c.errorHandler(firstErrorHandler).eventSource(eventSource))
                    .customized((cfg, c) -> c.errorHandler(secondErrorHandler));
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(module)));

            // when
            var configuration = configurer.build();

            // then - what only the first one set is retained, and the last one wins the property both set
            var processorConfig = configurationOf(processor(configuration, processorName).orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.eventSource()).isEqualTo(eventSource);
            assertThat(processorConfig.errorHandler()).isEqualTo(secondErrorHandler);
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
            UnitOfWorkFactory typeUnitOfWorkFactory = aUnitOfWorkFactory();
            SimpleEventBus typeMessageSource = new SimpleEventBus();
            ErrorHandler typeErrorHandler = exception -> {
            };
            configurer.eventProcessing(ep ->
                                               ep.subscribing(sp -> sp.defaults(
                                                       d -> d.unitOfWorkFactory(typeUnitOfWorkFactory)
                                                             .eventSource(typeMessageSource)
                                                             .errorHandler(typeErrorHandler))
                                               )
            );

            // and - instance-specific customization
            ErrorHandler instanceErrorHandler = exception -> {
            };
            var module = EventProcessorModule
                    .subscribing(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((__, p) -> p.errorHandler(instanceErrorHandler));
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();

            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(sharedUnitOfWorkFactory);
            assertThat(processorConfig.unitOfWorkFactory()).isEqualTo(typeUnitOfWorkFactory);

            assertThat(processorConfig.eventSource()).isEqualTo(typeMessageSource);

            assertThat(processorConfig.errorHandler()).isNotEqualTo(typeErrorHandler);
            assertThat(processorConfig.errorHandler()).isEqualTo(instanceErrorHandler);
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
            UnitOfWorkFactory typeUnitOfWorkFactory = aUnitOfWorkFactory();
            SimpleEventBus typeMessageSource = new SimpleEventBus();
            ErrorHandler typeErrorHandler = exception -> {
            };
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.defaults(
                    d -> d.unitOfWorkFactory(typeUnitOfWorkFactory)
                          .eventSource(typeMessageSource)
                          .errorHandler(typeErrorHandler))
            ));

            // and - instance-specific customization
            ErrorHandler instanceErrorHandler = exception -> {
            };
            var module = EventProcessorModule
                    .subscribing(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((__, p) -> new SubscribingEventProcessorConfiguration(
                                        new EventProcessorConfiguration(processorName, null)
                                ).eventSource(p.eventSource())
                                 .errorHandler(instanceErrorHandler)
                    );
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();

            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(sharedUnitOfWorkFactory);
            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(typeUnitOfWorkFactory);

            assertThat(processorConfig.eventSource()).isEqualTo(typeMessageSource);

            assertThat(processorConfig.errorHandler()).isNotEqualTo(typeErrorHandler);
            assertThat(processorConfig.errorHandler()).isEqualTo(instanceErrorHandler);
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
            UnitOfWorkFactory typeUnitOfWorkFactory = aUnitOfWorkFactory();
            SimpleEventBus typeMessageSource = new SimpleEventBus();
            ErrorHandler typeErrorHandler = exception -> {
            };
            configurer.eventProcessing(ep ->
                                               ep.subscribing(sp -> sp.defaults(
                                                                      d -> d.unitOfWorkFactory(typeUnitOfWorkFactory)
                                                                            .eventSource(typeMessageSource)
                                                                            .errorHandler(typeErrorHandler)
                                                              )
                                               )
            );

            // and - instance-specific customization
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(processorName,
                                                                               p -> p.eventHandlingComponents(c -> c.declarative(
                                                                                             "simpleRecordingTestComponent",
                                                                                             cfg -> simpleRecordingTestComponent()))
                                                                                     .notCustomized())));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.unitOfWorkFactory()).isNotEqualTo(sharedUnitOfWorkFactory);
            assertThat(processorConfig.unitOfWorkFactory()).isEqualTo(typeUnitOfWorkFactory);
            assertThat(processorConfig.eventSource()).isEqualTo(typeMessageSource);
            assertThat(processorConfig.errorHandler()).isEqualTo(typeErrorHandler);
        }

        @Test
        @DisplayName("Case #4: EventProcessorModule - globally registered message source")
        void moduleWithGlobalMessageSource() {
            // given
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";

            SimpleEventBus globalMessageSource = new SimpleEventBus();
            configurer.componentRegistry(cr -> cr.registerComponent(SubscribableEventSource.class,
                                                                    cfg -> globalMessageSource));

            // and
            var module = EventProcessorModule
                    .subscribing(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .notCustomized();
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.eventSource()).isEqualTo(globalMessageSource);
        }

        @Test
        @DisplayName("Case #5: EventProcessing defaults do not override global components")
        void defaultsDoNotOverrideGlobalComponents() {
            // given
            var configurer = MessagingConfigurer.create();
            var processorName = "testProcessor";

            SimpleEventBus globalMessageSource = new SimpleEventBus();
            configurer.componentRegistry(cr -> cr.registerComponent(SubscribableEventSource.class,
                                                                    cfg -> globalMessageSource));

            // and - type-specific customization
            SimpleEventBus typeMessageSource = new SimpleEventBus();
            configurer.eventProcessing(ep -> ep.subscribing(
                                               sp -> sp.defaults((cfg, d) -> d.eventSource(typeMessageSource))
                                       )
            );

            // and
            var module = EventProcessorModule
                    .subscribing(processorName)
                    .eventHandlingComponents(singleTestEventHandlingComponent())
                    .customized((axonConfig, customization) -> customization.eventSource(
                            axonConfig.getComponent(SubscribableEventSource.class))
                    );
            configurer.eventProcessing(ep -> ep.subscribing(sp -> sp.processor(module)));

            // when
            var configuration = configurer.build();

            // then
            var processor = processor(configuration, processorName);
            assertThat(processor).isPresent();

            // then
            var processorConfig = configurationOf(processor.orElse(null));
            assertThat(processorConfig).isNotNull();
            assertThat(processorConfig.eventSource()).isNotEqualTo(typeMessageSource);
            assertThat(processorConfig.eventSource()).isEqualTo(globalMessageSource);
        }

        @Test
        @DisplayName("Case #6: EventProcessing defaults do not register components on the MessagingConfigurer level")
        void defaultsDoNotRegisterGlobalComponents() {
            // given
            var configurer = MessagingConfigurer.create();

            // and
            ErrorHandler errorHandler = PropagatingErrorHandler.instance();
            configurer.eventProcessing(ep ->
                                               ep.subscribing(sp -> sp.defaults(d -> d.errorHandler(errorHandler)))
            );

            // when
            var configuration = configurer.build();

            // then
            var messageSource = configuration.getOptionalComponent(ErrorHandler.class);
            assertThat(messageSource).isNotPresent();
        }
    }

    @Nested
    class MissingEventSourceValidationTest {

        @Test
        void constructingProcessorWithoutEventSourceReportsProcessorNameAndRemedies() {
            // given
            String processorName = "no-source-processor";
            var configurationWithoutSource = new SubscribingEventProcessorConfiguration(
                    new EventProcessorConfiguration(processorName, null)
            );

            // when / then
            assertThatThrownBy(() -> new SubscribingEventProcessor(processorName,
                                                                   List.of(),
                                                                   configurationWithoutSource))
                    .isInstanceOf(AxonConfigurationException.class)
                    .hasMessageContaining("event processor '" + processorName + "'")
                    .hasMessageContaining("SubscribableEventSource");
        }
    }

    static @NonNull UnitOfWorkFactory aUnitOfWorkFactory() {
        var componentRegistry = new DefaultComponentRegistry();
        componentRegistry.registerComponent(EventConverter.class,
                                            cfg -> new DelegatingEventConverter(new JacksonConverter()));
        var configuration = componentRegistry.build(new StubLifecycleRegistry());
        return new SimpleUnitOfWorkFactory(
                new ConfigurationApplicationContext(
                        configuration
                )
        );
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

    private SubscribingEventProcessorModule minimalProcessorModule(String processorName) {
        return EventProcessorModule
                .subscribing(processorName)
                .eventHandlingComponents(singleTestEventHandlingComponent())
                .customized((cfg, c) -> c.eventSource(cfg.getOptionalComponent(SubscribableEventSource.class)
                                                         .orElse(new SimpleEventBus())));
    }

    private @NonNull
    static Function<EventHandlingComponentsConfigurer.RequiredComponentPhase, EventHandlingComponentsConfigurer.CompletePhase> singleTestEventHandlingComponent() {
        var eventHandlingComponent = SimpleEventHandlingComponent.create("test");
        eventHandlingComponent.subscribe(new QualifiedName(String.class), (event, context) -> MessageStream.empty());
        return components -> components.declarative("eventHandlingComponent", cfg -> eventHandlingComponent);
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
    static Optional<SubscribingEventProcessor> processor(
            AxonConfiguration configuration,
            String processorName
    ) {
        return configuration.getModuleConfiguration("EventProcessor[" + processorName + "]")
                            .flatMap(m -> m.getOptionalComponent(EventProcessor.class, processorName))
                            .filter(SubscribingEventProcessor.class::isInstance)
                            .map(SubscribingEventProcessor.class::cast);
    }

    @Nullable
    private static SubscribingEventProcessorConfiguration configurationOf(SubscribingEventProcessor processor) {
        return Optional.ofNullable(processor).map(p -> {
            try {
                var field = p.getClass().getDeclaredField("configuration");
                field.setAccessible(true);
                return (SubscribingEventProcessorConfiguration) field.get(p);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).orElse(null);
    }
}
