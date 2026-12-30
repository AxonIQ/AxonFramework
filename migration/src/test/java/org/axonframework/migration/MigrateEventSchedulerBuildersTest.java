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

package org.axonframework.migration;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.openrewrite.test.RecipeSpec;
import org.openrewrite.test.RewriteTest;
import org.openrewrite.test.TypeValidation;

import static org.openrewrite.java.Assertions.java;

/**
 * Verifies {@link MigrateEventSchedulerBuilders}: the builders of the Axon Framework 4 event schedulers take the
 * shape of the legacy module's builders, and get a {@code TODO(axon4to5)} marker for what cannot be inferred.
 */
class MigrateEventSchedulerBuildersTest implements RewriteTest {

    private static final String UNIT_OF_WORK_FACTORY_TODO =
            "// TODO(axon4to5): add unitOfWorkFactory(..) to this event scheduler builder, for example"
                    + " configuration.getComponent(UnitOfWorkFactory.class) or the UnitOfWorkFactory Spring bean."
                    + " The legacy event schedulers require it in place of transactionManager(..): a fired event is"
                    + " published in a unit of work, and transaction, of that factory.";
    private static final String SERIALIZER_TODO =
            "// TODO(axon4to5): replace the serializer with converter(..), passing the Converter matching the Axon"
                    + " Framework 4 serializer, so the events already scheduled stay readable: general serializer ->"
                    + " GeneralConverter, message serializer -> MessageConverter, event serializer -> EventConverter,"
                    + " a JacksonSerializer with a customized ObjectMapper -> a JacksonConverter configured the same"
                    + " way, XStreamSerializer -> XStreamConverter allowing your payload types.";
    private static final String XSTREAM_CONVERTER_TODO =
            "// TODO(axon4to5): add converter(..) to this event scheduler builder. Axon Framework 4 defaulted this"
                    + " event scheduler to an XStreamSerializer; pass an XStreamConverter allowing your payload types"
                    + " to read the events it scheduled.";
    private static final String CONVERTER_TODO =
            "// TODO(axon4to5): add converter(..) to this event scheduler builder, passing the Converter that reads"
                    + " the events already scheduled.";
    private static final String STORED_EVENTS_TODO =
            "// TODO(axon4to5): check that this converter reads the events already scheduled. They were written by"
                    + " the Axon Framework 4 serializer this parameter received; configure the converter to match"
                    + " that serializer, so pending events stay readable.";

    @Override
    public void defaults(RecipeSpec spec) {
        // Quartz, JobRunr and db-scheduler are not on the test classpath, so calls after one taking their types do
        // not resolve, as in an application that misses one of them.
        spec.recipe(new MigrateEventSchedulerBuilders())
            .typeValidationOptions(TypeValidation.none());
    }

    @Nested
    class ChangedBuilderParameters {

        @Test
        void renamesEventBusAndRemovesTransactionManagerOnSimpleEventSchedulerBuilder() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;

                            import java.util.concurrent.ScheduledExecutorService;

                            class SchedulerConfig {
                                EventScheduler eventScheduler(EventBus eventBus,
                                                              ScheduledExecutorService executor,
                                                              TransactionManager transactionManager) {
                                    return SimpleEventScheduler.builder()
                                                               .eventBus(eventBus)
                                                               .scheduledExecutorService(executor)
                                                               .transactionManager(transactionManager)
                                                               .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;

                            import java.util.concurrent.ScheduledExecutorService;

                            class SchedulerConfig {
                                EventScheduler eventScheduler(EventBus eventBus,
                                                              ScheduledExecutorService executor,
                                                              TransactionManager transactionManager) {
                                    %s
                                    return SimpleEventScheduler.builder()
                                                               .eventSink(eventBus)
                                                               .scheduledExecutorService(executor)
                                                               .build();
                                }
                            }
                            """.formatted(UNIT_OF_WORK_FACTORY_TODO)
                    )
            );
        }

        @Test
        void migratesDbSchedulerEventSchedulerBuilderKeepingItsOptions() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import com.github.kagkarlsson.scheduler.Scheduler;
                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerEventScheduler;
                            import org.axonframework.serialization.json.JacksonSerializer;

                            class SchedulerConfig {
                                EventScheduler eventScheduler(Configuration configuration, Scheduler scheduler) {
                                    return DbSchedulerEventScheduler.builder()
                                                                    .scheduler(scheduler)
                                                                    .serializer(JacksonSerializer.defaultSerializer())
                                                                    .eventBus(configuration.eventBus())
                                                                    .useBinaryPojo(false)
                                                                    .transactionManager(configuration.getComponent(org.axonframework.common.transaction.TransactionManager.class))
                                                                    .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import com.github.kagkarlsson.scheduler.Scheduler;
                            import org.axonframework.config.Configuration;
                            import org.axonframework.conversion.jackson.JacksonConverter;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;

                            class SchedulerConfig {
                                EventScheduler eventScheduler(Configuration configuration, Scheduler scheduler) {
                                    return DbSchedulerEventScheduler.builder()
                                                                    .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                                    .scheduler(scheduler)
                                                                    .converter(new JacksonConverter())
                                                                    .eventSink(configuration.eventBus())
                                                                    .useBinaryPojo(false)
                                                                    .build();
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void migratesAxonServerEventSchedulerBuilderWithoutAddingUnitOfWorkFactory() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;
                            import org.axonframework.config.Configuration;
                            import org.axonframework.serialization.json.JacksonSerializer;

                            class SchedulerConfig {
                                AxonServerEventScheduler eventScheduler(Configuration configuration,
                                                                        AxonServerConnectionManager connectionManager) {
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .eventSerializer(JacksonSerializer.defaultSerializer())
                                                                   .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;
                            import org.axonframework.config.Configuration;
                            import org.axonframework.conversion.jackson.JacksonConverter;

                            class SchedulerConfig {
                                AxonServerEventScheduler eventScheduler(Configuration configuration,
                                                                        AxonServerConnectionManager connectionManager) {
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .converter(new JacksonConverter())
                                                                   .build();
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void removesCallsOnBuilderHeldInVariable() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;

                            class SchedulerConfig {
                                SimpleEventScheduler eventScheduler(EventBus eventBus, TransactionManager transactionManager) {
                                    SimpleEventScheduler.Builder builder = SimpleEventScheduler.builder();
                                    builder.eventBus(eventBus);
                                    builder.transactionManager(transactionManager);
                                    return builder.build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;

                            class SchedulerConfig {
                                SimpleEventScheduler eventScheduler(EventBus eventBus, TransactionManager transactionManager) {
                                    %s
                                    SimpleEventScheduler.Builder builder = SimpleEventScheduler.builder();
                                    builder.eventSink(eventBus);
                                    return builder.build();
                                }
                            }
                            """.formatted(UNIT_OF_WORK_FACTORY_TODO)
                    )
            );
        }
    }

    @Nested
    class UnitOfWorkFactory {

        @Test
        void addsUnitOfWorkFactoryParameterToSpringBeanMethod() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                EventScheduler eventScheduler(EventBus eventBus) {
                                    return SimpleEventScheduler.builder()
                                                               .eventBus(eventBus)
                                                               .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                EventScheduler eventScheduler(EventBus eventBus, UnitOfWorkFactory unitOfWorkFactory) {
                                    return SimpleEventScheduler.builder()
                                                               .unitOfWorkFactory(unitOfWorkFactory)
                                                               .eventSink(eventBus)
                                                               .build();
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void dropsSpringBeanParameterOnlyPassedToTransactionManager() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                EventScheduler eventScheduler(EventBus eventBus, TransactionManager transactionManager) {
                                    return SimpleEventScheduler.builder()
                                                               .eventBus(eventBus)
                                                               .transactionManager(transactionManager)
                                                               .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                EventScheduler eventScheduler(EventBus eventBus, UnitOfWorkFactory unitOfWorkFactory) {
                                    return SimpleEventScheduler.builder()
                                                               .unitOfWorkFactory(unitOfWorkFactory)
                                                               .eventSink(eventBus)
                                                               .build();
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void keepsTransactionManagerParameterSharedWithAnotherBuilder() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.SimpleEventHandlerInvoker;
                            import org.axonframework.eventhandling.SubscribingEventProcessor;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                EventScheduler eventScheduler(EventBus eventBus,
                                                              TransactionManager transactionManager) {
                                    SubscribingEventProcessor.builder()
                                                             .name("processor")
                                                             .eventHandlerInvoker(SimpleEventHandlerInvoker.builder().build())
                                                             .messageSource(eventBus)
                                                             .transactionManager(transactionManager)
                                                             .build();
                                    return SimpleEventScheduler.builder()
                                                               .eventBus(eventBus)
                                                               .transactionManager(transactionManager)
                                                               .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.SimpleEventHandlerInvoker;
                            import org.axonframework.eventhandling.SubscribingEventProcessor;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                EventScheduler eventScheduler(EventBus eventBus,
                                                              TransactionManager transactionManager,
                                                              UnitOfWorkFactory unitOfWorkFactory) {
                                    SubscribingEventProcessor.builder()
                                                             .name("processor")
                                                             .eventHandlerInvoker(SimpleEventHandlerInvoker.builder().build())
                                                             .messageSource(eventBus)
                                                             .transactionManager(transactionManager)
                                                             .build();
                                    return SimpleEventScheduler.builder()
                                                               .unitOfWorkFactory(unitOfWorkFactory)
                                                               .eventSink(eventBus)
                                                               .build();
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void takesUnitOfWorkFactoryFromLambdaConfiguration() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configurer;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;

                            class SchedulerConfig {
                                void configure(Configurer configurer) {
                                    configurer.registerComponent(EventScheduler.class, configuration ->
                                            SimpleEventScheduler.builder()
                                                                .eventBus(configuration.eventBus())
                                                                .build());
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.Configurer;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;
                            import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;

                            class SchedulerConfig {
                                void configure(Configurer configurer) {
                                    configurer.registerComponent(EventScheduler.class, configuration ->
                                            SimpleEventScheduler.builder()
                                                                .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                                .eventSink(configuration.eventBus())
                                                                .build());
                                }
                            }
                            """
                    )
            );
        }
    }

    @Nested
    class Converters {

        @Test
        void marksQuartzBuilderThatReliedOnTheXStreamDefault() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                            import org.quartz.Scheduler;

                            class SchedulerConfig {
                                QuartzEventScheduler eventScheduler(Configuration configuration, Scheduler scheduler) {
                                    return QuartzEventScheduler.builder()
                                                               .scheduler(scheduler)
                                                               .eventBus(configuration.eventBus())
                                                               .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                            import org.quartz.Scheduler;

                            class SchedulerConfig {
                                QuartzEventScheduler eventScheduler(Configuration configuration, Scheduler scheduler) {
                                    %s
                                    return QuartzEventScheduler.builder()
                                                               .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                               .scheduler(scheduler)
                                                               .eventSink(configuration.eventBus())
                                                               .build();
                                }
                            }
                            """.formatted(XSTREAM_CONVERTER_TODO)
                    )
            );
        }

        @Test
        void leavesQuartzBuilderWithJobDataBinderWithoutConverterMarker() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                            import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                            import org.quartz.Scheduler;

                            class SchedulerConfig {
                                QuartzEventScheduler eventScheduler(Configuration configuration,
                                                                    Scheduler scheduler,
                                                                    EventJobDataBinder binder) {
                                    return QuartzEventScheduler.builder()
                                                               .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                               .scheduler(scheduler)
                                                               .jobDataBinder(binder)
                                                               .eventSink(configuration.eventBus())
                                                               .build();
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void marksAxonServerBuilderThatReliedOnTheXStreamDefault() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;

                            class SchedulerConfig {
                                AxonServerEventScheduler eventScheduler(AxonServerConnectionManager connectionManager) {
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;

                            class SchedulerConfig {
                                AxonServerEventScheduler eventScheduler(AxonServerConnectionManager connectionManager) {
                                    %s
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .build();
                                }
                            }
                            """.formatted(XSTREAM_CONVERTER_TODO)
                    )
            );
        }

        @Test
        void marksJobRunrBuilderWithoutSerializer() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.jobrunr.JobRunrEventScheduler;
                            import org.jobrunr.scheduling.JobScheduler;

                            class SchedulerConfig {
                                JobRunrEventScheduler eventScheduler(Configuration configuration, JobScheduler jobScheduler) {
                                    return JobRunrEventScheduler.builder()
                                                                .jobScheduler(jobScheduler)
                                                                .eventBus(configuration.eventBus())
                                                                .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.jobrunr.JobRunrEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                            import org.jobrunr.scheduling.JobScheduler;

                            class SchedulerConfig {
                                JobRunrEventScheduler eventScheduler(Configuration configuration, JobScheduler jobScheduler) {
                                    %s
                                    return JobRunrEventScheduler.builder()
                                                                .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                                .jobScheduler(jobScheduler)
                                                                .eventSink(configuration.eventBus())
                                                                .build();
                                }
                            }
                            """.formatted(CONVERTER_TODO)
                    )
            );
        }

        @Test
        void marksSerializerItCannotMapAndKeepsTheCall() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.jobrunr.JobRunrEventScheduler;
                            import org.axonframework.serialization.Serializer;
                            import org.jobrunr.scheduling.JobScheduler;

                            class SchedulerConfig {
                                Serializer serializer;

                                JobRunrEventScheduler eventScheduler(Configuration configuration, JobScheduler jobScheduler) {
                                    return JobRunrEventScheduler.builder()
                                                                .jobScheduler(jobScheduler)
                                                                .serializer(serializer)
                                                                .eventBus(configuration.eventBus())
                                                                .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.jobrunr.JobRunrEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                            import org.axonframework.serialization.Serializer;
                            import org.jobrunr.scheduling.JobScheduler;

                            class SchedulerConfig {
                                Serializer serializer;

                                JobRunrEventScheduler eventScheduler(Configuration configuration, JobScheduler jobScheduler) {
                                    %s
                                    return JobRunrEventScheduler.builder()
                                                                .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                                .jobScheduler(jobScheduler)
                                                                .serializer(serializer)
                                                                .eventSink(configuration.eventBus())
                                                                .build();
                                }
                            }
                            """.formatted(SERIALIZER_TODO)
                    )
            );
        }

        @Test
        void replacesEventSerializerParameterOfSpringBeanMethodWithEventConverter() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;
                            import org.axonframework.serialization.Serializer;
                            import org.springframework.beans.factory.annotation.Qualifier;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                AxonServerEventScheduler eventScheduler(AxonServerConnectionManager connectionManager,
                                                                        @Qualifier("eventSerializer") Serializer serializer) {
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .eventSerializer(serializer)
                                                                   .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;
                            import org.axonframework.messaging.eventhandling.conversion.EventConverter;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                AxonServerEventScheduler eventScheduler(AxonServerConnectionManager connectionManager,
                                                                        EventConverter eventConverter) {
                                    %s
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .converter(eventConverter)
                                                                   .build();
                                }
                            }
                            """.formatted(STORED_EVENTS_TODO)
                    )
            );
        }

        @Test
        void givesTwoSerializerParametersOfTheSameConverterTypeDistinctNames() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;
                            import org.axonframework.serialization.Serializer;
                            import org.springframework.beans.factory.annotation.Qualifier;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                AxonServerEventScheduler eventScheduler(AxonServerConnectionManager connectionManager,
                                                                        @Qualifier("eventSerializer") Serializer first,
                                                                        @Qualifier("eventSerializer") Serializer second) {
                                    AxonServerEventScheduler unused = AxonServerEventScheduler.builder()
                                                                                              .connectionManager(connectionManager)
                                                                                              .eventSerializer(first)
                                                                                              .build();
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .eventSerializer(second)
                                                                   .build();
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.axonserver.connector.AxonServerConnectionManager;
                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;
                            import org.axonframework.messaging.eventhandling.conversion.EventConverter;
                            import org.springframework.context.annotation.Bean;

                            class SchedulerConfig {
                                @Bean
                                AxonServerEventScheduler eventScheduler(AxonServerConnectionManager connectionManager,
                                                                        EventConverter eventConverter,
                                                                        EventConverter eventConverter2) {
                                    %s
                                    AxonServerEventScheduler unused = AxonServerEventScheduler.builder()
                                                                                              .connectionManager(connectionManager)
                                                                                              .converter(eventConverter)
                                                                                              .build();
                                    %s
                                    return AxonServerEventScheduler.builder()
                                                                   .connectionManager(connectionManager)
                                                                   .converter(eventConverter2)
                                                                   .build();
                                }
                            }
                            """.formatted(STORED_EVENTS_TODO, STORED_EVENTS_TODO)
                    )
            );
        }
    }

    @Nested
    class OtherBuilders {

        @Test
        void leavesBuildersOfOtherComponentsWithTheSameMethodNamesAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.transaction.TransactionManager;
                            import org.axonframework.eventhandling.EventBus;
                            import org.axonframework.eventhandling.SimpleEventHandlerInvoker;
                            import org.axonframework.eventhandling.SubscribingEventProcessor;

                            class ProcessorConfig {
                                SubscribingEventProcessor processor(EventBus eventBus, TransactionManager transactionManager) {
                                    return SubscribingEventProcessor.builder()
                                                                    .name("processor")
                                                                    .eventHandlerInvoker(SimpleEventHandlerInvoker.builder().build())
                                                                    .messageSource(eventBus)
                                                                    .transactionManager(transactionManager)
                                                                    .build();
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void leavesAlreadyMigratedBuilderAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.conversion.jackson.JacksonConverter;
                            import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerEventScheduler;
                            import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;

                            class SchedulerConfig {
                                DbSchedulerEventScheduler eventScheduler(Configuration configuration) {
                                    return DbSchedulerEventScheduler.builder()
                                                                    .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                                    .converter(new JacksonConverter())
                                                                    .eventSink(configuration.eventBus())
                                                                    .build();
                                }
                            }
                            """
                    )
            );
        }
    }
}
