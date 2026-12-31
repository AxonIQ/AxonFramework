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
import org.openrewrite.java.JavaParser;
import org.openrewrite.test.RecipeSpec;
import org.openrewrite.test.RewriteTest;
import org.openrewrite.test.TypeValidation;

import static org.openrewrite.java.Assertions.java;

/**
 * Verifies {@link MarkConfigurerModules}: {@code ConfigurerModule} classes, anonymous classes, and lambdas are marked
 * with a {@code TODO(axon4to5)} comment without rewriting their bodies.
 */
class MarkConfigurerModulesTest implements RewriteTest {

    private static final String TODO =
            "// TODO(axon4to5): migrate this ConfigurerModule to ConfigurationEnhancer: move the body to"
                    + " enhance(ComponentRegistry). See"
                    + " docs/reference-guide/modules/migration/pages/paths/configuration.adoc";

    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipe(new MarkConfigurerModules())
            .typeValidationOptions(TypeValidation.none());
    }

    @Nested
    class ClassImplementations {

        @Test
        void marksClassImplementingAf4ConfigurerModule() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configurer;
                            import org.axonframework.config.ConfigurerModule;

                            public class MyConfigurerModule implements ConfigurerModule {

                                @Override
                                public void configureModule(Configurer configurer) {
                                    configurer.eventProcessing(ep -> {});
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.Configurer;
                            import org.axonframework.config.ConfigurerModule;

                            %s
                            public class MyConfigurerModule implements ConfigurerModule {

                                @Override
                                public void configureModule(Configurer configurer) {
                                    configurer.eventProcessing(ep -> {});
                                }
                            }
                            """.formatted(TODO)
                    )
            );
        }

        @Test
        void marksClassImplementingPostPackageMoveConfigurerModule() {
            // The intermediate package exists only between ChangePackage and ChangeType in Axon4ToAxon5Common,
            // so supply minimal stubs so the parser resolves the type without the AF4 jar.
            rewriteRun(
                    spec -> spec.parser(JavaParser.fromJavaVersion().dependsOn(
                            """
                            package org.axonframework.common.configuration;
                            public interface Configurer {
                                void eventProcessing(java.util.function.Consumer<Object> customizer);
                            }
                            """,
                            """
                            package org.axonframework.common.configuration;
                            public interface ConfigurerModule {
                                void configureModule(Configurer configurer);
                            }
                            """
                    )),
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.configuration.Configurer;
                            import org.axonframework.common.configuration.ConfigurerModule;

                            class MyConfigurerModule implements ConfigurerModule {

                                @Override
                                public void configureModule(Configurer configurer) {
                                    configurer.eventProcessing(ep -> {});
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.common.configuration.Configurer;
                            import org.axonframework.common.configuration.ConfigurerModule;

                            %s
                            class MyConfigurerModule implements ConfigurerModule {

                                @Override
                                public void configureModule(Configurer configurer) {
                                    configurer.eventProcessing(ep -> {});
                                }
                            }
                            """.formatted(TODO)
                    )
            );
        }

        @Test
        void marksStatementCreatingAnonymousConfigurerModule() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configurer;
                            import org.axonframework.config.ConfigurerModule;

                            class AxonConfig {
                                ConfigurerModule myModule() {
                                    return new ConfigurerModule() {
                                        @Override
                                        public void configureModule(Configurer configurer) {
                                            configurer.eventProcessing(ep -> {});
                                        }
                                    };
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.Configurer;
                            import org.axonframework.config.ConfigurerModule;

                            class AxonConfig {
                                ConfigurerModule myModule() {
                                    %s
                                    return new ConfigurerModule() {
                                        @Override
                                        public void configureModule(Configurer configurer) {
                                            configurer.eventProcessing(ep -> {});
                                        }
                                    };
                                }
                            }
                            """.formatted(TODO)
                    )
            );
        }
    }

    @Nested
    class Lambdas {

        @Test
        void marksBeanMethodReturningConfigurerModuleLambda() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.ConfigurerModule;
                            import org.springframework.context.annotation.Bean;
                            import org.springframework.context.annotation.Configuration;

                            @Configuration
                            class AxonConfig {

                                @Bean
                                public ConfigurerModule myModule() {
                                    return configurer -> configurer.eventProcessing(ep -> {});
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.ConfigurerModule;
                            import org.springframework.context.annotation.Bean;
                            import org.springframework.context.annotation.Configuration;

                            @Configuration
                            class AxonConfig {

                                @Bean
                                public ConfigurerModule myModule() {
                                    %s
                                    return configurer -> configurer.eventProcessing(ep -> {});
                                }
                            }
                            """.formatted(TODO)
                    )
            );
        }

        @Test
        void marksLocalVariableAssignedConfigurerModuleLambda() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.ConfigurerModule;

                            class AxonConfig {
                                void setup() {
                                    ConfigurerModule module = configurer -> configurer.eventProcessing(ep -> {});
                                }
                            }
                            """,
                            """
                            package com.example;

                            import org.axonframework.config.ConfigurerModule;

                            class AxonConfig {
                                void setup() {
                                    %s
                                    ConfigurerModule module = configurer -> configurer.eventProcessing(ep -> {});
                                }
                            }
                            """.formatted(TODO)
                    )
            );
        }
    }

    @Nested
    class NoOpCases {

        @Test
        void leavesConfigurationEnhancerClassAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.configuration.ComponentRegistry;
                            import org.axonframework.common.configuration.ConfigurationEnhancer;

                            public class MyEnhancer implements ConfigurationEnhancer {

                                @Override
                                public void enhance(ComponentRegistry registry) {
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void leavesConfigurationEnhancerLambdaAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.common.configuration.ConfigurationEnhancer;

                            class AxonConfig {
                                ConfigurationEnhancer myEnhancer() {
                                    return registry -> {};
                                }
                            }
                            """
                    )
            );
        }

        @Test
        void leavesAlreadyMarkedClassAndLambdaAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.Configurer;
                            import org.axonframework.config.ConfigurerModule;

                            %s
                            class MyConfigurerModule implements ConfigurerModule {

                                @Override
                                public void configureModule(Configurer configurer) {
                                }
                            }
                            """.formatted(TODO)
                    ),
                    java(
                            """
                            package com.example;

                            import org.axonframework.config.ConfigurerModule;

                            class AxonConfig {
                                ConfigurerModule myModule() {
                                    %s
                                    return configurer -> {};
                                }
                            }
                            """.formatted(TODO)
                    )
            );
        }

        @Test
        void leavesUnrelatedLambdaAlone() {
            rewriteRun(
                    java(
                            """
                            package com.example;

                            import java.util.function.Consumer;

                            class Other {
                                Consumer<String> printer() {
                                    return value -> System.out.println(value);
                                }
                            }
                            """
                    )
            );
        }
    }
}
