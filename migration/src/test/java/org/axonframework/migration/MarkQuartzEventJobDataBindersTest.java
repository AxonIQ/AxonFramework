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
 * Verifies {@link MarkQuartzEventJobDataBinders}: custom and built-in Quartz event job data binders are marked, as their
 * contract changed in the legacy module.
 */
class MarkQuartzEventJobDataBindersTest implements RewriteTest {

    private static final String BINDER_TODO =
            "// TODO(axon4to5): port this EventJobDataBinder to the Axoniq Framework 5 contract: toJobData(EventMessage)"
                    + " and ScheduledEvent fromJobData(JobDataMap) replace toJobData(Object) and Object"
                    + " fromJobData(JobDataMap). Keep the job data keys it writes, so the jobs Axon Framework 4 stored"
                    + " still load.";
    private static final String DIRECT_BINDER_TODO =
            "// TODO(axon4to5): pass a Converter to this DirectEventJobDataBinder, in place of the Serializer, that"
                    + " reads the jobs already stored. Axon Framework 4 defaulted it to an XStreamSerializer; pass an"
                    + " XStreamConverter allowing your payload types for those.";

    @Override
    public void defaults(RecipeSpec spec) {
        // Quartz is not on the test classpath, as in an application that misses it.
        spec.recipe(new MarkQuartzEventJobDataBinders())
            .typeValidationOptions(TypeValidation.none());
    }

    @Nested
    class CustomBinders {

        @Test
        void marksClassImplementingEventJobDataBinder() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                            import org.quartz.JobDataMap;

                            public class ReminderJobDataBinder implements EventJobDataBinder {

                                @Override
                                public JobDataMap toJobData(Object eventMessage) {
                                    return new JobDataMap();
                                }

                                @Override
                                public Object fromJobData(JobDataMap jobData) {
                                    return jobData.get("reminder");
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                            import org.quartz.JobDataMap;

                            %s
                            public class ReminderJobDataBinder implements EventJobDataBinder {

                                @Override
                                public JobDataMap toJobData(Object eventMessage) {
                                    return new JobDataMap();
                                }

                                @Override
                                public Object fromJobData(JobDataMap jobData) {
                                    return jobData.get("reminder");
                                }
                            }
                            """.formatted(BINDER_TODO)
                    )
            );
        }

        @Test
        void marksStatementCreatingAnonymousEventJobDataBinder() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                            import org.quartz.JobDataMap;

                            class SchedulerConfig {
                                EventJobDataBinder binder() {
                                    return new EventJobDataBinder() {
                                        @Override
                                        public JobDataMap toJobData(Object eventMessage) {
                                            return new JobDataMap();
                                        }

                                        @Override
                                        public Object fromJobData(JobDataMap jobData) {
                                            return jobData.get("reminder");
                                        }
                                    };
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                            import org.quartz.JobDataMap;

                            class SchedulerConfig {
                                EventJobDataBinder binder() {
                                    %s
                                    return new EventJobDataBinder() {
                                        @Override
                                        public JobDataMap toJobData(Object eventMessage) {
                                            return new JobDataMap();
                                        }

                                        @Override
                                        public Object fromJobData(JobDataMap jobData) {
                                            return jobData.get("reminder");
                                        }
                                    };
                                }
                            }
                            """.formatted(BINDER_TODO)
                    )
            );
        }
    }

    @Nested
    class DirectEventJobDataBinder {

        @Test
        void marksStatementCreatingDirectEventJobDataBinder() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                            import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                            import org.axonframework.serialization.Serializer;

                            class SchedulerConfig {
                                EventJobDataBinder binder(Serializer serializer) {
                                    return new QuartzEventScheduler.DirectEventJobDataBinder(serializer);
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.eventhandling.scheduling.quartz.EventJobDataBinder;
                            import org.axonframework.eventhandling.scheduling.quartz.QuartzEventScheduler;
                            import org.axonframework.serialization.Serializer;

                            class SchedulerConfig {
                                EventJobDataBinder binder(Serializer serializer) {
                                    %s
                                    return new QuartzEventScheduler.DirectEventJobDataBinder(serializer);
                                }
                            }
                            """.formatted(DIRECT_BINDER_TODO)
                    )
            );
        }

        @Test
        void leavesOtherClassesAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            class SchedulerConfig {
                                Object binder() {
                                    return new StringBuilder("binder");
                                }
                            }
                            """
                    )
            );
        }
    }
}
