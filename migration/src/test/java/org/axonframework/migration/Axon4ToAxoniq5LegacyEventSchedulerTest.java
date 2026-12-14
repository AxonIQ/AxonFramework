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
import org.openrewrite.PrintOutputCapture;
import org.openrewrite.Recipe;
import org.openrewrite.config.Environment;
import org.openrewrite.test.RecipeSpec;
import org.openrewrite.test.RewriteTest;
import org.openrewrite.test.TypeValidation;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

import static java.util.Objects.requireNonNull;
import static org.openrewrite.java.Assertions.java;
import static org.openrewrite.java.Assertions.mavenProject;
import static org.openrewrite.java.Assertions.srcMainJava;
import static org.openrewrite.java.Assertions.srcTestJava;
import static org.openrewrite.maven.Assertions.pomXml;

/**
 * Verifies migration of Axon Framework 4 event schedulers onto the {@code io.axoniq.framework:axoniq-legacy} module.
 */
class Axon4ToAxoniq5LegacyEventSchedulerTest implements RewriteTest {

    private static final String AXONIQ_VERSION = axoniqVersion();

    private static final String PLAIN_POM = """
            <project>
                <modelVersion>4.0.0</modelVersion>
                <groupId>com.example</groupId>
                <artifactId>rental</artifactId>
                <version>1.0.0</version>
            </project>
            """;

    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipe(recipe("io.axoniq.framework.migration.UpgradeAxon4ToAxoniq5"))
            .markerPrinter(PrintOutputCapture.MarkerPrinter.SEARCH_MARKERS_ONLY)
            .typeValidationOptions(TypeValidation.none());
    }

    @Nested
    class DependencyMigration {

        @Test
        void addsAxoniqLegacyWhenTheAxonServerEventSchedulerIsUsed() {
            rewriteRun(
                    spec -> spec.recipe(recipe("io.axoniq.framework.migration.Axon4ToAxoniq5LegacyEventScheduler")),
                    mavenProject(
                            "rental",
                            pomXml(
                                    PLAIN_POM,
                                    """
                                    <project>
                                        <modelVersion>4.0.0</modelVersion>
                                        <groupId>com.example</groupId>
                                        <artifactId>rental</artifactId>
                                        <version>1.0.0</version>
                                        <dependencies>
                                            <dependency>
                                                <groupId>io.axoniq.framework</groupId>
                                                <artifactId>axoniq-legacy</artifactId>
                                                <version>%s</version>
                                            </dependency>
                                        </dependencies>
                                    </project>
                                    """.formatted(AXONIQ_VERSION)
                            ),
                            srcMainJava(
                                    java(
                                            """
                                            package com.example;

                                            import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;

                                            class Reminders {
                                                AxonServerEventScheduler eventScheduler;
                                            }
                                            """
                                    )
                            )
                    )
            );
        }

        @Test
        void addsBothLegacyModulesInTestScopeWhenOnlyTestsUseStubEventScheduler() {
            rewriteRun(
                    spec -> spec.recipe(recipe("io.axoniq.framework.migration.Axon4ToAxoniq5LegacyEventScheduler")),
                    mavenProject(
                            "rental",
                            pomXml(
                                    PLAIN_POM,
                                    """
                                    <project>
                                        <modelVersion>4.0.0</modelVersion>
                                        <groupId>com.example</groupId>
                                        <artifactId>rental</artifactId>
                                        <version>1.0.0</version>
                                        <dependencies>
                                            <dependency>
                                                <groupId>io.axoniq.framework</groupId>
                                                <artifactId>axoniq-legacy</artifactId>
                                                <version>%s</version>
                                                <scope>test</scope>
                                            </dependency>
                                            <dependency>
                                                <groupId>io.axoniq.framework</groupId>
                                                <artifactId>axoniq-legacy-test</artifactId>
                                                <version>%s</version>
                                                <scope>test</scope>
                                            </dependency>
                                        </dependencies>
                                    </project>
                                    """.formatted(AXONIQ_VERSION, AXONIQ_VERSION)
                            ),
                            srcTestJava(
                                    java(
                                            """
                                            package com.example;

                                            import org.axonframework.test.eventscheduler.StubEventScheduler;

                                            class RemindersTest {
                                                StubEventScheduler eventScheduler = new StubEventScheduler();
                                            }
                                            """
                                    )
                            )
                    )
            );
        }
    }

    @Nested
    class FullUpgrade {

        @Test
        void movesAnInjectedSagaEventSchedulerIntoTheHandlersThatUseIt() {
            // The Saga's EventScheduler field moves into the handlers that use it, and the test keeps its
            // SagaTestFixture chain and scheduled event assertion, which work on the ported fixture.
            rewriteRun(
                    srcMainJava(
                            java(
                                    """
                                    package com.example;

                                    import org.axonframework.eventhandling.scheduling.EventScheduler;
                                    import org.axonframework.eventhandling.scheduling.ScheduleToken;
                                    import org.axonframework.modelling.saga.EndSaga;
                                    import org.axonframework.modelling.saga.SagaEventHandler;
                                    import org.axonframework.modelling.saga.StartSaga;
                                    import org.springframework.beans.factory.annotation.Autowired;

                                    import java.time.Duration;

                                    public class PaymentSaga {

                                        @Autowired
                                        private transient EventScheduler eventScheduler;
                                        private ScheduleToken reminder;

                                        @StartSaga
                                        @SagaEventHandler(associationProperty = "paymentId")
                                        public void on(PaymentStarted event) {
                                            reminder = eventScheduler.schedule(Duration.ofDays(1), new PaymentReminder(event.paymentId()));
                                        }

                                        @EndSaga
                                        @SagaEventHandler(associationProperty = "paymentId")
                                        public void on(PaymentCompleted event) {
                                            eventScheduler.cancelSchedule(reminder);
                                        }

                                        public record PaymentStarted(String paymentId) {
                                        }

                                        public record PaymentCompleted(String paymentId) {
                                        }

                                        public record PaymentReminder(String paymentId) {
                                        }
                                    }
                                    """,
                                    """
                                    package com.example;

                                    import org.axonframework.eventhandling.scheduling.EventScheduler;
                                    import org.axonframework.eventhandling.scheduling.ScheduleToken;
                                    import org.axonframework.modelling.saga.EndSaga;
                                    import org.axonframework.modelling.saga.SagaEventHandler;
                                    import org.axonframework.modelling.saga.StartSaga;

                                    import java.time.Duration;

                                    public class PaymentSaga {

                                        private ScheduleToken reminder;

                                        @StartSaga
                                        @SagaEventHandler(associationProperty = "paymentId")
                                        public void on(PaymentStarted event, EventScheduler eventScheduler) {
                                            reminder = eventScheduler.schedule(Duration.ofDays(1), new PaymentReminder(event.paymentId()));
                                        }

                                        @EndSaga
                                        @SagaEventHandler(associationProperty = "paymentId")
                                        public void on(PaymentCompleted event, EventScheduler eventScheduler) {
                                            eventScheduler.cancelSchedule(reminder);
                                        }

                                        public record PaymentStarted(String paymentId) {
                                        }

                                        public record PaymentCompleted(String paymentId) {
                                        }

                                        public record PaymentReminder(String paymentId) {
                                        }
                                    }
                                    """
                            )
                    ),
                    srcTestJava(
                            java(
                                    """
                                    package com.example;

                                    import org.axonframework.test.saga.SagaTestFixture;
                                    import org.junit.jupiter.api.BeforeEach;
                                    import org.junit.jupiter.api.Test;

                                    import java.time.Duration;

                                    class PaymentSagaTest {

                                        private SagaTestFixture<PaymentSaga> fixture;

                                        @BeforeEach
                                        void setUp() {
                                            fixture = new SagaTestFixture<>(PaymentSaga.class);
                                        }

                                        @Test
                                        void schedulesTheReminder() {
                                            fixture.givenNoPriorActivity()
                                                   .whenAggregate("p-1").publishes(new PaymentSaga.PaymentStarted("p-1"))
                                                   .expectScheduledEvent(Duration.ofDays(1), new PaymentSaga.PaymentReminder("p-1"));
                                        }
                                    }
                                    """,
                                    """
                                    package com.example;

                                    import org.axonframework.test.saga.SagaTestFixture;
                                    import org.junit.jupiter.api.AfterEach;
                                    import org.junit.jupiter.api.BeforeEach;
                                    import org.junit.jupiter.api.Test;

                                    import java.time.Duration;

                                    class PaymentSagaTest {

                                        private SagaTestFixture<PaymentSaga> fixture;

                                        @BeforeEach
                                        void setUp() {
                                            fixture = new SagaTestFixture<>(PaymentSaga.class);
                                        }

                                        @Test
                                        void schedulesTheReminder() {
                                            fixture.givenNoPriorActivity()
                                                   .whenAggregate("p-1").publishes(new PaymentSaga.PaymentStarted("p-1"))
                                                   .expectScheduledEvent(Duration.ofDays(1), new PaymentSaga.PaymentReminder("p-1"));
                                        }

                                        @AfterEach
                                        void tearDown() {
                                            fixture.stop();
                                        }
                                    }
                                    """
                            )
                    )
            );
        }

        @Test
        void migratesQuartzAndDbSchedulerEventSchedulerBeans() {
            rewriteRun(
                    srcMainJava(
                            java(
                                    """
                                    package com.example;

                                    import com.github.kagkarlsson.scheduler.Scheduler;
                                    import org.axonframework.common.transaction.TransactionManager;
                                    import org.axonframework.config.Configuration;
                                    import org.axonframework.eventhandling.EventBus;
                                    import org.axonframework.eventhandling.scheduling.EventScheduler;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerEventScheduler;
                                    import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                                    import org.axonframework.serialization.Serializer;
                                    import org.springframework.beans.factory.annotation.Qualifier;
                                    import org.springframework.context.annotation.Bean;

                                    class SchedulerConfig {

                                        @Bean
                                        EventScheduler dbSchedulerEventScheduler(Scheduler scheduler,
                                                                                 EventBus eventBus,
                                                                                 TransactionManager transactionManager,
                                                                                 @Qualifier("eventSerializer") Serializer serializer) {
                                            return DbSchedulerEventScheduler.builder()
                                                                            .scheduler(scheduler)
                                                                            .serializer(serializer)
                                                                            .eventBus(eventBus)
                                                                            .transactionManager(transactionManager)
                                                                            .build();
                                        }

                                        EventScheduler quartzEventScheduler(Configuration configuration, org.quartz.Scheduler scheduler) {
                                            return QuartzEventScheduler.builder()
                                                                       .scheduler(scheduler)
                                                                       .eventBus(configuration.eventBus())
                                                                       .build();
                                        }

                                        EventScheduler lookup(Configuration configuration) {
                                            return configuration.eventScheduler();
                                        }
                                    }
                                    """,
                                    """
                                    package com.example;

                                    import com.github.kagkarlsson.scheduler.Scheduler;
                                    import org.axonframework.common.transaction.TransactionManager;
                                    import org.axonframework.eventhandling.scheduling.EventScheduler;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerEventScheduler;
                                    import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                                    import org.axonframework.common.configuration.Configuration;
                                    import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
                                    import org.axonframework.messaging.eventhandling.EventSink;
                                    import org.axonframework.messaging.eventhandling.conversion.EventConverter;
                                    import org.springframework.context.annotation.Bean;

                                    class SchedulerConfig {

                                        @Bean
                                        EventScheduler dbSchedulerEventScheduler(Scheduler scheduler,
                                                                                 EventSink eventBus,
                                                                                 TransactionManager transactionManager,
                                                                                 EventConverter eventConverter,
                                                                                 UnitOfWorkFactory unitOfWorkFactory) {
                                            // TODO(axon4to5): check that this converter reads the events already scheduled. They were written by the Axon Framework 4 serializer this parameter received; configure the converter to match that serializer, so pending events stay readable.
                                            return DbSchedulerEventScheduler.builder()
                                                                            .unitOfWorkFactory(unitOfWorkFactory)
                                                                            .scheduler(scheduler)
                                                                            .converter(eventConverter)
                                                                            .eventSink(eventBus)
                                                                            .build();
                                        }

                                        EventScheduler quartzEventScheduler(Configuration configuration, org.quartz.Scheduler scheduler) {
                                            // TODO(axon4to5): add converter(..) to this event scheduler builder. Axon Framework 4 defaulted this event scheduler to an XStreamSerializer; pass an XStreamConverter allowing your payload types to read the events it scheduled.
                                            return QuartzEventScheduler.builder()
                                                                       .unitOfWorkFactory(configuration.getComponent(UnitOfWorkFactory.class))
                                                                       .scheduler(scheduler)
                                                                       .eventSink(configuration.eventBus())
                                                                       .build();
                                        }

                                        EventScheduler lookup(Configuration configuration) {
                                            return configuration.getComponent(EventScheduler.class);
                                        }
                                    }
                                    """
                            )
                    )
            );
        }
    }

    @Nested
    class KeptPackages {

        @Test
        void keepsTheAxonFramework4PackagesOfEveryEventSchedulerType() {
            // axoniq-legacy keeps every event scheduler type in its Axon Framework 4 package, so the full upgrade's
            // package moves must leave these imports alone, nested builders included.
            rewriteRun(
                    srcMainJava(
                            java(
                                    """
                                    package com.example;

                                    import org.axonframework.axonserver.connector.event.axon.AxonServerEventScheduler;
                                    import org.axonframework.eventhandling.scheduling.EventScheduler;
                                    import org.axonframework.eventhandling.scheduling.ScheduleToken;
                                    import org.axonframework.eventhandling.scheduling.SchedulingException;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerBinaryEventData;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerEventScheduler;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerEventSchedulerSupplier;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerHumanReadableEventData;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.DbSchedulerScheduleToken;
                                    import org.axonframework.eventhandling.scheduling.dbscheduler.EventSchedulerNotSuppliedException;
                                    import org.axonframework.eventhandling.scheduling.java.SimpleEventScheduler;
                                    import org.axonframework.eventhandling.scheduling.java.SimpleScheduleToken;
                                    import org.axonframework.eventhandling.scheduling.jobrunr.JobRunrEventScheduler;
                                    import org.axonframework.eventhandling.scheduling.jobrunr.JobRunrScheduleToken;
                                    import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                                    import org.axonframework.eventhandling.scheduling.quartz.FireEventJob;
                                    import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                                    import org.axonframework.eventhandling.scheduling.quartz.QuartzScheduleToken;

                                    class Schedulers {
                                        EventScheduler eventScheduler;
                                        ScheduleToken token;
                                        SchedulingException failure;
                                        SimpleEventScheduler simple;
                                        SimpleEventScheduler.Builder simpleBuilder;
                                        SimpleScheduleToken simpleToken;
                                        QuartzEventScheduler quartz;
                                        QuartzEventScheduler.Builder quartzBuilder;
                                        QuartzEventScheduler.DirectEventJobDataBinder directBinder;
                                        QuartzScheduleToken quartzToken;
                                        EventJobDataBinder binder;
                                        FireEventJob job;
                                        JobRunrEventScheduler jobRunr;
                                        JobRunrScheduleToken jobRunrToken;
                                        DbSchedulerEventScheduler dbScheduler;
                                        DbSchedulerScheduleToken dbSchedulerToken;
                                        DbSchedulerBinaryEventData binaryData;
                                        DbSchedulerHumanReadableEventData humanReadableData;
                                        DbSchedulerEventSchedulerSupplier supplier;
                                        EventSchedulerNotSuppliedException notSupplied;
                                        AxonServerEventScheduler axonServer;
                                        AxonServerEventScheduler.Builder axonServerBuilder;
                                    }
                                    """
                            )
                    )
            );
        }

        @Test
        void keepsThePackageOfTheEventSchedulerTestSupport() {
            rewriteRun(
                    srcTestJava(
                            java(
                                    """
                                    package com.example;

                                    import org.axonframework.test.eventscheduler.ScheduledItem;
                                    import org.axonframework.test.eventscheduler.StubEventScheduler;

                                    import java.util.List;

                                    class SchedulerTest {
                                        StubEventScheduler eventScheduler = new StubEventScheduler();
                                        List<ScheduledItem> scheduled = eventScheduler.getScheduledItems();
                                    }
                                    """
                            )
                    )
            );
        }
    }

    private static String axoniqVersion() {
        Properties versions = new Properties();
        try (InputStream input = requireNonNull(
                Axon4ToAxoniq5LegacyEventSchedulerTest.class.getResourceAsStream("/migration-versions.properties")
        )) {
            versions.load(input);
            return versions.getProperty("axoniq.version");
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to read migration target versions", exception);
        }
    }

    private static Recipe recipe(String name) {
        return Environment.builder()
                          .scanRuntimeClasspath("org.axonframework.migration")
                          .build()
                          .activateRecipes(name);
    }
}
