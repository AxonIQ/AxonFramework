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

import static org.openrewrite.properties.Assertions.properties;
import static org.openrewrite.yaml.Assertions.yaml;

/**
 * Verifies advisory comment insertion for unsupported {@code axon.converter.*} values ({@code xstream} and
 * {@code java}).
 */
class AnnotateUnsupportedConverterPropertyTest implements RewriteTest {

    private static final String EXPECTED_COMMENT =
            "# TODO(axon4to5): axon.converter does not support xstream or java;"
                    + " choose avro, cbor, jackson, jackson2, or default."
                    + " Stored Sagas and scheduled deadlines and events written with XStream"
                    + " are read through an XStreamConverter on the legacy components, not this property.";

    @Override
    public void defaults(RecipeSpec spec) {
        spec.recipe(new AnnotateUnsupportedConverterProperty());
    }

    @Nested
    class PropertiesFiles {

        @Test
        void insertsCommentAboveXstreamAndJavaEntries() {
            // given / when / then
            rewriteRun(
                    properties(
                            """
                            axon.converter.general=xstream
                            axon.converter.messages=java
                            axon.converter.events=XSTREAM
                            """,
                            """
                            %s
                            axon.converter.general=xstream
                            %s
                            axon.converter.messages=java
                            %s
                            axon.converter.events=XSTREAM
                            """.formatted(EXPECTED_COMMENT, EXPECTED_COMMENT, EXPECTED_COMMENT),
                            spec -> spec.path("application.properties")
                    )
            );
        }

        @Test
        void matchesJavaCaseInsensitively() {
            // given / when / then
            rewriteRun(
                    properties(
                            """
                            axon.converter.general=JAVA
                            """,
                            """
                            %s
                            axon.converter.general=JAVA
                            """.formatted(EXPECTED_COMMENT),
                            spec -> spec.path("application.properties")
                    )
            );
        }

        @Test
        void leavesSupportedValuesAndUnrelatedKeysUntouched() {
            // given / when / then
            rewriteRun(
                    properties(
                            """
                            axon.converter.general=jackson
                            axon.converter.messages=jackson2
                            axon.converter.events=cbor
                            axon.converter.other=xstream
                            axon.serializer.general=xstream
                            spring.application.name=demo
                            """,
                            spec -> spec.path("application.properties")
                    )
            );
        }

        @Test
        void isIdempotent() {
            // given / when / then
            rewriteRun(
                    properties(
                            """
                            %s
                            axon.converter.general=xstream
                            """.formatted(EXPECTED_COMMENT),
                            spec -> spec.path("application.properties")
                    )
            );
        }
    }

    @Nested
    class YamlFiles {

        @Test
        void insertsCommentAboveNestedUnsupportedEntries() {
            // given / when / then
            rewriteRun(
                    yaml(
                            """
                            axon:
                              converter:
                                general: xstream
                                messages: java
                                events: "XSTREAM"
                            """,
                            """
                            axon:
                              converter:
                                %s
                                general: xstream
                                %s
                                messages: java
                                %s
                                events: "XSTREAM"
                            """.formatted(EXPECTED_COMMENT, EXPECTED_COMMENT, EXPECTED_COMMENT),
                            spec -> spec.path("application.yml")
                    )
            );
        }

        @Test
        void insertsCommentAboveDotSeparatedYamlKey() {
            // given / when / then
            rewriteRun(
                    yaml(
                            """
                            axon.converter.general: 'java'
                            """,
                            """
                            %s
                            axon.converter.general: 'java'
                            """.formatted(EXPECTED_COMMENT),
                            spec -> spec.path("application.yml")
                    )
            );
        }

        @Test
        void leavesSupportedValuesAndUnrelatedPathsUntouched() {
            // given / when / then
            rewriteRun(
                    yaml(
                            """
                            axon:
                              converter:
                                general: avro
                                messages: default
                                events: jackson
                                other: xstream
                            unrelated:
                              axon:
                                converter:
                                  general: xstream
                            """,
                            spec -> spec.path("application.yml")
                    )
            );
        }

        @Test
        void isIdempotent() {
            // given / when / then
            rewriteRun(
                    yaml(
                            """
                            axon:
                              converter:
                                %s
                                general: xstream
                            """.formatted(EXPECTED_COMMENT),
                            spec -> spec.path("application.yml")
                    )
            );
        }

        @Test
        void isIdempotentForDotSeparatedYamlKey() {
            // given / when / then
            rewriteRun(
                    yaml(
                            """
                            %s
                            axon.converter.general: 'java'
                            """.formatted(EXPECTED_COMMENT),
                            spec -> spec.path("application.yml")
                    )
            );
        }
    }
}
