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

package org.axonframework.messaging.core.annotation;

import org.axonframework.messaging.commandhandling.CommandMessage;
import org.axonframework.messaging.commandhandling.GenericCommandMessage;
import org.axonframework.messaging.core.Message;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.Metadata;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.core.unitofwork.StubProcessingContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test class validating the {@link DefaultParameterResolverFactory}.
 */
class DefaultParameterResolverFactoryTest {

    private final DefaultParameterResolverFactory testSubject = new DefaultParameterResolverFactory();

    @Nested
    class MetadataValueParameter {

        @Test
        void resolvesStringParameterToTheMetadataValue() {
            // given
            Method method = handlerMethod("stringValue");
            CommandMessage command = new GenericCommandMessage(
                    new MessageType("command"), "payload", Metadata.with("tenantId", "7")
            );
            ProcessingContext context = StubProcessingContext.forMessage(command);

            // when
            ParameterResolver<?> resolver = testSubject.createInstance(method, method.getParameters(), 0);

            // then
            assertThat(resolver).isNotNull();
            assertThat(resolver.matches(context)).isTrue();
            assertThat(resolver.resolveParameterValue(context).join()).isEqualTo("7");
        }

        @Test
        void acceptsParameterOfASupertypeOfString() {
            // given
            Method method = handlerMethod("objectValue");

            // when
            ParameterResolver<?> resolver = testSubject.createInstance(method, method.getParameters(), 0);

            // then
            assertThat(resolver).isNotNull();
        }

        @ParameterizedTest
        @ValueSource(strings = {"intValue", "longValue", "uuidValue", "messageValue"})
        void rejectsParameterThatCannotHoldAString(String methodName) {
            // given - metadata values are always Strings, so these parameters can never be resolved
            Method method = handlerMethod(methodName);

            // when / then
            assertThatThrownBy(() -> testSubject.createInstance(method, method.getParameters(), 0))
                    .isInstanceOf(UnsupportedHandlerException.class)
                    .hasMessageContaining("@MetadataValue")
                    .hasMessageContaining(methodName);
        }

        @Test
        void resolvesUnannotatedMessageParameterToTheMessage() {
            // given
            Method method = handlerMethod("unannotatedMessage");
            CommandMessage command = new GenericCommandMessage(
                    new MessageType("command"), "payload", Metadata.with("tenantId", "7")
            );
            ProcessingContext context = StubProcessingContext.forMessage(command);

            // when
            ParameterResolver<?> resolver = testSubject.createInstance(method, method.getParameters(), 0);

            // then
            assertThat(resolver).isNotNull();
            assertThat(resolver.matches(context)).isTrue();
            assertThat(resolver.resolveParameterValue(context).join()).isSameAs(command);
        }

        private static Method handlerMethod(String name) {
            return Arrays.stream(MetadataValueHandlers.class.getDeclaredMethods())
                         .filter(method -> method.getName().equals(name))
                         .findFirst()
                         .orElseThrow();
        }
    }

    @SuppressWarnings("unused")
    private static class MetadataValueHandlers {

        void stringValue(@MetadataValue("tenantId") String tenantId) {
        }

        void objectValue(@MetadataValue("tenantId") Object tenantId) {
        }

        void intValue(@MetadataValue("tenantId") int tenantId) {
        }

        void longValue(@MetadataValue("tenantId") Long tenantId) {
        }

        void uuidValue(@MetadataValue("tenantId") UUID tenantId) {
        }

        void messageValue(@MetadataValue("tenantId") Message tenantId) {
        }

        void unannotatedMessage(Message message) {
        }
    }
}
