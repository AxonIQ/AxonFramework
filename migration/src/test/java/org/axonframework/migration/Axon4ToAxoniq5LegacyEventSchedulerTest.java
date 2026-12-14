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

import static org.openrewrite.java.Assertions.java;
import static org.openrewrite.java.Assertions.srcMainJava;
import static org.openrewrite.java.Assertions.srcTestJava;

/**
 * Verifies migration of Axon Framework 4 event schedulers onto the {@code io.axoniq.framework:axoniq-legacy} module.
 */
class Axon4ToAxoniq5LegacyEventSchedulerTest implements RewriteTest {

    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipe(recipe("io.axoniq.framework.migration.UpgradeAxon4ToAxoniq5"))
            .markerPrinter(PrintOutputCapture.MarkerPrinter.SEARCH_MARKERS_ONLY)
            .typeValidationOptions(TypeValidation.none());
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

    private static Recipe recipe(String name) {
        return Environment.builder()
                          .scanRuntimeClasspath("org.axonframework.migration")
                          .build()
                          .activateRecipes(name);
    }
}
