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
 * Verifies {@link MigrateEventSchedulerConfiguration}: the Axon Framework 4 {@code Configuration#eventScheduler()}
 * shortcut becomes a component lookup.
 */
class MigrateEventSchedulerConfigurationTest implements RewriteTest {

    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipe(new MigrateEventSchedulerConfiguration())
            .typeValidationOptions(TypeValidation.none());
    }

    @Nested
    class EventSchedulerLookup {

        @Test
        void replacesEventSchedulerShortcutWithComponentLookup() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;

                            import java.time.Duration;

                            class Reminders {
                                void remind(Configuration configuration) {
                                    configuration.eventScheduler().schedule(Duration.ofMinutes(5), "reminder");
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.Configuration;
                            import org.axonframework.eventhandling.scheduling.EventScheduler;

                            import java.time.Duration;

                            class Reminders {
                                void remind(Configuration configuration) {
                                    configuration.getComponent(EventScheduler.class).schedule(Duration.ofMinutes(5), "reminder");
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void leavesEventSchedulerMethodsOfOtherTypesAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.eventhandling.scheduling.EventScheduler;

                            class SchedulerConfig {
                                EventScheduler eventScheduler() {
                                    return null;
                                }

                                EventScheduler use() {
                                    return this.eventScheduler();
                                }
                            }
                            """
                    )
            );
        }
    }
}
