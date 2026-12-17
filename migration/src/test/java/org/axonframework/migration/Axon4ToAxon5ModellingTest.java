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
import org.openrewrite.config.Environment;
import org.openrewrite.test.RecipeSpec;
import org.openrewrite.test.RewriteTest;
import org.openrewrite.test.TypeValidation;

import static org.openrewrite.java.Assertions.java;
import static org.openrewrite.kotlin.Assertions.kotlin;

/**
 * Verifies the modelling-module migration (aggregates → entities):
 * {@code modelling.command} relocates to {@code modelling.entity}, and
 * {@code @TargetAggregateIdentifier} renames to {@code @TargetEntityId}.
 */
class Axon4ToAxon5ModellingTest implements RewriteTest {

    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipe(Environment.builder()
                            .scanRuntimeClasspath("org.axonframework.migration")
                            .build()
                            .activateRecipes(
                                    "org.axonframework.migration.Axon4ToAxon5Modelling"));
    }

    @Test
    void renamesTargetAggregateIdentifierToTargetEntityId() {
        rewriteRun(
                java(
                        """
                        package com.example;
                        import org.axonframework.modelling.command.TargetAggregateIdentifier;
                        class CreateOrder {
                            @TargetAggregateIdentifier
                            String orderId;
                        }
                        """,
                        """
                        package com.example;

                        import org.axonframework.modelling.annotation.TargetEntityId;

                        class CreateOrder {
                            @TargetEntityId
                            String orderId;
                        }
                        """
                )
        );
    }

    @Test
    void removesAggregateIdentifierAnnotation() {
        // The AF4 `@AggregateIdentifier` field annotation has no AF5 successor
        // (id resolution moved onto commands via `@TargetEntityId`). The field
        // itself is preserved.
        rewriteRun(
                java(
                        """
                        package com.example;

                        import org.axonframework.modelling.command.AggregateIdentifier;

                        class GiftCard {
                            @AggregateIdentifier
                            private String cardId;
                        }
                        """,
                        """
                        package com.example;

                        class GiftCard {
                            private String cardId;
                        }
                        """
                )
        );
    }

    @Test
    void addsEventTagToRecordComponentButNotToStaticFactoryParameter() {
        // The record header carries the event payload, so its component matching the
        // entity id field is the right place for `@EventTag`. A parameter on a static
        // factory that happens to share the same name (e.g. `event(...)`) must NOT be
        // tagged — otherwise `@EventTag` lands in two places, and the factory-parameter
        // version is meaningless at runtime.
        // Formatting check: the annotation must sit on its own line above the field
        // (annotation, then component on the next line at the same indent), matching
        // the convention used elsewhere in the AF5 codebase.
        rewriteRun(
                spec -> spec.typeValidationOptions(TypeValidation.none()),
                java(
                        """
                        package com.example;

                        import org.axonframework.eventsourcing.EventSourcingHandler;
                        import org.axonframework.modelling.command.AggregateIdentifier;
                        import org.axonframework.spring.stereotype.Aggregate;

                        @Aggregate
                        class ResourcesPool {
                            @AggregateIdentifier
                            private String resourcesPoolId;

                            @EventSourcingHandler
                            void on(ResourcesWithdrawn event) {
                            }
                        }
                        """,
                        """
                        package com.example;

                        import org.axonframework.eventsourcing.EventSourcingHandler;
                        import org.axonframework.spring.stereotype.Aggregate;

                        @Aggregate
                        class ResourcesPool {
                            private String resourcesPoolId;

                            @EventSourcingHandler
                            void on(ResourcesWithdrawn event) {
                            }
                        }
                        """
                ),
                java(
                        """
                        package com.example;

                        import java.util.Map;

                        public record ResourcesWithdrawn(
                                String resourcesPoolId,
                                Map<String, Integer> resources
                        ) {
                            public static ResourcesWithdrawn event(String resourcesPoolId, int amount) {
                                return new ResourcesWithdrawn(resourcesPoolId, Map.of("gold", amount));
                            }
                        }
                        """,
                        """
                        package com.example;

                        import org.axonframework.eventsourcing.annotation.EventTag;

                        import java.util.Map;

                        public record ResourcesWithdrawn(
                                @EventTag(key = "ResourcesPool")
                                String resourcesPoolId,
                                Map<String, Integer> resources
                        ) {
                            public static ResourcesWithdrawn event(String resourcesPoolId, int amount) {
                                return new ResourcesWithdrawn(resourcesPoolId, Map.of("gold", amount));
                            }
                        }
                        """
                )
        );
    }

    @Nested
    class CreationPolicyAnnotation {

        @Test
        void replacesCreateIfMissingWithCreateIfMissingAnnotation() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.modelling.command.AggregateCreationPolicy;
                            import org.axonframework.modelling.command.CreationPolicy;

                            class GiftCard {
                                @CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)
                                void handle(Object cmd) {}
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.modelling.annotation.CreateIfMissing;

                            class GiftCard {
                                @CreateIfMissing
                                void handle(Object cmd) {}
                            }
                            """
                    )
            );
        }

        @Test
        void replacesStaticallyImportedCreateIfMissingPassedAsValue() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.modelling.command.CreationPolicy;

                            import static org.axonframework.modelling.command.AggregateCreationPolicy.CREATE_IF_MISSING;

                            class GiftCard {
                                @CreationPolicy(value = CREATE_IF_MISSING)
                                void handle(Object cmd) {}
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.modelling.annotation.CreateIfMissing;

                            class GiftCard {
                                @CreateIfMissing
                                void handle(Object cmd) {}
                            }
                            """
                    )
            );
        }

        @Test
        void replacesCreateIfMissingInKotlinSources() {
            rewriteRun(
                    kotlin(
                            """
                            package com.example

                            import org.axonframework.modelling.command.AggregateCreationPolicy
                            import org.axonframework.modelling.command.CreationPolicy

                            class GiftCard {
                                @CreationPolicy(AggregateCreationPolicy.CREATE_IF_MISSING)
                                fun handle(cmd: Any) {}
                            }
                            """,
                            """
                            package com.example

                            import org.axonframework.modelling.annotation.CreateIfMissing

                            class GiftCard {
                                @CreateIfMissing
                                fun handle(cmd: Any) {}
                            }
                            """
                    )
            );
        }

        @Test
        void replacesAlwaysCreationPolicyWithTodoToMakeTheHandlerStatic() {
            // ALWAYS becomes a static creational command handler, a rewrite the recipe leaves to the user
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.modelling.command.AggregateCreationPolicy;
                            import org.axonframework.modelling.command.CreationPolicy;

                            class GiftCard {
                                @CreationPolicy(AggregateCreationPolicy.ALWAYS)
                                void handle(Object cmd) {}
                            }
                            """,
                            """
                            package com.example;

                            class GiftCard {
                                // TODO(axon4to5): @CreationPolicy(ALWAYS) is gone. This handler now needs an existing entity, like NEVER. Make it a static @CommandHandler to create the entity, see the migration guide, 'Removal of @CreationPolicy'.
                                void handle(Object cmd) {}
                            }
                            """
                    )
            );
        }

        @Test
        void removesNeverCreationPolicy() {
            // NEVER is the default of every instance command handler
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.modelling.command.AggregateCreationPolicy;
                            import org.axonframework.modelling.command.CreationPolicy;

                            class GiftCard {
                                @CreationPolicy(AggregateCreationPolicy.NEVER)
                                void handle(Object cmd) {}
                            }
                            """,
                            """
                            package com.example;

                            class GiftCard {
                                void handle(Object cmd) {}
                            }
                            """
                    )
            );
        }

        @Test
        void removesCreationPolicyWithoutValueAsItDefaultsToNever() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.modelling.command.CreationPolicy;

                            class GiftCard {
                                @CreationPolicy
                                void handle(Object cmd) {}
                            }
                            """,
                            """
                            package com.example;

                            class GiftCard {
                                void handle(Object cmd) {}
                            }
                            """
                    )
            );
        }

        @Test
        void addsTodoForAlwaysCreationPolicyBelowExistingComments() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.modelling.command.AggregateCreationPolicy;
                            import org.axonframework.modelling.command.CreationPolicy;

                            class GiftCard {
                                /**
                                 * Issues the card.
                                 */
                                // issues a new card
                                @CreationPolicy(AggregateCreationPolicy.ALWAYS)
                                void handle(Object cmd) {}
                            }
                            """,
                            """
                            package com.example;

                            class GiftCard {
                                /**
                                 * Issues the card.
                                 */
                                // issues a new card
                                // TODO(axon4to5): @CreationPolicy(ALWAYS) is gone. This handler now needs an existing entity, like NEVER. Make it a static @CommandHandler to create the entity, see the migration guide, 'Removal of @CreationPolicy'.
                                void handle(Object cmd) {}
                            }
                            """
                    )
            );
        }

        @Test
        void addsNoSecondTodoForAlwaysCreationPolicyAlreadyMarked() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.modelling.command.AggregateCreationPolicy;
                            import org.axonframework.modelling.command.CreationPolicy;

                            class GiftCard {
                                // TODO(axon4to5): make this handler static
                                @CreationPolicy(AggregateCreationPolicy.ALWAYS)
                                void handle(Object cmd) {}
                            }
                            """,
                            """
                            package com.example;

                            class GiftCard {
                                // TODO(axon4to5): make this handler static
                                void handle(Object cmd) {}
                            }
                            """
                    )
            );
        }
    }

    @Nested
    class AggregateMemberToEntityMember {

        // `ChangeType` rewrites the annotation reference regardless of the annotated field's
        // shape, so single, List and Map member fields are all expected to convert identically.

        @Test
        void rewritesSingleObjectField() {
            rewriteRun(
                    java(
                            """
                            package com.example;
                            import org.axonframework.modelling.command.AggregateMember;
                            class GiftCard {
                                @AggregateMember
                                private Transaction transaction;
                            }
                            class Transaction {
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.modelling.entity.annotation.EntityMember;

                            class GiftCard {
                                @EntityMember
                                private Transaction transaction;
                            }
                            class Transaction {
                            }
                            """
                    )
            );
        }

        @Test
        void rewritesListField() {
            rewriteRun(
                    java(
                            """
                            package com.example;
                            import org.axonframework.modelling.command.AggregateMember;

                            import java.util.List;
                            class GiftCard {
                                @AggregateMember
                                private List<String> transactions;
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.modelling.entity.annotation.EntityMember;

                            import java.util.List;

                            class GiftCard {
                                @EntityMember
                                private List<String> transactions;
                            }
                            """
                    )
            );
        }

        @Test
        void rewritesMapField() {
            rewriteRun(
                    java(
                            """
                            package com.example;
                            import org.axonframework.modelling.command.AggregateMember;

                            import java.util.Map;
                            class GiftCard {
                                @AggregateMember
                                private Map<String, String> transactions;
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.modelling.entity.annotation.EntityMember;

                            import java.util.Map;

                            class GiftCard {
                                @EntityMember
                                private Map<String, String> transactions;
                            }
                            """
                    )
            );
        }
    }
}
